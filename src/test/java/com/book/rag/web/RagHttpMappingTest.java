package com.book.rag.web;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * RAG 端点的 <b>HTTP 契约</b>：路径、方法动词、以及"一律 JSON"。
 *
 * <h3>为什么单独一层，而不是用 MockMvc</h3>
 * 本项目的 {@code servlet-api} 是 2008 年的 {@code 3.0-alpha-1}，缺
 * {@code javax.servlet.SessionCookieConfig}；spring-test 的 {@code mock.web} 包
 * （{@code MockHttpServletRequest/MockHttpSession} 都经 {@code MockServletContext}）
 * 在这个 jar 下类初始化即 {@code NoClassDefFoundError}，实测确认无法绕开。
 * 而客户端一侧的 {@code HttpServletRequest} 为 Servlet 2.4 形态，缺
 * {@code getPart/getServletContext().getVirtualServerName()} 等，自己实现同样不可行。
 * 换 servlet-api 要改 {@code pom.xml}，违反本任务的零新增依赖约束。
 *
 * <p>于是把 HTTP 契约拆成可以直接读注解的两半：<b>方法体的行为</b>由
 * {@link RagEndpointTest} 真实驱动，<b>映射与 {@code @ResponseBody}</b> 在这里按注解断言。
 * 二者合起来覆盖"请求打进来会得到什么响应"。
 *
 * <p>路径用<b>类级 + 方法级拼接</b>求出，正是 Spring 的组合方式（{@code @RequestMapping}
 * 的 {@code value} 以 {@code /} 结尾时不加分隔符）。
 *
 * <h3>本层拦得住什么</h3>
 * 少写 {@code method = POST}（读写接口都会接受 GET）、路径写错（Task 6 的 AJAX 404）、
 * 忘了 {@code @ResponseBody}、或给读者端顺手复制了一个 {@code /rebuild}。
 *
 * <p>其中"忘了 {@code @ResponseBody}"这条的失败形态是<b>静默</b>的：控制器由
 * {@code book-servlet.xml} 扫描，那个 servlet <b>有</b> {@code InternalResourceViewResolver}，
 * 于是返回视图名不会报错，而是渲染出一个 <b>200 的 JSP</b>（body 是一段 HTML，
 * 前端 jQuery 的 {@code success} 回调照常触发，只是解析不出任何字段）。
 * 断言注解是本仓库唯一能在编译期外拦住它的机械手段。
 */
public class RagHttpMappingTest {

    // ==================== 路径与方法动词 ====================

    /** 管理端四个接口的路径与动词必须与 spec §7 / Task 6 的调用一致。 */
    @Test
    public void 管理端接口路径与动词符合契约() {
        Map<String, RequestMethod> expected = new HashMap<String, RequestMethod>();
        expected.put("/api/rag/admin/ask", RequestMethod.POST);
        expected.put("/api/rag/admin/references", RequestMethod.GET);
        expected.put("/api/rag/admin/rebuild", RequestMethod.POST);
        expected.put("/api/rag/admin/status", RequestMethod.GET);

        assertMappings(AdminRagController.class, expected);
    }

    /** 读者端三个接口同上；没有 rebuild。 */
    @Test
    public void 读者端接口路径与动词符合契约() {
        Map<String, RequestMethod> expected = new HashMap<String, RequestMethod>();
        expected.put("/api/rag/reader/ask", RequestMethod.POST);
        expected.put("/api/rag/reader/references", RequestMethod.GET);
        expected.put("/api/rag/reader/status", RequestMethod.GET);

        assertMappings(ReaderRagController.class, expected);
    }

    /**
     * 每个端点都必须带 {@code @ResponseBody}。
     *
     * <p>漏了它的后果很隐蔽：{@code book-servlet.xml} 配了视图解析器，
     * 请求会得到 <b>200 + 一段渲染出来的 JSP</b>，而不是 500。
     */
    @Test
    public void 每个端点都标注ResponseBody返回JSON() {
        assertAllResponseBody(AdminRagController.class);
        assertAllResponseBody(ReaderRagController.class);
    }

    /**
     * <b>读者端不得有任何形式的 rebuild 端点。</b>
     *
     * <p>这条约束要挡的是"映射被顺手挪到共用基类里"——那样读者端会连同实现一起继承过去。
     * 因此这里连<b>继承来的</b>映射一起枚举：只要 {@code ReaderRagController} 上能反射出
     * 一条路径含 {@code rebuild} 的映射，无论它写在本类还是父类，都会失败。
     */
    @Test
    public void 读者端不存在任何rebuild端点包括继承来的() {
        for (String path : collectMappings(ReaderRagController.class).keySet()) {
            Assert.assertFalse(path.contains("rebuild"),
                    "读者端不得映射重建接口，发现：" + path);
        }

        // 基类本身也不得声明 rebuild 的映射（实现可以共用，映射不行）
        for (String path : collectMappings(AbstractRagController.class).keySet()) {
            Assert.assertFalse(path.contains("rebuild"),
                    "共用的基类不得声明 rebuild 映射，否则读者端会继承过去，发现：" + path);
        }
    }

    /**
     * 管理端确实存在 rebuild —— 上面那条"读者端没有"必须配一条"管理端有"，
     * 否则一个谁都没映射 rebuild 的实现也能让那两条断言变绿。
     */
    @Test
    public void 管理端确实提供rebuild端点() {
        Assert.assertTrue(collectMappings(AdminRagController.class).keySet()
                        .contains("/api/rag/admin/rebuild"),
                "管理端必须提供重建接口，实际：" + collectMappings(AdminRagController.class).keySet());
    }

    /**
     * 控制器类上不得有 {@code @ResponseBody}-之外的返回视图风险：
     * 每个公开端点的返回类型必须是 {@code Map}（Jackson 直接序列化），
     * 不是 {@code String} / {@code ModelAndView}。
     */
    @Test
    public void 端点返回类型必须是Map而非视图名() {
        assertMapReturnTypes(AdminRagController.class);
        assertMapReturnTypes(ReaderRagController.class);
    }

    // ==================== 断言工具 ====================

    private static void assertMappings(Class<?> controller, Map<String, RequestMethod> expected) {
        Map<String, RequestMethod> actual = collectMappings(controller);

        Assert.assertEquals(actual.keySet(), expected.keySet(),
                controller.getSimpleName() + " 的端点集合不符；实际：" + actual);

        for (Map.Entry<String, RequestMethod> entry : expected.entrySet()) {
            Assert.assertEquals(actual.get(entry.getKey()), entry.getValue(),
                    entry.getKey() + " 的 HTTP 方法不符（读接口必须显式 GET，写接口必须显式 POST）");
        }
    }

    /**
     * 收集一个类（含其父类）上全部 {@code @RequestMapping}：
     * 类级前缀 + 方法级路径 → 动词。方法级未写 {@code method} 时记为 {@code null}
     * （Spring 会接受任意动词 —— 这里的断言刻意不容忍这种写法）。
     */
    private static Map<String, RequestMethod> collectMappings(Class<?> controller) {
        Map<String, RequestMethod> mappings = new HashMap<String, RequestMethod>();

        RequestMapping classMapping = controller.getAnnotation(RequestMapping.class);
        String prefix = classMapping == null || classMapping.value().length == 0
                ? "" : classMapping.value()[0];
        if (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }

        for (Method method : allMethods(controller)) {
            RequestMapping mapping = method.getAnnotation(RequestMapping.class);
            if (mapping == null) {
                continue;
            }
            String path = mapping.value().length == 0 ? "" : mapping.value()[0];
            RequestMethod verb = mapping.method().length == 0 ? null : mapping.method()[0];
            mappings.put(prefix + path, verb);
        }
        return mappings;
    }

    private static void assertAllResponseBody(Class<?> controller) {
        for (Method method : allMethods(controller)) {
            if (method.getAnnotation(RequestMapping.class) == null) {
                continue;
            }
            Assert.assertNotNull(method.getAnnotation(ResponseBody.class),
                    controller.getSimpleName() + "." + method.getName()
                            + " 缺少 @ResponseBody —— book-servlet.xml 有视图解析器，"
                            + "返回视图名不会 500，而是静默渲染出一个 200 的 JSP");
        }
    }

    private static void assertMapReturnTypes(Class<?> controller) {
        for (Method method : allMethods(controller)) {
            if (method.getAnnotation(RequestMapping.class) == null) {
                continue;
            }
            Assert.assertTrue(Map.class.isAssignableFrom(method.getReturnType()),
                    controller.getSimpleName() + "." + method.getName() + " 必须返回 Map（JSON），实际返回 "
                            + method.getReturnType().getName() + " —— 返回 String/ModelAndView 会被当作视图名");
        }
    }

    /** 本类及其父类的全部方法（父类在前，便于稳定输出）。 */
    private static List<Method> allMethods(Class<?> controller) {
        List<Method> methods = new ArrayList<Method>();
        methods.addAll(Arrays.asList(controller.getDeclaredMethods()));
        Class<?> parent = controller.getSuperclass();
        if (parent != null && parent != Object.class) {
            methods.addAll(Arrays.asList(parent.getDeclaredMethods()));
        }
        return methods;
    }
}
