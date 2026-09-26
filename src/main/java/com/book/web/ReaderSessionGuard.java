package com.book.web;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

/**
 * 读者端页面的会话守卫。集中一处，避免五个控制器方法各写一遍判断。
 *
 * <h3>要解决的两个问题</h3>
 * <ol>
 *   <li><b>未登录直接访问 → 500。</b>原实现从会话取出 {@code readercard} 后立刻
 *       {@code getReaderId()}，门票不在就抛 NPE。用户看到的是"服务器错误"，
 *       既看不懂也不好排查。这类应送去登录页。</li>
 *   <li><b>登的是管理员 → 被踢回登录页，且重登同一个账号仍然进不来。</b>
 *       端别不符不是"没登录"，重新登录解决不了 —— 除非换成读者账号。
 *       把这类用户送去登录页等于把人推进死循环。正确做法是送去**他自己那一端**
 *       （管理员首页），那里每一项都是他能用的。</li>
 * </ol>
 *
 * <h3>为什么不直接用 RagProperties 那套 401/403 分级</h3>
 * 那套是给 JSON 接口用的：前端按 stateCode 决定"跳转"还是"原地提示"。
 * 这里是服务端渲染的页面，没有前端脚本参与，因此直接选择跳转目标：
 * 未登录 → 登录页；登错端 → 本端首页。行为等价，但少一层前端配合。
 */
final class ReaderSessionGuard {

    /** 管理员会话门票键，与 {@code LoginController} 写入的键一致。 */
    private static final String SESSION_KEY_ADMIN = "admin";

    private ReaderSessionGuard() {
    }

    /**
     * 读者端页面的统一前置检查。
     *
     * @return {@code null} 表示放行；否则返回应当重定向到的地址
     *         （未登录 → {@code /login.html}；登的是管理员 → {@code /admin_main.html}）
     */
    static String redirectIfNotReader(HttpServletRequest request) {
        Object readerCard = request.getSession().getAttribute("readercard");
        if (readerCard != null) {
            return null;
        }
        // 门票不在。再看管理员门票在不在 —— 在就说明"已登录但走错了端"。
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(SESSION_KEY_ADMIN) != null) {
            return "/admin_main.html";
        }
        return "/login.html";
    }
}
