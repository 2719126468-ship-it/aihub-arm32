#!/usr/bin/env python3
"""从 APK 的二进制 AndroidManifest.xml 里读 minSdk / targetSdk / package。

为什么不用 aapt2 dump badging：aapt2 输出里没有 sdkVersion 行（那是老 aapt 才有的），
而 CI runner 上装的通常只有 aapt2。所以这里自带一个极小的 AXML 解析器，
只解 string pool + uses-sdk 元素，几十行搞定。

用法: python3 scripts/apk_min_sdk.py <apk>
输出: minSdk=21 / targetSdk=33 / package=com.x.y（每行一个）
"""
import struct
import sys
import zipfile


def parse(data):
    pos = 8
    strings = []
    res_map = {}
    while pos < len(data) - 8:
        ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
        if csize == 0:
            break
        if ctype == 0x0001:  # string pool
            count = struct.unpack_from("<I", data, pos + 8)[0]
            flags = struct.unpack_from("<I", data, pos + 16)[0]
            sstart = struct.unpack_from("<I", data, pos + 20)[0]
            utf8 = bool(flags & 0x100)
            offs = struct.unpack_from("<%dI" % count, data, pos + hsize)
            base = pos + sstart
            for off in offs:
                p = base + off
                if utf8:
                    n = data[p]
                    p += 1
                    if n & 0x80:
                        p += 1
                    n2 = data[p]
                    p += 1
                    if n2 & 0x80:
                        n2 = ((n2 & 0x7F) << 8) | data[p]
                        p += 1
                    strings.append(data[p:p + n2].decode("utf-8", "replace"))
                else:
                    n = struct.unpack_from("<H", data, p)[0]
                    p += 2
                    if n & 0x8000:
                        n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]
                        p += 2
                    strings.append(data[p:p + n * 2].decode("utf-16-le", "replace"))
        elif ctype == 0x0180:  # resource map
            cnt = (csize - hsize) // 4
            ids = struct.unpack_from("<%dI" % cnt, data, pos + hsize)
            for i, rid in enumerate(ids):
                if i < len(strings):
                    res_map[rid] = strings[i]
        pos += csize
    return strings, res_map


def walk(data, strings, res_map):
    out = {}
    pos = 8
    while pos < len(data) - 8:
        ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
        if csize == 0:
            break
        if ctype == 0x0102:  # START_ELEMENT
            name_idx = struct.unpack_from("<I", data, pos + 20)[0]
            astart = struct.unpack_from("<H", data, pos + 24)[0]
            asize = struct.unpack_from("<H", data, pos + 26)[0]
            acount = struct.unpack_from("<H", data, pos + 28)[0]
            tag = strings[name_idx] if name_idx < len(strings) else ""
            attrs = {}
            ap = pos + 16 + astart
            for i in range(acount):
                a = ap + i * asize
                nm = struct.unpack_from("<I", data, a + 4)[0]
                raw = struct.unpack_from("<I", data, a + 8)[0]
                vtype = data[a + 15]
                vdata = struct.unpack_from("<I", data, a + 16)[0]
                aname = res_map.get(nm) or (strings[nm] if nm < len(strings) else "")
                if vtype == 0x03 and raw < len(strings):
                    val = strings[raw]
                else:
                    val = vdata
                attrs[aname] = val
            if tag == "manifest":
                out["package"] = attrs.get("package", "")
            elif tag == "uses-sdk":
                out["minSdk"] = attrs.get("minSdkVersion", "")
                out["targetSdk"] = attrs.get("targetSdkVersion", "")
        pos += csize
    return out


if __name__ == "__main__":
    for path in sys.argv[1:]:
        try:
            with zipfile.ZipFile(path) as z:
                data = z.read("AndroidManifest.xml")
            strings, res_map = parse(data)
            r = walk(data, strings, res_map)
            for k in ("minSdk", "targetSdk", "package"):
                if k in r:
                    print("%s=%s" % (k, r[k]))
        except Exception as e:
            print("# %s: %s" % (path, e), file=sys.stderr)