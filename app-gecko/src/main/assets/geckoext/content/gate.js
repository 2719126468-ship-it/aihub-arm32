/* ==========================================================================
 * 千问门控自检（document_idle 阶段）
 *
 * 背景（实测逆向结论，见 docs/qianwen-browser-gate.md）：
 *   qianwen 首页 <head> 里有一段同步内联脚本，判两件事：
 *     1) UA 里的 Chrome/Firefox/Edge/Safari 版本号 >= {chrome:71, firefox:78, ...}
 *     2) 6 项 ES/DOM 特性：Symbol / ResizeObserver / IntersectionObserver /
 *        unicode property escape / regex lookbehind / CSSStyleSheet 构造器
 *   不满足就 document.write 整页替换成「浏览器运行环境异常」。
 *   它**没有**任何 ABI / 32 位 / 内存 / GPU 检测。
 *
 * 这段脚本不负责改门控（UA 是引擎级覆盖、特性是 GeckoView 128 原生满足），
 * 它只做一件事：把门控自己的结论读回来，通过 runtime.sendMessage 送到 logcat。
 * 这就是"如果 supported=false 会给出精确 reasonCode"的实现。
 * ========================================================================== */
(function () {
  'use strict';

  function collect() {
    var g = null, u = null;
    try {
      g = window.__QW_BROWSER_SUPPORT_GATE_STATE__ || null;
    } catch (e) { g = null; }
    try {
      u = window.__QW_BROWSER_UPGRADE_STATE__ || null;
    } catch (e) { u = null; }

    // 门控失败时页面会把 body 替换成提示文案，抓一段文本作为旁证
    var bodyHint = '';
    try {
      var t = document.body ? String(document.body.innerText || '') : '';
      if (/浏览器|异常|升级|不支持/.test(t)) {
        bodyHint = t.replace(/\s+/g, ' ').slice(0, 200);
      }
    } catch (e) { /* ignore */ }

    return {
      kind: 'gate-state',
      url: String(location.href),
      // JSON 化：门控对象可能带不可枚举字段，尽量平铺
      gate: g,
      upgrade: u,
      gateKeys: g ? Object.keys(g) : null,
      bodyHint: bodyHint,
      // 兜底：如果门控全局变量不存在（新版本改了变量名），
      // 至少报出 UA 与 6 项特性，人工判断用
      ua: navigator.userAgent,
      feat: {
        symbol: typeof Symbol === 'function',
        resizeObserver: 'ResizeObserver' in window,
        intersectionObserver: 'IntersectionObserver' in window,
        unicodePropEscape: (function () { try { new RegExp('\\p{Letter}', 'u'); return true; } catch (e) { return false; } })(),
        lookbehind: (function () { try { new RegExp('(?<=a)b'); return true; } catch (e) { return false; } })(),
        cssStyleSheet: (function () { try { return typeof CSSStyleSheet === 'function'; } catch (e) { return false; } })()
      }
    };
  }

  function send(payload, attempt) {
    var n = attempt || 0;
    try {
      if (typeof browser !== 'undefined' && browser.runtime && browser.runtime.sendMessage) {
        browser.runtime.sendMessage(payload);
      }
      return;
    } catch (e) { /* fallthrough */ }
    // sendMessage 失败常见于扩展上下文尚未就绪，重试几次即可
    if (n < 5) {
      setTimeout(function () { send(payload, n + 1); }, 600);
    }
  }

  function fire() {
    // 只对上 AI 站点跑，避免每个页面都刷日志
    var href = String(location.href);
    if (!/qianwen\.com|yuanbao\.tencent\.com|kimi\.com|chatglm\.cn|z\.ai/.test(href)) {
      return;
    }
    var payload = collect();
    send(payload);

    // 再延迟 2.5s 抓一次：门控可能在 DOMContentLoaded 之后才写状态
    setTimeout(function () {
      var second = collect();
      second.kind = 'gate-state-late';
      send(second);
    }, 2500);
  }

  if (document.readyState === 'complete' || document.readyState === 'interactive') {
    fire();
  } else {
    document.addEventListener('DOMContentLoaded', fire, { once: true });
    // 兜底：某些 SPA 会延迟替换 body，wait 到 load
    window.addEventListener('load', function () {
      setTimeout(fire, 300);
    }, { once: true });
  }
})();
