/* ===========================================================================
   appearance.js —— 界面风格切换
   ---------------------------------------------------------------------------
   两种风格：
     neo    Neo-Brutalism（新派粗野）—— 多色印刷、硬边框、机械反馈。默认。
     notion Notion 笔记           —— 极细发丝线、纯白画布、低饱和标记。

   工作机制（三步，缺一不可）：

   1) 属性挂载点。风格属性同时支持挂在 <html> 与 <body> 上：
        · 本文件在 <head> 里同步执行，先把属性写到 document.documentElement，
          这样样式表生效时属性已经就位，**不会出现首屏"先粗野后变笔记"的闪烁**；
        · 片段 sidebar.jspf 另外从 Cookie 读一次写到 <body>，作为 JS 被禁用
          或执行失败时的兜底，保证服务端渲染也能得到正确风格。
      两处 CSS 选择器都写了（html[...] body.neo 与 body.neo[...]），所以两种挂载点都生效。

   2) 持久化用 Cookie 而不是 localStorage。原因是本项目页面由 JSP 服务端渲染，
      Cookie 能被服务端 EL 直接读到（${cookie.libAppearance.value}），
      首屏就能给出正确风格；localStorage 只有 JS 能读，服务端渲染阶段拿不到，
      必定闪烁。代价是 Cookie 会随每次请求发送（约 20 字节，可忽略）。

   3) 切换即写 Cookie 并刷新。不做局部重绘：整站 21 个页面、上百条样式规则，
      只重绘当前页会让"换风格"这件事在不同页面表现不一致；
      刷新一次（约 0.2 秒）换来风格在全站一致，是划算的取舍。
   =========================================================================== */

(function () {
    'use strict';

    var COOKIE = 'libAppearance';
    var STYLES = ['neo', 'notion'];
    var DEFAULT_STYLE = 'neo';

    function readCookie(name) {
        var key = encodeURIComponent(name) + '=';
        var parts = document.cookie ? document.cookie.split('; ') : [];
        for (var i = 0; i < parts.length; i++) {
            if (parts[i].indexOf(key) === 0) {
                return decodeURIComponent(parts[i].slice(key.length));
            }
        }
        return null;
    }

    function writeCookie(name, value) {
        // 一年有效期；path=/ 让全站所有页面共享同一选择
        var d = new Date();
        d.setTime(d.getTime() + 365 * 24 * 60 * 60 * 1000);
        document.cookie = encodeURIComponent(name) + '=' + encodeURIComponent(value) +
            '; expires=' + d.toUTCString() + '; path=/; SameSite=Lax';
    }

    function normalize(v) {
        return STYLES.indexOf(v) >= 0 ? v : DEFAULT_STYLE;
    }

    // ---- 1) 尽早在 <html> 上挂属性 ----
    var current = normalize(readCookie(COOKIE));
    document.documentElement.setAttribute('data-appearance', current);

    window.LibAppearance = {
        /** 当前风格 */
        current: function () { return current; },
        /** 切换风格：写 Cookie 并刷新页面 */
        use: function (style) {
            var next = normalize(style);
            if (next === current) { return false; }
            writeCookie(COOKIE, next);
            window.location.reload();
            return true;
        }
    };

    // ---- 2) 绑定切换控件（脚本在 <head> 执行，此刻按钮还不存在，故等 DOM 就绪）----
    function bind() {
        var buttons = document.querySelectorAll('[data-appearance-set]');
        for (var i = 0; i < buttons.length; i++) {
            (function (btn) {
                var style = normalize(btn.getAttribute('data-appearance-set'));
                if (style === current) { btn.classList.add('is-current'); }
                btn.addEventListener('click', function (e) {
                    e.preventDefault();
                    window.LibAppearance.use(style);
                });
            })(buttons[i]);
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', bind);
    } else {
        bind();
    }
})();
