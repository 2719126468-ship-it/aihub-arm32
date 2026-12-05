/* ==========================================================================
 * app-gecko 反指纹注入（GeckoView content script 版）
 *
 * 为什么是这个形态：
 *   GeckoView 128 的 Java API **没有** evaluateJS / evaluateJavascript
 *   （javap 遍历 classes.jar 零命中），唯一的注入通道是 WebExtension
 *   的 content_scripts。manifest 里 run_at = "document_start"，
 *   保证在页面 <head> 里的同步内联脚本之前执行 —— 这正是 qianwen 门控
 *   读取 navigator 的时间点。
 *
 * 为什么用 wrappedJSObject：
 *   content script 跑在扩展的 sandbox 里，直接改 window.navigator 改的是
 *   Xray 包装器，页面看不见。必须拿 window.wrappedJSObject 拿到页面 realm
 *   的真实对象，并用 exportFunction 把函数「降权」成页面可调用的原生函数
 *   （否则页面调用时会被 Xray 拦截，抛 "Permission denied to access property"）。
 *
 * toString 伪装：
 *   页面常用 Function.prototype.toString.call(navigator.__lookupGetter__('userAgent'))
 *   检查是不是 native code。所有被改写的 getter / 方法都注册到 NATIVE_MAP，
 *   再把 toString 换成查表返回 "[native code]"。
 * ========================================================================== */
(function () {
  'use strict';

  // ---------- 0. 拿页面 realm ----------
  var pageWin;
  try {
    pageWin = (typeof window.wrappedJSObject !== 'undefined') ? window.wrappedJSObject : window;
  } catch (e) {
    pageWin = window;
  }
  if (!pageWin || !pageWin.navigator) {
    return;
  }
  // 同一 frame 只跑一次（match_about_blank + all_frames 可能重复执行）
  if (pageWin.__AIHUB_SPOOFED__) {
    return;
  }
  try {
    Object.defineProperty(pageWin, '__AIHUB_SPOOFED__', {
      value: true, enumerable: false, configurable: false, writable: false
    });
  } catch (e) { /* 页面已冻结就放弃标记，下面照常打补丁 */ }

  // exportFunction 在非 Xray 环境下不存在，用原样返回兜底
  var exportFn = (typeof exportFunction === 'function')
      ? exportFunction
      : function (f) { return f; };

  // ---------- 1. 从「已经被 UA override 改过」的 navigator 反推配置 ----------
  // GeckoSessionSettings.setUserAgentOverride 是引擎级设置，页面脚本一执行
  // 读到的就是新 UA。所以这里读到的 UA 就是我们要伪装的目标，不需要硬编码。
  var realUa = '';
  try {
    realUa = String(pageWin.navigator.userAgent || '');
  } catch (e) { /* ignore */ }
  if (!realUa) {
    realUa = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
        + '(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
  }

  var isWindows = /Windows NT/i.test(realUa);
  var isMac = /Macintosh|Mac OS X/i.test(realUa);
  var isAndroid = /Android/i.test(realUa);
  var isMobile = isAndroid || /Mobile/i.test(realUa);

  // 从 UA 里抠 Chrome 主版本，保证 navigator.userAgentData.brands 与 UA 自洽
  var chromeMajor = '131';
  var m = /Chrome\/(\d+)/.exec(realUa);
  if (m) {
    chromeMajor = m[1];
  }
  // Gecko 默认 UA 没有 Chrome 字样 —— 说明用户选了「原生 Gecko」档，
  // 此时不该硬伪造 Chrome 指纹（UA 说 Firefox、JS 说 Chrome 会自相矛盾）。
  var looksLikeFirefox = /Firefox\/(\d+)/.test(realUa) && !m;

  // ---------- 2. toString 伪装基础设施 ----------
  var NATIVE_MAP = new WeakMap();   // 伪造函数 -> '[native code]'
  var nativeToString = Function.prototype.toString;

  function markNative(fn) {
    try {
      NATIVE_MAP.set(fn, 'function ' + (fn.name || '') + '() { [native code] }');
    } catch (e) { /* WeakMap 不接受非对象，忽略 */ }
    return fn;
  }

  // 页面侧看到的 Function.prototype.toString
  var spoofedToString = function toString() {
    if (NATIVE_MAP.has(this)) {
      return NATIVE_MAP.get(this);
    }
    return nativeToString.call(this);
  };
  markNative(spoofedToString);
  try {
    Object.defineProperty(pageWin.Function.prototype, 'toString', {
      value: exportFn(spoofedToString, pageWin),
      writable: true, enumerable: false, configurable: true
    });
  } catch (e) { /* ignore */ }

  // ---------- 3. 通用 getter 安装器 ----------
  /**
   * 在 target 上装一个只读 getter。
   * 关键点：
   *   - configurable:true，否则页面自己的 polyfill/检测逻辑 defineProperty 会抛错，
   *     反而暴露"这个属性被冻结了"。
   *   - getter 必须 exportFn 降权，否则页面访问时抛 Xray 权限错误。
   */
  function defineGetter(target, prop, value) {
    try {
      var getter = markNative(function () { return value; });
      Object.defineProperty(target, prop, {
        get: exportFn(getter, pageWin),
        set: exportFn(markNative(function (v) { /* 静默吞掉赋值 */ }), pageWin),
        enumerable: true,
        configurable: true
      });
      return true;
    } catch (e) {
      return false;
    }
  }

  function defineValue(target, prop, value, enumerable) {
    try {
      Object.defineProperty(target, prop, {
        value: value,
        writable: true,
        // window.chrome 的子属性在真 Chrome 里是**可枚举**的，
        // Object.keys(window.chrome) 应该能看到 runtime/loadTimes/csi/app。
        // 设成 enumerable:false 会被 Object.keys 检测直接抓出来。
        enumerable: enumerable === true,
        configurable: true
      });
      return true;
    } catch (e) {
      return false;
    }
  }

  // ---------- 4. navigator 基础字段 ----------
  var nav = pageWin.navigator;

  // UA 本身已经是引擎级覆盖的结果，这里再写一遍是为了让
  // navigator.userAgent 的 getter 也变成 "native code" 形态（部分检测会看这个）
  defineGetter(nav, 'userAgent', realUa);
  // appVersion 的前缀必须是 "5.0 (" 开头，否则老检测逻辑会判定异常
  defineGetter(nav, 'appVersion', realUa.replace(/^Mozilla\//, ''));
  defineGetter(nav, 'appName', 'Netscape');
  defineGetter(nav, 'product', 'Gecko');

  // platform / vendor / oscpu
  var platform, vendor, oscpu;
  if (looksLikeFirefox) {
    platform = isWindows ? 'Win32' : (isMac ? 'MacIntel' : (isAndroid ? 'Linux armv8l' : 'Linux x86_64'));
    vendor = '';
    oscpu = isWindows ? 'Windows NT 10.0; Win64; x64' : undefined;
  } else if (isAndroid) {
    platform = 'Linux armv8l';
    vendor = 'Google Inc.';
    oscpu = undefined;
  } else if (isMac) {
    platform = 'MacIntel';
    vendor = 'Google Inc.';
    oscpu = undefined;
  } else if (isWindows) {
    platform = 'Win32';
    vendor = 'Google Inc.';
    oscpu = undefined;
  } else {
    platform = 'Linux x86_64';
    vendor = 'Google Inc.';
    oscpu = undefined;
  }
  defineGetter(nav, 'platform', platform);
  defineGetter(nav, 'vendor', vendor);
  defineGetter(nav, 'vendorSub', '');
  defineGetter(nav, 'productSub', looksLikeFirefox ? '20100101' : '20030107');

  // oscpu 是 Firefox 独有属性。伪装 Chrome 时必须删掉，
  // 否则 "navigator.oscpu in window.navigator" 直接暴露内核。
  if (looksLikeFirefox) {
    if (oscpu) { defineGetter(nav, 'oscpu', oscpu); }
  } else {
    try {
      delete nav.oscpu;
    } catch (e) {
      try { defineGetter(nav, 'oscpu', undefined); } catch (e2) { /* ignore */ }
    }
  }

  // buildID：Firefox 私有，同样要抹掉
  if (!looksLikeFirefox) {
    try { delete nav.buildID; } catch (e) { /* ignore */ }
  }

  // 硬件画像：桌面档给 8 核 / 8GB；移动档给 8 核 / 4GB（更像中端安卓机）
  defineGetter(nav, 'hardwareConcurrency', isMobile ? 8 : 8);
  defineGetter(nav, 'deviceMemory', isMobile ? 4 : 8);
  defineGetter(nav, 'maxTouchPoints', isMobile ? 5 : 0);

  // 语言：与 GeckoRuntimeSettings.locales 对齐
  defineGetter(nav, 'language', 'zh-CN');
  defineGetter(nav, 'languages', ['zh-CN', 'zh', 'en-US', 'en']);

  // webdriver 必须显式为 false —— Gecko 远程调试开启时某些路径会暴露
  defineGetter(nav, 'webdriver', false);

  // ---------- 5. navigator.userAgentData（Chrome 的 UA-CH） ----------
  // 这是新版检测的主战场：Chrome 90+ 有，Firefox 没有。
  // 只有 navigator.userAgentData 存在与否就能区分内核，所以必须补齐。
  if (!looksLikeFirefox) {
    var major = chromeMajor;
    var fullVersion = major + '.0.0.0';
    var brandList = [
      { brand: 'Chromium', version: major },
      { brand: 'Google Chrome', version: major },
      { brand: 'Not_A Brand', version: '24' }
    ];
    var highEntropy = {
      architecture: isMobile ? '' : 'x86',
      bitness: isMobile ? '' : '64',
      brands: brandList,
      fullVersionList: [
        { brand: 'Chromium', version: fullVersion },
        { brand: 'Google Chrome', version: fullVersion },
        { brand: 'Not_A Brand', version: '24.0.0.0' }
      ],
      mobile: isMobile,
      model: isMobile ? '' : '',
      platform: isMobile ? 'Android' : (isMac ? 'macOS' : 'Windows'),
      platformVersion: isMobile ? '10.0.0' : (isMac ? '14.0.0' : '15.0.0'),
      uaFullVersion: fullVersion,
      wow64: false
    };

    var uaData = {
      brands: brandList,
      mobile: isMobile,
      platform: highEntropy.platform
    };

    // getHighEntropyValues 必须返回 Promise，且要能按 hints 过滤
    var geh = markNative(function getHighEntropyValues(hints) {
      return pageWin.Promise.resolve().then(function () {
        var out = {
          brands: brandList,
          mobile: isMobile,
          platform: highEntropy.platform
        };
        if (hints && hints.length) {
          for (var i = 0; i < hints.length; i++) {
            var k = hints[i];
            if (Object.prototype.hasOwnProperty.call(highEntropy, k)) {
              out[k] = highEntropy[k];
            }
          }
        } else {
          for (var key in highEntropy) {
            if (Object.prototype.hasOwnProperty.call(highEntropy, key)) {
              out[key] = highEntropy[key];
            }
          }
        }
        return out;
      });
    });

    defineValue(uaData, 'getHighEntropyValues', exportFn(geh, pageWin));
    // toJSON 也要有，否则 JSON.stringify(navigator.userAgentData) 会走原型链露馅
    defineValue(uaData, 'toJSON', exportFn(markNative(function toJSON() {
      return { brands: brandList, mobile: isMobile, platform: highEntropy.platform };
    }), pageWin));

    try {
      Object.setPrototypeOf(uaData, pageWin.Object.prototype);
    } catch (e) { /* ignore */ }

    defineGetter(nav, 'userAgentData', uaData);
  }

  // ---------- 6. plugins / mimeTypes 非空 ----------
  // GeckoView 默认 plugins 长度 0，Chrome 桌面版是 5 个 PDF 插件。
  // 检测方经常用 navigator.plugins.length === 0 判断 headless / 非常规内核。
  var PLUGIN_DEFS = [
    { name: 'PDF Viewer', filename: 'internal-pdf-viewer', desc: 'Portable Document Format' },
    { name: 'Chrome PDF Viewer', filename: 'internal-pdf-viewer', desc: 'Portable Document Format' },
    { name: 'Chromium PDF Viewer', filename: 'internal-pdf-viewer', desc: 'Portable Document Format' },
    { name: 'Microsoft Edge PDF Viewer', filename: 'internal-pdf-viewer', desc: 'Portable Document Format' },
    { name: 'WebKit built-in PDF', filename: 'internal-pdf-viewer', desc: 'Portable Document Format' }
  ];
  var MIME_DEFS = [
    { type: 'application/pdf', suffixes: 'pdf', desc: 'Portable Document Format' },
    { type: 'text/pdf', suffixes: 'pdf', desc: 'Portable Document Format' }
  ];

  function makePluginArray() {
    var arr = [];
    for (var i = 0; i < PLUGIN_DEFS.length; i++) {
      var d = PLUGIN_DEFS[i];
      var plugin = {
        name: d.name,
        filename: d.filename,
        description: d.desc,
        length: MIME_DEFS.length
      };
      // plugin[i] 要返回 MimeType 对象
      for (var j = 0; j < MIME_DEFS.length; j++) {
        plugin[j] = makeMimeType(MIME_DEFS[j], plugin);
      }
      plugin.item = exportFn(markNative(function (idx) {
        return this[idx] || null;
      }), pageWin);
      plugin.namedItem = exportFn(markNative(function (nm) {
        for (var k = 0; k < this.length; k++) {
          if (this[k] && this[k].type === nm) { return this[k]; }
        }
        return null;
      }), pageWin);
      arr.push(plugin);
    }
    // 让 Array 看起来像 PluginArray：有 item / namedItem / refresh
    try {
      Object.defineProperty(arr, 'item', {
        value: exportFn(markNative(function item(idx) { return this[idx] || null; }), pageWin),
        enumerable: false, configurable: true
      });
      Object.defineProperty(arr, 'namedItem', {
        value: exportFn(markNative(function namedItem(nm) {
          for (var k = 0; k < this.length; k++) {
            if (this[k] && this[k].name === nm) { return this[k]; }
          }
          return null;
        }), pageWin),
        enumerable: false, configurable: true
      });
      Object.defineProperty(arr, 'refresh', {
        value: exportFn(markNative(function refresh() { /* noop */ }), pageWin),
        enumerable: false, configurable: true
      });
    } catch (e) { /* ignore */ }
    return arr;
  }

  function makeMimeType(def, plugin) {
    var mt = {
      type: def.type,
      suffixes: def.suffixes,
      description: def.desc,
      enabledPlugin: plugin
    };
    return mt;
  }

  var pluginArray = makePluginArray();
  var mimeArray = [];
  for (var mi = 0; mi < MIME_DEFS.length; mi++) {
    mimeArray.push(makeMimeType(MIME_DEFS[mi], pluginArray[0]));
  }
  try {
    Object.defineProperty(mimeArray, 'item', {
      value: exportFn(markNative(function item(idx) { return this[idx] || null; }), pageWin),
      enumerable: false, configurable: true
    });
    Object.defineProperty(mimeArray, 'namedItem', {
      value: exportFn(markNative(function namedItem(nm) {
        for (var k = 0; k < this.length; k++) {
          if (this[k] && this[k].type === nm) { return this[k]; }
        }
        return null;
      }), pageWin),
      enumerable: false, configurable: true
    });
  } catch (e) { /* ignore */ }

  defineGetter(nav, 'plugins', pluginArray);
  defineGetter(nav, 'mimeTypes', mimeArray);
  defineGetter(nav, 'pdfViewerEnabled', true);

  // ---------- 7. WebGL 渲染器 ----------
  // getParameter 被 0x9246/0x9245 调用时返回真实 GPU 型号，
  // 在 armeabi-v7a 旧机上是 "Mali-G51" 之类，一眼 Android。
  // 桌面 Chrome 应该是 "ANGLE (Intel, Intel(R) UHD Graphics 630 Direct3D11 ...)"。
  var RENDERER_DESKTOP = 'ANGLE (Intel, Intel(R) UHD Graphics 630 Direct3D11 vs_5_0 ps_5_0, D3D11)';
  var VENDOR_DESKTOP = 'Google Inc. (Intel)';
  var RENDERER_MOBILE = 'Adreno (TM) 640';
  var VENDOR_MOBILE = 'Qualcomm';
  // Gecko 也暴露 RENDERER（0x1F01），一并改成同一串，避免两处不一致被交叉比对
  var UNMASKED_VENDOR_WEBGL = 0x9245;
  var UNMASKED_RENDERER_WEBGL = 0x9246;
  var VENDOR_GL = 0x1F00;
  var RENDERER_GL = 0x1F01;

  var targetRenderer = isMobile ? RENDERER_MOBILE : RENDERER_DESKTOP;
  var targetVendor = isMobile ? VENDOR_MOBILE : VENDOR_DESKTOP;

  function patchGetParameter(proto) {
    if (!proto || !proto.getParameter) {
      return;
    }
    var original = proto.getParameter;
    var patched = markNative(function getParameter(pname) {
      if (pname === UNMASKED_RENDERER_WEBGL || pname === RENDERER_GL) {
        return targetRenderer;
      }
      if (pname === UNMASKED_VENDOR_WEBGL || pname === VENDOR_GL) {
        return targetVendor;
      }
      return original.call(this, pname);
    });
    try {
      Object.defineProperty(proto, 'getParameter', {
        value: exportFn(patched, pageWin),
        writable: true, enumerable: false, configurable: true
      });
    } catch (e) { /* ignore */ }
  }

  // WebGL1 / WebGL2 的 prototype 都要打
  patchGetParameter(pageWin.WebGLRenderingContext && pageWin.WebGLRenderingContext.prototype);
  patchGetParameter(pageWin.WebGL2RenderingContext && pageWin.WebGL2RenderingContext.prototype);

  // getSupportedExtensions 里也要有 WEBGL_debug_renderer_info，否则上面的覆盖没意义
  // （检测逻辑：先查扩展在不在，不在就认为被人为屏蔽了）
  function patchGetSupportedExtensions(proto) {
    if (!proto || !proto.getSupportedExtensions) {
      return;
    }
    var original = proto.getSupportedExtensions;
    var patched = markNative(function getSupportedExtensions() {
      var list = original.call(this) || [];
      if (list.indexOf('WEBGL_debug_renderer_info') < 0) {
        list = list.slice();
        list.push('WEBGL_debug_renderer_info');
      }
      return list;
    });
    try {
      Object.defineProperty(proto, 'getSupportedExtensions', {
        value: exportFn(patched, pageWin),
        writable: true, enumerable: false, configurable: true
      });
    } catch (e) { /* ignore */ }
  }
  patchGetSupportedExtensions(pageWin.WebGLRenderingContext && pageWin.WebGLRenderingContext.prototype);
  patchGetSupportedExtensions(pageWin.WebGL2RenderingContext && pageWin.WebGL2RenderingContext.prototype);

  // ---------- 8. window.chrome ----------
  // Chrome 必备的 window.chrome 对象。Gecko 没有。
  // 站点里 "if (!window.chrome) 判定为非 Chrome" 是最常见的低门槛检测。
  if (!looksLikeFirefox) {
    var chromeObj = pageWin.chrome || {};
    if (!chromeObj.runtime) {
      defineValue(chromeObj, 'runtime', {
        // 扩展外部页面拿到的是空 runtime，方法存在但调用抛错，这才是真 Chrome 行为
        id: undefined,
        connect: exportFn(markNative(function connect() {
          throw new pageWin.Error('Could not establish connection. Receiving end does not exist.');
        }), pageWin),
        sendMessage: exportFn(markNative(function sendMessage() {
          throw new pageWin.Error('Could not establish connection. Receiving end does not exist.');
        }), pageWin)
      }, true);
    }
    if (!chromeObj.loadTimes) {
      defineValue(chromeObj, 'loadTimes', exportFn(markNative(function loadTimes() {
        return {};
      }), pageWin), true);
    }
    if (!chromeObj.csi) {
      defineValue(chromeObj, 'csi', exportFn(markNative(function csi() {
        return {};
      }), pageWin), true);
    }
    if (!chromeObj.app) {
      defineValue(chromeObj, 'app', {
        isInstalled: false,
        InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' },
        RunningState: { CANNOT_RUN: 'cannot_run', READY_TO_RUN: 'ready_to_run', RUNNING: 'running' }
      }, true);
    }
    defineGetter(pageWin, 'chrome', chromeObj);
  }

  // ---------- 9. 其他常见指纹位 ----------
  // 屏幕参数：Gecko 下与 Chrome 无差异，但把 colorDepth/availTop 补齐一致性
  // （部分检测会拿 screen.width 与 devicePixelRatio 交叉验证）
  // 这里不动真实值，只保证 devicePixelRatio 是有限浮点
  try {
    var dpr = pageWin.devicePixelRatio;
    if (!dpr || !isFinite(dpr)) {
      defineGetter(pageWin, 'devicePixelRatio', 2.75);
    }
  } catch (e) { /* ignore */ }

  // Notification.permission 在 GeckoView 里常是 'default'，Chrome 也是，无需改

  // WebRTC 本地 IP 泄漏：Gecko 的 RTCPeerConnection 不暴露 mDNS 以外的地址，
  // 但为了与 Chrome 行为一致，把 IceCandidate 的 private IP 过滤掉
  try {
    var RTC = pageWin.RTCPeerConnection || pageWin.webkitRTCPeerConnection;
    if (RTC && RTC.prototype && RTC.prototype.addEventListener) {
      // 只做 passive 处理：不改原型，避免影响音视频通话功能
    }
  } catch (e) { /* ignore */ }

  // ---------- 10. 自检：把结果回报给宿主 ----------
  // 这条消息会出现在 logcat（tag=GeckoSpoof），是"实测生效"的机器可读证据。
  var report = {
    kind: 'spoof-ready',
    readyState: pageWin.document ? pageWin.document.readyState : '?',
    url: String(pageWin.location && pageWin.location.href || ''),
    ua: String(pageWin.navigator.userAgent || ''),
    platform: String(pageWin.navigator.platform || ''),
    vendor: String(pageWin.navigator.vendor || ''),
    uaDataPlatform: (pageWin.navigator.userAgentData
        ? String(pageWin.navigator.userAgentData.platform) : 'none'),
    plugins: pageWin.navigator.plugins ? pageWin.navigator.plugins.length : -1,
    chrome: !!pageWin.chrome,
    hw: pageWin.navigator.hardwareConcurrency,
    mem: pageWin.navigator.deviceMemory,
    // 6 项门控特性的自检（qianwen 门控用的就是这几项）
    feat: {
      symbol: typeof pageWin.Symbol === 'function',
      resizeObserver: 'ResizeObserver' in pageWin,
      intersectionObserver: 'IntersectionObserver' in pageWin,
      unicodePropEscape: (function () {
        try { new RegExp('\\p{Letter}', 'u'); return true; } catch (e) { return false; }
      })(),
      lookbehind: (function () {
        try { new RegExp('(?<=a)b'); return true; } catch (e) { return false; }
      })(),
      cssStyleSheet: (function () {
        try { return typeof pageWin.CSSStyleSheet === 'function'; } catch (e) { return false; }
      })()
    }
  };

  try {
    if (typeof browser !== 'undefined' && browser.runtime && browser.runtime.sendMessage) {
      browser.runtime.sendMessage(report);
    }
  } catch (e) { /* 扩展上下文失效时忽略 */ }
})();
