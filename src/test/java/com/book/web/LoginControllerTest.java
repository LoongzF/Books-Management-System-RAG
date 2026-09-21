package com.book.web;

import com.book.domain.ReaderCard;
import com.book.service.LoginService;
import org.testng.Assert;
import org.testng.annotations.Test;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * 登录后会话里<b>只能存在本端的门票</b>（spec §6.3「读者端物理上无法取得管理端数据」）。
 *
 * <h3>为什么这条必须单独钉住</h3>
 * RAG 的权限闸门（{@code AbstractRagController#checkAccess}）判据是"<b>本端门票是否存在</b>"，
 * 而不是"是不是只有本端门票"。于是同一个浏览器里"读者登录 → 不登出，管理员再登录"会留下
 * <b>两张门票</b>，此后读者按 F5 就能调 {@code /api/rag/admin/ask} 拿到馆藏状态。
 * 这不是闸门写错了（它对单张门票的会话是正确且被 {@code RagEndpointTest} 覆盖的），
 * 而是<b>会话不变量</b>被破坏 —— 所以修复与断言都在写入会话的这一侧。
 *
 * <p>三条用例：两个方向各一条（后登的一端挤掉先登的一端），外加一条"登录失败不动会话"。
 * 失败分支刻意不清理门票：一次密码打错不该把用户已有的会话踢下线。
 *
 * <h3>为什么用 {@code java.lang.reflect.Proxy} 造请求与会话</h3>
 * 本项目锁定的 {@code servlet-api} 是 2008 年的 {@code 3.0-alpha-1}，缺
 * {@code javax.servlet.SessionCookieConfig}，spring-test 的 {@code mock.web} 包在该 jar 下
 * 加载即炸（详见 {@code com.book.rag.web.FakeHttpSession} 的说明）。{@code LoginController}
 * 只用到 {@code getParameter} 与 {@code getSession} 两个方法，动态代理足以驱动它，
 * 且不必改 pom、不必为测试新增一个手写实现类。
 *
 * <p>无共享可变实例字段：替身与其状态全部由方法内局部变量持有。
 */
public class LoginControllerTest {

    private static final String KEY_ADMIN = "admin";
    private static final String KEY_READER = "readercard";

    /**
     * <b>核心用例</b>：先登读者、再登管理员，会话里必须只剩管理员门票。
     *
     * <p>修复前这里会红：{@code readercard} 仍在，读者随即可以访问管理端接口。
     */
    @Test
    public void 先登读者再登管理员时会话里只剩管理员门票() {
        Map<String, Object> attributes = newAttributes();
        HttpSession session = session(attributes);
        // 模拟"读者刚登录过，但没有登出"
        attributes.put(KEY_READER, new ReaderCard());

        Map<String, Object> res = login(controller(true, false), session, "10000001", "admin-pwd");

        Assert.assertEquals(res.get("stateCode"), "1", "应该是管理员登录成功");
        Assert.assertNotNull(session.getAttribute(KEY_ADMIN), "管理员门票必须写入");
        Assert.assertNull(session.getAttribute(KEY_READER),
                "读者门票必须被清掉 —— 留着它，读者就能调 /api/rag/admin/* 拿到馆藏状态");
    }

    /** 反向：先登管理员、再登读者，会话里必须只剩读者门票。 */
    @Test
    public void 先登管理员再登读者时会话里只剩读者门票() {
        Map<String, Object> attributes = newAttributes();
        HttpSession session = session(attributes);
        attributes.put(KEY_ADMIN, new Object());

        Map<String, Object> res = login(controller(false, true), session, "10000002", "reader-pwd");

        Assert.assertEquals(res.get("stateCode"), "2", "应该是读者登录成功");
        Assert.assertNotNull(session.getAttribute(KEY_READER), "读者门票必须写入");
        Assert.assertNull(session.getAttribute(KEY_ADMIN),
                "管理员门票必须被清掉 —— 留着它，读者就能调 /api/rag/admin/* 拿到馆藏状态");
    }

    /** 登录失败不该动会话：一次密码打错，不该把用户已有的登录态踢下线。 */
    @Test
    public void 登录失败不清除已有门票() {
        Map<String, Object> attributes = newAttributes();
        HttpSession session = session(attributes);
        Object existing = new Object();
        attributes.put(KEY_ADMIN, existing);

        Map<String, Object> res = login(controller(false, false), session, "10000003", "wrong");

        Assert.assertEquals(res.get("stateCode"), "0", "账号或密码错误");
        Assert.assertSame(session.getAttribute(KEY_ADMIN), existing,
                "登录失败不是「换端」，已有门票应原样保留");
        Assert.assertNull(session.getAttribute(KEY_READER), "失败时不该凭空写入另一端的门票");
    }

    // ==================== 夹具 ====================

    /** 只有这两个测试需要的 {@link LoginService} 替身；三个被用到的方法全部覆写，不碰数据库。 */
    private static LoginController controller(final boolean adminMatches, final boolean readerMatches) {
        LoginService service = new LoginService() {
            @Override
            public boolean hasMatchAdmin(int adminId, String password) {
                return adminMatches;
            }

            @Override
            public boolean hasMatchReader(int readerId, String passwd) {
                return readerMatches;
            }

            @Override
            public ReaderCard findReaderCardByUserId(int readerId) {
                ReaderCard card = new ReaderCard();
                card.setReaderId(readerId);
                card.setName("测试读者");
                return card;
            }
        };
        LoginController controller = new LoginController();
        controller.setLoginService(service);
        return controller;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> login(LoginController controller, HttpSession session,
                                             String id, String passwd) {
        Map<String, String> params = new HashMap<String, String>();
        params.put("id", id);
        params.put("passwd", passwd);
        return (Map<String, Object>) controller.loginCheck(request(params, session));
    }

    private static Map<String, Object> newAttributes() {
        return new HashMap<String, Object>();
    }

    // ---------------- 请求/会话替身（动态代理） ----------------

    private static HttpServletRequest request(final Map<String, String> params, final HttpSession session) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                LoginControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("getParameter".equals(name)) {
                            return params.get((String) args[0]);
                        }
                        if ("getSession".equals(name)) {
                            // 无参与带参重载在这里是同一件事：本用例的会话总是"已存在"
                            return session;
                        }
                        if ("toString".equals(name)) {
                            return "fake-request";
                        }
                        if ("hashCode".equals(name)) {
                            return Integer.valueOf(System.identityHashCode(proxy));
                        }
                        if ("equals".equals(name)) {
                            return Boolean.valueOf(proxy == args[0]);
                        }
                        throw new UnsupportedOperationException(
                                "本替身不实现 " + name + "；LoginController 只应使用 getParameter / getSession");
                    }
                });
    }

    private static HttpSession session(final Map<String, Object> attributes) {
        return (HttpSession) Proxy.newProxyInstance(
                LoginControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpSession.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("getAttribute".equals(name)) {
                            return attributes.get((String) args[0]);
                        }
                        if ("setAttribute".equals(name)) {
                            attributes.put((String) args[0], args[1]);
                            return null;
                        }
                        if ("removeAttribute".equals(name)) {
                            attributes.remove((String) args[0]);
                            return null;
                        }
                        if ("toString".equals(name)) {
                            return "fake-session";
                        }
                        if ("hashCode".equals(name)) {
                            return Integer.valueOf(System.identityHashCode(proxy));
                        }
                        if ("equals".equals(name)) {
                            return Boolean.valueOf(proxy == args[0]);
                        }
                        throw new UnsupportedOperationException("本替身不实现 " + name);
                    }
                });
    }
}
