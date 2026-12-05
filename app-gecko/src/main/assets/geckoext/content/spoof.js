/* ==========================================================================
 * Xray 桥接层（GeckoView content script 专用）
 * --------------------------------------------------------------------------
 * 这一层是必须的，原因如下：
 *
 *   GeckoView 128 的 Java API **没有** evaluateJS / evaluateJavascript
 *   （javap 遍历整个 classes.jar，零命中）。所以注入只能走 WebExtension
 *   的 content_scripts（run_at: document_start）。
 *
 *   但 content script 跑在**扩展 sandbox** 里，读到的 window 是 Xray 包装器：
 *     - window.navigator !== 页面自己的 navigator
 *     - 对包装器 defineProperty 只会改包装器，页面脚本完全看不到
 *     - 页面脚本读到的是未修改的原生对象 → 伪装全部失效
 *
 *   唯一正确做法：用 window.wrappedJSObject 拿到**页面 realm 的真实对象**，
 *   把所有补丁打在那上面；被改写的函数再用 exportFunction 降权，
 *   否则页面调用时会抛 "Permission denied to access property"（Xray 拦截）。
 *
 *   下面这段把后续脚本（同文件内）用的 window / document / navigator
 *   全部重定向到页面 realm，原脚本正文因此无需改写即可在正确作用域执行。
 * ========================================================================== */
(function () {
  'use strict';

  // 拿页面 realm。拿不到（比如 chrome:// 或特权页面）就直接放弃，
  // 不要在包装器上乱改 —— 那只会制造不一致。
  var pageWin = null;
  try {
    pageWin = window.wrappedJSObject || null;
  } catch (e) {
    pageWin = null;
  }
  if (!pageWin) {
    return;
  }

  var exportFn = (typeof exportFunction === 'function')
      ? exportFunction
      : function (f) { return f; };

  // 同一 frame 只跑一次（all_frames + match_about_blank 可能重复进入）
  try {
    if (pageWin.__AIHUB_SPOOF_DONE__) {
      return;
    }
    Object.defineProperty(pageWin, '__AIHUB_SPOOF_DONE__', {
      value: true, enumerable: false, configurable: true, writable: false
    });
  } catch (e) { /* 页面已冻结就继续，重复打补丁无害 */ }

  /* =======================================================================
   * 进入页面 realm 执行下方主体
   *
   * 下面这个嵌套闭包把 window / document / navigator / exportFunction
   * 四个名字重定向到**页面 realm**，主体代码因此一行未改却作用在正确的
   * 对象上。这是 content script 注入的标准形态：
   *   扩展 sandbox 的 window  →  页面 realm 的 window（wrappedJSObject）
   * ===================================================================== */
/*
 * aihub / app-gecko  assets/spoof.js
 * ===========================================================================
 * 注入式反指纹脚本。GeckoView 每个页面、**任何页面脚本之前**执行。
 *
 * 设计前提（证据见 docs/DETECTION.md）：
 *   www.qianwen.com 的拦截器是 <head> 里一段**同步内联脚本**，只做两件事：
 *     1) navigator.userAgent 版本号阀值：chrome>=71 / firefox>=78 / edge>=79
 *        / ios_saf>=14 / safari>=14
 *     2) 6 项特性探针：Symbol / ResizeObserver / IntersectionObserver /
 *        /\\p{L}/u / /(?<=a)b/ / CSSStyleSheet 构造器
 *   它不看 ABI、不看硬件、不看 WebGL、不看 deviceMemory。
 *
 *   但要注意：**UA 分支顺序决定一切**。分支是
 *     documentMode -> iPhone|iPad|iPod -> Edg/ -> Edge/ -> Firefox/ ->
 *     Chrome/|Chromium/ -> Version/x Safari
 *   先命中先判。GeckoView 默认 UA 里带 "Firefox/128.0"，会被 firefox 分支
 *   抓走（128>=78 能过，但站点走 Firefox 代码路径，且 navigator.userAgentData
 *   缺失）。所以本脚本必须换成纯桌面 Chrome UA，且字符串里不残留 Firefox/。
 *
 * 语法约束：**必须 ES5**。只用 var / function。
 *   不用箭头函数、模板字符串、解构、默认参数、let/const、?.、??、for...of。
 *   本文件会注入到任意站点，一次语法解析失败 = 整页脚本全不执行。
 *
 * 开关：window.__AIHUB_SPOOF_LEVEL = 'full' | 'light' | 'off'
 *   Java 侧在 evaluateJS / 注入前写入；缺省 'full'。
 *   'off'   —— 完全 no-op（连 toString 都不碰）
 *   'light' —— 只做过门控必需的最小集：UA 族 + userAgentData + webdriver
 *   'full'  —— 全部覆盖项
 *
 * 自检出口（Java 侧 evaluateJS 读回）：
 *   document.documentElement.dataset.aihubSpoof = '{"ua":..,"hc":..,"dm":..,"gl":..}'
 *   document.documentElement.dataset.aihubGate  = '{"gate":..,"upgrade":..}'
 *   console.log('[aihub] spoof ok', ua, hc)
 *
 * 全局污染：零。整文件一个 IIFE，不新增任何 window 属性。
 * ===========================================================================
 */
(function (window, document, navigator, exportFunction) {
  'use strict';

  /* =======================================================================
   * 0. 开关
   * ===================================================================== */
  var LEVEL = 'full';
  try {
    var lv = window.__AIHUB_SPOOF_LEVEL;
    if (lv === 'off' || lv === 'light' || lv === 'full') {
      LEVEL = lv;
    }
  } catch (e0) {}
  if (LEVEL === 'off') {
    return;
  }
  var FULL = (LEVEL === 'full');

  /* =======================================================================
   * 1. Function.prototype.toString 伪装
   *
   * 所有被替换的函数 / 访问器都登记进闭包内的 patchedFns。
   * toString 命中即返回 native 形态，按 kind 区分：
   *   访问器 -> 'function get userAgent() { [native code] }'
   *   普通函数 -> 'function getParameter() { [native code] }'
   * 不区分这两种是常见破绽：真 Chrome 的 getter 就是带 "get " 的。
   * ===================================================================== */
  var patchedFns = [];
  var patchedKinds = [];

  /**
   * 登记 + Xray 降权。
   *
   * 这是全文件**唯一**的函数汇聚点：所有最终装到页面对象上的函数都经过这里。
   *
   * 为什么要降权（exportFunction）：
   *   content script 的函数属于扩展的 compartment，直接交给页面 realm 的
   *   Object.defineProperty，页面脚本调用时会撞上 Xray 防线 ——
   *   抛 "Permission denied to access property"，或干脆拿到 undefined。
   *   exportFunction(fn, pageWin) 生成一个在页面 compartment 可调用的代理，
   *   行为与本函数一致。
   *
   * 为什么原始与导出两份都要登记：
   *   Function.prototype.toString 的伪造靠 patchedFns[i] === this 做身份匹配。
   *   页面侧拿到导出对象，沙箱侧持有原始对象，两份都进表才能覆盖两种比较路径。
   *
   * 已知局限：跨 compartment 的对象同一性在极端检测下仍可区分。
   * 这部分归 detect-bypass 继续打磨，不影响千问门控（它只读字符串）。
   */
  function registerFn(fn, kind) {
    if (typeof fn !== 'function') {
      return fn;
    }
    var k = (kind === 'get') ? 'get' : 'fn';
    patchedFns.push(fn);
    patchedKinds.push(k);

    var exported = fn;
    try {
      if (typeof exportFunction === 'function') {
        exported = exportFunction(fn, pageWin);
        if (exported !== fn) {
          patchedFns.push(exported);
          patchedKinds.push(k);
        }
      }
    } catch (e) {
      exported = fn;
    }
    return exported;
  }

  var origFnToString = Function.prototype.toString;

  var fakeFnToString = registerFn(function toString() {
    var i;
    for (i = 0; i < patchedFns.length; i++) {
      if (patchedFns[i] === this) {
        var nm = '';
        try {
          nm = this.name || '';
        } catch (en) {}
        if (patchedKinds[i] === 'get') {
          return 'function get ' + nm + '() { [native code] }';
        }
        return 'function ' + nm + '() { [native code] }';
      }
    }
    return origFnToString.apply(this, arguments);
  }, 'fn');

  try {
    Object.defineProperty(Function.prototype, 'toString', {
      value: fakeFnToString,
      writable: true,
      configurable: true,
      enumerable: false
    });
  } catch (e) {}

  /* =======================================================================
   * 2. 定义工具
   * ===================================================================== */

  // 依次在候选宿主上装访问器，第一个成功即返回 true。
  // 顺序上原型在前：装在实例上会多出 own property，
  // Object.getOwnPropertyNames(navigator) 一看就露。
  function defineGetter(targets, prop, getter, enumerable) {
    var i, t;
    var wrapped = registerFn(getter, 'get');
    for (i = 0; i < targets.length; i++) {
      t = targets[i];
      if (!t) {
        continue;
      }
      try {
        Object.defineProperty(t, prop, {
          get: wrapped,
          set: undefined,
          enumerable: enumerable !== false,
          configurable: true
        });
        return true;
      } catch (e) {}
    }
    return false;
  }

  // 抹掉属性（Gecko 专有项清场用）
  //
  // 只在属性**真实存在**时才动手：直接 defineProperty(value: undefined)
  // 会给 Chromium 凭空造出一个 'oscpu' in navigator === true 的幽灵属性，
  // 这比留着原属性更容易被识别（真 Chrome 上该属性是完全不存在的）。
  function killProp(targets, prop) {
    var i, t;
    for (i = 0; i < targets.length; i++) {
      t = targets[i];
      if (!t) {
        continue;
      }
      var exists = false;
      try {
        exists = (prop in t);
      } catch (e0) {
        exists = false;
      }
      if (!exists) {
        continue;
      }
      var deleted = false;
      try {
        deleted = delete t[prop];
      } catch (e) {
        deleted = false;
      }
      if (!deleted) {
        // 不可 delete 的退化路径：至少让它读起来像不存在
        try {
          Object.defineProperty(t, prop, {
            value: undefined,
            writable: true,
            enumerable: false,
            configurable: true
          });
        } catch (e2) {}
      }
    }
  }

  function protoOf(ctorName) {
    try {
      var c = window[ctorName];
      return (c && c.prototype) ? c.prototype : null;
    } catch (e) {
      return null;
    }
  }

  /* =======================================================================
   * 3. UA 族 —— 门控第一优先级
   *
   * ⚠ 关键设计：UA **不在这里写死**，而是从引擎的权威值派生。
   *
   * 原因：Java 侧用 GeckoSessionSettings.setUserAgentOverride(ua) 做引擎级覆盖，
   * 页面发出的每个 HTTP 请求头里已经是目标 UA。如果这里再硬编码一个字符串，
   * JS 侧（navigator.userAgent）与 HTTP 侧（User-Agent 头）就可能不一致 ——
   * 站点只要比对一次请求头与 JS 值就能识别。
   *
   * 所以：先读引擎已经生效的 navigator.userAgent，再据此推导全部派生值
   * （UA_MAJOR、platform、userAgentData.brands、deviceMemory、mobile 等），
   * 保证 JS 侧与 HTTP 侧严格自洽。
   *
   * 三档 UA 的联动因此是自动的：
   *   桌面 Chrome 档 → 读到 Windows UA → platform=Win32, mobile=false
   *   移动 Chrome 档 → 读到 Android UA → platform=Linux armv8l, mobile=true
   *   原生 Gecko 档  → 读到 Gecko UA  → 不伪造任何 Chrome 专属指纹
   * ===================================================================== */
  var ENGINE_UA = '';
  try {
    ENGINE_UA = String(navigator.userAgent || '');
  } catch (eUa) {}

  // 兜底：读不到就用桌面 Chrome（正常情况下不会走到）
  if (!ENGINE_UA) {
    ENGINE_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
        + '(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
  }

  var UA = ENGINE_UA;

  // 从 UA 抠 Chrome 主版本；抠不到（原生 Gecko 档）则标记为非 Chrome
  var CHROME_MATCH = /Chrome\/(\d+)/.exec(UA) || /Chromium\/(\d+)/.exec(UA);
  var UA_MAJOR = CHROME_MATCH ? CHROME_MATCH[1] : '131';

  // 是不是原生 Gecko 档：有 Firefox/ 又没有 Chrome/ 就是没覆盖
  var IS_NATIVE_GECKO = /Firefox\/\d+/.test(UA) && !CHROME_MATCH;

  // 派生平台画像
  var IS_WINDOWS = /Windows NT/i.test(UA);
  var IS_MAC = /Macintosh|Mac OS X/i.test(UA);
  var IS_ANDROID = /Android/i.test(UA);
  var IS_MOBILE = IS_ANDROID || /Mobile/i.test(UA);

  // 桌面 vs 移动的具体取值
  var FAKE_PLATFORM = IS_ANDROID ? 'Linux armv8l'
      : (IS_MAC ? 'MacIntel' : (IS_WINDOWS ? 'Win32' : 'Linux x86_64'));
  var FAKE_TOUCH = IS_MOBILE ? 5 : 0;
  var FAKE_MEMORY = IS_MOBILE ? 4 : 8;
  var FAKE_CORES = 8;
  var UA_DATA_PLATFORM = IS_ANDROID ? 'Android' : (IS_MAC ? 'macOS' : 'Windows');

  var navTargets = [];
  try {
    navTargets.push(protoOf('Navigator'));
    if (typeof navigator !== 'undefined') {
      navTargets.push(navigator);
    }
  } catch (e) {}

  defineGetter(navTargets, 'userAgent', function userAgent() {
    return UA;
  });
  defineGetter(navTargets, 'appVersion', function appVersion() {
    return UA.replace(/^Mozilla\//, '');
  });
  defineGetter(navTargets, 'platform', function platform() {
    return IS_NATIVE_GECKO ? 'Linux armv8l' : FAKE_PLATFORM;
  });
  defineGetter(navTargets, 'vendor', function vendor() {
    // 原生 Gecko 档不伪造 Google Inc.（Firefox 的 vendor 就是空串）
    return IS_NATIVE_GECKO ? '' : 'Google Inc.';
  });
  defineGetter(navTargets, 'product', function product() {
    return 'Gecko';
  });
  defineGetter(navTargets, 'productSub', function productSub() {
    // 20030107 是 Chrome/Safari，20100101 是 Firefox
    return IS_NATIVE_GECKO ? '20100101' : '20030107';
  });
  defineGetter(navTargets, 'appName', function appName() {
    return 'Netscape';
  });
  defineGetter(navTargets, 'appCodeName', function appCodeName() {
    return 'Mozilla';
  });
  defineGetter(navTargets, 'maxTouchPoints', function maxTouchPoints() {
    return FAKE_TOUCH;
  });
  defineGetter(navTargets, 'language', function language() {
    return 'zh-CN';
  });
  defineGetter(navTargets, 'languages', function languages() {
    return ['zh-CN', 'zh', 'en'];
  });

  // Gecko 专有，Chrome 完全没有；留着等于自报家门
  killProp(navTargets, 'oscpu');
  killProp(navTargets, 'buildID');

  /* =======================================================================
   * 4. navigator.userAgentData（Chrome 专属，Firefox/Gecko 没有）
   *    千问门控的 getUaDataBrands() 会读 brands 并写进上报字段 uad=
   * ===================================================================== */
  var brands = [
    { brand: 'Chromium', version: UA_MAJOR },
    { brand: 'Google Chrome', version: UA_MAJOR },
    { brand: 'Not?A_Brand', version: '24' }
  ];

  function getHighEntropyValues(hints) {
    var all = {
      // 移动档不该报 x86/64 桌面架构，否则与 UA 里的 Android 自相矛盾
      architecture: IS_MOBILE ? '' : 'x86',
      bitness: IS_MOBILE ? '' : '64',
      brand: 'Google Chrome',
      brands: brands,
      formFactors: [IS_MOBILE ? 'Mobile' : 'Desktop'],
      fullVersionList: [
        { brand: 'Chromium', version: UA_MAJOR + '.0.0.0' },
        { brand: 'Google Chrome', version: UA_MAJOR + '.0.0.0' },
        { brand: 'Not?A_Brand', version: '24.0.0.0' }
      ],
      mobile: IS_MOBILE,
      model: '',
      platform: UA_DATA_PLATFORM,
      platformVersion: IS_ANDROID ? '10.0.0'
          : (IS_MAC ? '14.0.0' : '10.0.0'),
      uaFullVersion: UA_MAJOR + '.0.0.0',
      wow64: false
    };
    // 真实语义：只回请求过的 hint，未指定回全集
    try {
      if (hints && hints.length) {
        var out = {};
        var i;
        for (i = 0; i < hints.length; i++) {
          if (Object.prototype.hasOwnProperty.call(all, hints[i])) {
            out[hints[i]] = all[hints[i]];
          }
        }
        return Promise.resolve(out);
      }
    } catch (e) {}
    return Promise.resolve(all);
  }

  function uaDataToJSON() {
    return { brands: brands, mobile: IS_MOBILE, platform: UA_DATA_PLATFORM };
  }

  var uaData = {
    brands: brands,
    mobile: IS_MOBILE,
    platform: UA_DATA_PLATFORM,
    getHighEntropyValues: registerFn(getHighEntropyValues, 'fn'),
    toJSON: registerFn(uaDataToJSON, 'fn')
  };
  // Object.prototype.toString 也应该认成 [object NavigatorUAData]
  try {
    Object.defineProperty(uaData, Symbol.toStringTag, {
      value: 'NavigatorUAData',
      configurable: true,
      enumerable: false
    });
  } catch (e) {}

  // 原生 Gecko 档不装 userAgentData：Firefox 本来就没有这个属性，
  // 凭空造出来比缺失更像异常。
  if (!IS_NATIVE_GECKO) {
    defineGetter(navTargets, 'userAgentData', function userAgentData() {
      return uaData;
    }, false);
  }

  /* =======================================================================
   * 5. navigator.webdriver
   *    统一回 false：属性存在且为 false 才是真 Chrome 的样子。
   *    （返回 undefined + 属性仍存在，会是自相矛盾的组合）
   * ===================================================================== */
  defineGetter(navTargets, 'webdriver', function webdriver() {
    return false;
  }, false);

  /* =======================================================================
   * 6. light 档到此为止
   *    installReport() 是下方尾部的函数声明，靠提升可见。
   * ===================================================================== */
  if (!FULL) {
    installReport(true);
    return;
  }

  /* =======================================================================
   * 7. 硬件面
   *    千问不看，但「移动 / 低端机」三件套是通用风控面的主力指纹。
   * ===================================================================== */
  defineGetter(navTargets, 'hardwareConcurrency', function hardwareConcurrency() {
    return FAKE_CORES;
  });
  defineGetter(navTargets, 'deviceMemory', function deviceMemory() {
    return FAKE_MEMORY;
  });

  /* =======================================================================
   * 8. WebGL
   *
   * UNMASKED_VENDOR/RENDERER_WEBGL (0x9245/0x9246) 是 GPU 认脸入口。
   * VENDOR/RENDERER (0x1F00/0x1F01) 在真 Chrome 上返回 'WebKit' /
   * 'WebKit WebGL' —— 这是 **正确行为**，不是漏改。如果这里也回 NVIDIA，
   * 反而出现「0x1F01 和 0x9246 一致」的异常组合，比不伪装好抓。
   *
   * WebGL2RenderingContext 必须一起 patch，否则 getContext('webgl2')
   * 会绕开 WebGL1 上的补丁直接读真实 renderer。
   * ===================================================================== */
  var GL_VENDOR = 'Google Inc. (NVIDIA)';
  var GL_RENDERER = 'ANGLE (NVIDIA, NVIDIA GeForce GTX 1660 Direct3D11 vs_5_0 ps_5_0, D3D11)';

  function patchGL(ctorName) {
    var proto = protoOf(ctorName);
    if (!proto) {
      return;
    }

    var origGetParameter = proto.getParameter;
    if (typeof origGetParameter === 'function') {
      var patchedGetParameter = registerFn(function getParameter(pname) {
        if (pname === 0x9245) {
          return GL_VENDOR;
        }
        if (pname === 0x9246) {
          return GL_RENDERER;
        }
        if (pname === 0x1F00) {
          return 'WebKit';
        }
        if (pname === 0x1F01) {
          return 'WebKit WebGL';
        }
        if (pname === 0x1F02) {
          return 'WebGL 1.0 (OpenGL ES 2.0 Chromium)';
        }
        return origGetParameter.apply(this, arguments);
      }, 'fn');
      try {
        Object.defineProperty(proto, 'getParameter', {
          value: patchedGetParameter,
          writable: true,
          configurable: true,
          enumerable: false
        });
      } catch (e) {}
    }

    // 保证 debug_renderer_info 一定可取得，且常量对得上
    var origGetExtension = proto.getExtension;
    if (typeof origGetExtension === 'function') {
      var patchedGetExtension = registerFn(function getExtension(name) {
        var ext = origGetExtension.apply(this, arguments);
        if (ext && (name === 'WEBGL_debug_renderer_info' ||
                    name === 'MOZ_WEBGL_debug_renderer_info')) {
          try {
            Object.defineProperty(ext, 'UNMASKED_VENDOR_WEBGL', {
              value: 0x9245, configurable: true, enumerable: true
            });
            Object.defineProperty(ext, 'UNMASKED_RENDERER_WEBGL', {
              value: 0x9246, configurable: true, enumerable: true
            });
          } catch (e) {}
        }
        return ext;
      }, 'fn');
      try {
        Object.defineProperty(proto, 'getExtension', {
          value: patchedGetExtension,
          writable: true,
          configurable: true,
          enumerable: false
        });
      } catch (e2) {}
    }

    // getSupportedExtensions 里不该出现 MOZ_ 前缀
    var origSupported = proto.getSupportedExtensions;
    if (typeof origSupported === 'function') {
      try {
        Object.defineProperty(proto, 'getSupportedExtensions', {
          value: registerFn(function getSupportedExtensions() {
            var list = origSupported.apply(this, arguments) || [];
            var out = [];
            var i;
            for (i = 0; i < list.length; i++) {
              if (String(list[i]).indexOf('MOZ_') !== 0) {
                out.push(list[i]);
              }
            }
            var hasDebug = false;
            for (i = 0; i < out.length; i++) {
              if (out[i] === 'WEBGL_debug_renderer_info') {
                hasDebug = true;
              }
            }
            if (!hasDebug) {
              out.push('WEBGL_debug_renderer_info');
            }
            return out;
          }, 'fn'),
          writable: true,
          configurable: true,
          enumerable: false
        });
      } catch (e3) {}
    }
  }

  patchGL('WebGLRenderingContext');
  patchGL('WebGL2RenderingContext');

  /* =======================================================================
   * 9. window.chrome
   *    Chrome 桌面必有；缺失是「非 Chromium」的强信号。
   * ===================================================================== */
  try {
    // 已有 chrome 对象但缺 runtime（某些 WebView / 旧 Gecko 移植会这样），
    // 也要补齐：'chrome' in window 为 true 但 chrome.runtime 缺失，
    // 是比「完全没有 chrome」更具体的破绽。
    if (window.chrome && typeof window.chrome === 'object' && !window.chrome.runtime) {
      try {
        window.chrome.runtime = {
          OnInstalledReason: {
            CHROME_UPDATE: 'chrome_update',
            INSTALL: 'install',
            SHARED_MODULE_UPDATE: 'shared_module_update',
            UPDATE: 'update'
          },
          connect: registerFn(function connect() {
            throw new Error('Could not establish connection. Receiving end does not exist.');
          }, 'fn'),
          sendMessage: registerFn(function sendMessage() {
            throw new Error('Could not establish connection. Receiving end does not exist.');
          }, 'fn')
        };
      } catch (eCR) {}
    }
    if (!window.chrome || typeof window.chrome !== 'object') {
      window.chrome = {
        app: {
          isInstalled: false,
          InstallState: {
            DISABLED: 'disabled',
            INSTALLED: 'installed',
            NOT_INSTALLED: 'not_installed'
          },
          RunningState: {
            CANNOT_RUN: 'cannot_run',
            READY_TO_RUN: 'ready_to_run',
            RUNNING: 'running'
          },
          getDetails: registerFn(function getDetails() { return null; }, 'fn'),
          getIsInstalled: registerFn(function getIsInstalled() { return false; }, 'fn'),
          runningState: registerFn(function runningState() { return 'cannot_run'; }, 'fn')
        },
        csi: registerFn(function csi() { return {}; }, 'fn'),
        loadTimes: registerFn(function loadTimes() {
          var t = Date.now() / 1000;
          return {
            requestTime: t,
            startLoadTime: t,
            commitLoadTime: t,
            finishDocumentLoadTime: t,
            finishLoadTime: t,
            firstPaintTime: t,
            firstPaintAfterLoadTime: 0,
            navigationType: 'Other',
            wasFetchedViaSpdy: true,
            wasNpnNegotiated: true,
            npnNegotiatedProtocol: 'h2',
            wasAlternateProtocolAvailable: false,
            connectionInfo: 'h2'
          };
        }, 'fn'),
        runtime: {
          OnInstalledReason: {
            CHROME_UPDATE: 'chrome_update',
            INSTALL: 'install',
            SHARED_MODULE_UPDATE: 'shared_module_update',
            UPDATE: 'update'
          },
          OnRestartRequiredReason: {
            APP_UPDATE: 'app_update',
            OS_UPDATE: 'os_update',
            PERIODIC: 'periodic'
          },
          PlatformArch: {
            ARM: 'arm', ARM64: 'arm64', MIPS: 'mips',
            MIPS64: 'mips64', X86_32: 'x86-32', X86_64: 'x86-64'
          },
          PlatformOs: {
            ANDROID: 'android', CROS: 'cros', LINUX: 'linux',
            MAC: 'mac', OPENBSD: 'openbsd', WIN: 'win'
          },
          RequestUpdateCheckStatus: {
            NO_UPDATE: 'no_update',
            THROTTLED: 'throttled',
            UPDATE_AVAILABLE: 'update_available'
          },
          connect: registerFn(function connect() {
            throw new Error('Could not establish connection. Receiving end does not exist.');
          }, 'fn'),
          sendMessage: registerFn(function sendMessage() {
            throw new Error('Could not establish connection. Receiving end does not exist.');
          }, 'fn')
        }
      };
    }
  } catch (e) {}

  /* =======================================================================
   * 10. navigator.connection
   * ===================================================================== */
  try {
    var conn = null;
    try {
      conn = navigator.connection || navigator.mozConnection ||
             navigator.webkitConnection || null;
    } catch (ec) {
      conn = null;
    }
    if (!conn) {
      conn = {};
      defineGetter(navTargets, 'connection', function connection() {
        return conn;
      }, false);
    }
    defineGetter([conn], 'effectiveType', function effectiveType() { return '4g'; });
    defineGetter([conn], 'downlink', function downlink() { return 10; });
    defineGetter([conn], 'rtt', function rtt() { return 50; });
    defineGetter([conn], 'saveData', function saveData() { return false; });
    defineGetter([conn], 'type', function type() { return 'wifi'; });
  } catch (e) {}

  /* =======================================================================
   * 11. navigator.plugins / mimeTypes
   *     Chrome 桌面：5 个 PDF 插件、2 个 mimeType。长度 0 是最烂的移动特征。
   * ===================================================================== */
  try {
    var PLUGIN_DEFS = [
      ['PDF Viewer', 'internal-pdf-viewer', 'Portable Document Format'],
      ['Chrome PDF Viewer', 'internal-pdf-viewer', 'Portable Document Format'],
      ['Chromium PDF Viewer', 'internal-pdf-viewer', 'Portable Document Format'],
      ['Microsoft Edge PDF Viewer', 'internal-pdf-viewer', 'Portable Document Format'],
      ['WebKit built-in PDF', 'internal-pdf-viewer', 'Portable Document Format']
    ];
    var pluginObjs = [];
    var pi;

    for (pi = 0; pi < PLUGIN_DEFS.length; pi++) {
      (function (def) {
        var plugin = {
          name: def[0],
          filename: def[1],
          description: def[2],
          length: 1
        };
        var mime = {
          type: 'application/pdf',
          suffixes: 'pdf',
          description: 'Portable Document Format',
          enabledPlugin: plugin,
          item: registerFn(function item() { return mime; }, 'fn'),
          namedItem: registerFn(function namedItem(k) {
            return k === 'application/pdf' ? mime : null;
          }, 'fn')
        };
        plugin[0] = mime;
        plugin.item = registerFn(function item(idx) {
          return idx === 0 ? mime : null;
        }, 'fn');
        plugin.namedItem = registerFn(function namedItem(k) {
          return (k === 'application/pdf' || k === 'text/pdf') ? mime : null;
        }, 'fn');
        pluginObjs.push(plugin);
      })(PLUGIN_DEFS[pi]);
    }

    var pluginArray = {
      length: pluginObjs.length,
      item: registerFn(function item(idx) {
        return (typeof idx === 'number' && idx >= 0 && idx < pluginObjs.length)
          ? pluginObjs[idx] : null;
      }, 'fn'),
      namedItem: registerFn(function namedItem(key) {
        var j;
        for (j = 0; j < pluginObjs.length; j++) {
          if (pluginObjs[j].name === key) {
            return pluginObjs[j];
          }
        }
        return null;
      }, 'fn'),
      refresh: registerFn(function refresh() { return undefined; }, 'fn')
    };
    for (pi = 0; pi < pluginObjs.length; pi++) {
      pluginArray[pi] = pluginObjs[pi];
    }
    try {
      Object.defineProperty(pluginArray, Symbol.toStringTag, {
        value: 'PluginArray', configurable: true, enumerable: false
      });
    } catch (e) {}

    defineGetter(navTargets, 'plugins', function plugins() {
      return pluginArray;
    }, false);

    // mimeTypes：2 条，enabledPlugin 指回第一个 PDF 插件
    var firstPlugin = pluginObjs[0];
    var mimeArray = {
      length: 2,
      item: registerFn(function item(idx) {
        return (typeof idx === 'number' && idx >= 0 && idx < 2) ? mimeArray[idx] : null;
      }, 'fn'),
      namedItem: registerFn(function namedItem(key) {
        var j;
        for (j = 0; j < 2; j++) {
          if (mimeArray[j] && mimeArray[j].type === key) {
            return mimeArray[j];
          }
        }
        return null;
      }, 'fn'),
      refresh: registerFn(function refresh() { return undefined; }, 'fn')
    };
    mimeArray[0] = {
      type: 'application/pdf',
      suffixes: 'pdf',
      description: 'Portable Document Format',
      enabledPlugin: firstPlugin
    };
    mimeArray[1] = {
      type: 'text/pdf',
      suffixes: 'pdf',
      description: 'Portable Document Format',
      enabledPlugin: firstPlugin
    };
    try {
      Object.defineProperty(mimeArray, Symbol.toStringTag, {
        value: 'MimeTypeArray', configurable: true, enumerable: false
      });
    } catch (e) {}

    defineGetter(navTargets, 'mimeTypes', function mimeTypes() {
      return mimeArray;
    }, false);
  } catch (e) {}

  /* =======================================================================
   * 12. navigator.permissions.query('notifications')
   *     移动端常见返回 'denied'，桌面 Chrome 是 'prompt'。
   * ===================================================================== */
  try {
    var permHost = null;
    try {
      permHost = navigator.permissions || null;
    } catch (ep) {
      permHost = null;
    }
    var permTarget = null;
    if (permHost && typeof permHost.query === 'function') {
      permTarget = permHost;
    } else {
      var permProto = protoOf('Permissions');
      if (permProto && typeof permProto.query === 'function') {
        permTarget = permProto;
      }
    }
    if (permTarget) {
      var origQuery = permTarget.query;
      var patchedQuery = registerFn(function query(descriptor) {
        var name = descriptor && descriptor.name;
        if (name === 'notifications') {
          return Promise.resolve({
            state: 'prompt',
            name: 'notifications',
            onchange: null
          });
        }
        return origQuery.apply(this, arguments);
      }, 'fn');
      try {
        Object.defineProperty(permTarget, 'query', {
          value: patchedQuery,
          writable: true,
          configurable: true,
          enumerable: false
        });
      } catch (eq) {}
    }
  } catch (e) {}

  /* =======================================================================
   * 13. Notification.permission
   * ===================================================================== */
  // Notification.permission 是**构造函数上的静态访问器**，
  // Notification.prototype 上根本没有这个属性（实测 getOwnPropertyDescriptor 返回 undefined）。
  // 只装在 prototype 上 = 静默无效，真实值 'denied' 会原样泄漏。
  try {
    var NotifCtor = null;
    try {
      NotifCtor = window.Notification || null;
    } catch (eN) {
      NotifCtor = null;
    }
    if (NotifCtor) {
      defineGetter([NotifCtor], 'permission', function permission() {
        return 'default';
      }, false);
      // 静态方法 requestPermission 也要让它的返回值自洽
      var origReq = NotifCtor.requestPermission;
      if (typeof origReq === 'function') {
        try {
          Object.defineProperty(NotifCtor, 'requestPermission', {
            value: registerFn(function requestPermission() {
              return Promise.resolve('default');
            }, 'fn'),
            writable: true,
            configurable: true,
            enumerable: false
          });
        } catch (eR) {}
      }
    }
  } catch (e) {}

  /* =======================================================================
   * 14. 时区
   *     UA 报 Windows 桌面，时区就必须与系统一致；GeoIP 在中国时
   *     Asia/Shanghai + (-480) 才是自洽组合。两者必须同时改，
   *     只改一个会出现「timeZone=Asia/Shanghai 但 offset=0」的矛盾。
   * ===================================================================== */
  try {
    var dtfProto = (window.Intl && Intl.DateTimeFormat)
      ? Intl.DateTimeFormat.prototype : null;
    if (dtfProto && typeof dtfProto.resolvedOptions === 'function') {
      var origResolved = dtfProto.resolvedOptions;
      var patchedResolved = registerFn(function resolvedOptions() {
        var opts = origResolved.apply(this, arguments);
        try {
          opts.timeZone = 'Asia/Shanghai';
          if (!opts.locale) {
            opts.locale = 'zh-CN';
          }
          opts.calendar = 'gregory';
          opts.numberingSystem = 'latn';
        } catch (eo) {}
        return opts;
      }, 'fn');
      Object.defineProperty(dtfProto, 'resolvedOptions', {
        value: patchedResolved,
        writable: true,
        configurable: true,
        enumerable: false
      });
    }
  } catch (e) {}

  try {
    Object.defineProperty(Date.prototype, 'getTimezoneOffset', {
      value: registerFn(function getTimezoneOffset() {
        return -480;
      }, 'fn'),
      writable: true,
      configurable: true,
      enumerable: false
    });
  } catch (e) {}

  /* =======================================================================
   * 15. 屏幕几何
   * ===================================================================== */
  var scrTargets = [];
  try {
    scrTargets.push(protoOf('Screen'));
    if (typeof screen !== 'undefined') {
      scrTargets.push(screen);
    }
  } catch (e) {}

  defineGetter(scrTargets, 'width', function width() { return 1920; });
  defineGetter(scrTargets, 'height', function height() { return 1080; });
  defineGetter(scrTargets, 'availWidth', function availWidth() { return 1920; });
  // Windows 桌面最大化：1080 - 40px 任务栏
  defineGetter(scrTargets, 'availHeight', function availHeight() { return 1040; });
  defineGetter(scrTargets, 'availLeft', function availLeft() { return 0; });
  defineGetter(scrTargets, 'availTop', function availTop() { return 0; });
  defineGetter(scrTargets, 'colorDepth', function colorDepth() { return 24; });
  defineGetter(scrTargets, 'pixelDepth', function pixelDepth() { return 24; });

  /* =======================================================================
   * 16. window.outer*
   * ===================================================================== */
  // 注意：浏览器里 outerWidth/outerHeight/innerWidth 这些是 **window 实例的自有
  // 访问器**（实测 getOwnPropertyDescriptor(window,'outerWidth') 命中，owner=window），
  // 不是 Window.prototype 上的。只往 prototype 上装会被自有属性遮蔽 —— 不报错，但无效。
  // 所以这里**只**往实例装，并且不要在 prototype 上留一次「假成功」。
  try {
    function innerOf(prop, fallback) {
      return function () {
        var v;
        try {
          v = window[prop];
        } catch (ei) {
          v = fallback;
        }
        return (typeof v === 'number' && isFinite(v)) ? v : fallback;
      };
    }

    defineGetter([window], 'outerWidth', innerOf('innerWidth', 1920));
    defineGetter([window], 'outerHeight', innerOf('innerHeight', 969));
    // 注意：**不要**造 outerScreenX / outerScreenY —— Chrome 上根本没有这两个属性
    // （实测注入后会出现在 Object.getOwnPropertyNames(window) 里，属于自造指纹）。
    // screenX / screenY 在 Chrome 上是存在的，覆盖成 0 是安全的。
    defineGetter([window], 'screenX', function screenX() { return 0; });
    defineGetter([window], 'screenY', function screenY() { return 0; });
  } catch (e) {}

  /* =======================================================================
   * 17. 自检 / 门控回采
   *
   * 时序要点：本脚本比站点门控**先**执行，所以执行这一刻
   * __QW_BROWSER_SUPPORT_GATE_STATE__ 必然还不存在。
   * 这不影响有效性 —— 门控读的是 navigator.userAgent，我们在它读之前
   * 已经改好了；门控状态只能等 DOMContentLoaded 之后回采。
   * ===================================================================== */
  function readGlRenderer() {
    try {
      var c = document.createElement('canvas');
      var gl = c.getContext('webgl') || c.getContext('experimental-webgl');
      if (!gl) {
        return 'unavailable';
      }
      var ext = gl.getExtension('WEBGL_debug_renderer_info');
      if (ext) {
        return String(gl.getParameter(ext.UNMASKED_RENDERER_WEBGL));
      }
      return String(gl.getParameter(gl.RENDERER));
    } catch (e) {
      return 'error';
    }
  }

  function writeDataset(key, val) {
    try {
      var de = document.documentElement;
      if (!de) {
        return false;
      }
      if (de.dataset) {
        de.dataset[key] = val;
      } else {
        de.setAttribute('data-' + key.toLowerCase(), val);
      }
      return true;
    } catch (e) {
      return false;
    }
  }

  function buildSnapshot() {
    var snap = { ua: null, hc: null, dm: null, gl: 'skipped' };
    try { snap.ua = navigator.userAgent; } catch (e) {}
    try { snap.hc = navigator.hardwareConcurrency; } catch (e) {}
    try { snap.dm = navigator.deviceMemory; } catch (e) {}
    try { snap.gl = readGlRenderer(); } catch (e) {}
    return snap;
  }

  function serializeSnap(snap) {
    try {
      return JSON.stringify({
        ua: snap.ua,
        hc: snap.hc,
        dm: snap.dm,
        gl: snap.gl
      });
    } catch (e) {
      return '{}';
    }
  }

  function installReport(light) {
    var snap = null;

    function emitSpoof() {
      if (!snap) {
        snap = buildSnapshot();
      }
      if (!writeDataset('aihubSpoof', serializeSnap(snap))) {
        // documentElement 还没出来（极早期注入），等下一拍
        return false;
      }
      try {
        console.log('[aihub] spoof ok', snap.ua, snap.hc);
      } catch (e) {}
      return true;
    }

    function emitGate() {
      var g = null;
      var u = null;
      try { g = window.__QW_BROWSER_SUPPORT_GATE_STATE__ || null; } catch (e1) {}
      try { u = window.__QW_BROWSER_UPGRADE_STATE__ || null; } catch (e2) {}
      var payload = '{"gate":null,"upgrade":null}';
      try {
        payload = JSON.stringify({ gate: g, upgrade: u });
      } catch (e3) {
        payload = '{"error":"serialize"}';
      }
      writeDataset('aihubGate', payload);
      return !!(g || u);
    }

    // 立即可写就写，否则等 DOM
    if (document.documentElement) {
      emitSpoof();
    }

    var gateTries = 0;
    function probeGate() {
      gateTries++;
      var got = emitGate();
      if (!got && gateTries < 6) {
        setTimeout(probeGate, 250);
      }
    }

    function onReady() {
      emitSpoof();
      probeGate();
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', onReady, false);
    } else {
      onReady();
    }
    // 兜底：站点脚本可能拦住 DOMContentLoaded
    setTimeout(onReady, 1500);
    void light;
  }

  installReport(false);
  })(pageWin, pageWin.document, pageWin.navigator, exportFn);
})();