package com.book.rag.web;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;

/**
 * RAG 控制器必须由<b>哪一个</b> DispatcherServlet 的上下文扫描 —— 这条约束锁在不显眼的地方，
 * 却决定了全部 RAG 接口是 200 还是 404。
 *
 * <h3>为什么这里断言的是 XML 文件而不是"跑一次看看"</h3>
 * 排错代价不对称：注册到<b>错</b>的上下文时，Spring 启动日志一切正常 ——
 * 你会在日志里看到 {@code Mapped "{[/api/rag/admin/ask],methods=[POST]}"}，
 * 然后请求 404。日志说映射成功了，请求说没有，两者都不撒谎，只是说的不是同一个 servlet。
 * 一条静态断言比一轮"起服务 + curl + 读日志"便宜得多，且失败信息能直接说清原因。
 *
 * <h3>事实（已实测，非推测）</h3>
 * <ul>
 *   <li>{@code web.xml} 给 {@code rest} 的 url-pattern 是 <b>{@code "/api/"}</b>。
 *       按 Servlet 规范，只有以 {@code /*} 结尾的 url-pattern 才是路径映射；
 *       {@code "/api/"} 被当作对 {@code /api/} 这一个精确路径的映射。
 *       因此 {@code /api/rag/...} 由 {@code book} servlet 的 {@code "/"} 默认映射处理；</li>
 *   <li>实测：把扫描放进 {@code rest-servlet.xml} 时，{@code GET /api/rag/reader/status}
 *       返回 <b>404</b>；{@code /api/loginCheck} 返回 200，但那是因为
 *       <b>{@code book-servlet.xml} 同样扫描了 {@code com.book.web}</b> ——
 *       两个上下文都注册了它，而真正接单的是 {@code book} 那个；</li>
 *   <li>实测：扫描改到 {@code book-servlet.xml} 后，七个 RAG 接口全部按预期响应。</li>
 * </ul>
 *
 * <p>注意本用例<b>只</b>约束"扫描在哪"，不约束"是否 {@code @ResponseBody}" ——
 * 后者由 {@link RagHttpMappingTest} 覆盖。JSON 是接口契约，不该依赖
 * "恰好哪个 servlet 没有视图解析器"。
 */
public class RagServletWiringTest {

    private static final String BOOK_SERVLET = "src/main/webapp/WEB-INF/book-servlet.xml";
    private static final String REST_SERVLET = "src/main/webapp/WEB-INF/rest-servlet.xml";

    private static final String RAG_WEB_SCAN = "base-package=\"com.book.rag.web\"";

    /** RAG 控制器由 {@code book-servlet.xml} 扫描 —— 它是实际处理 {@code /api/*} 的那个 servlet。 */
    @Test
    public void RAG控制器由bookServlet扫描() throws IOException {
        String xml = read(BOOK_SERVLET);
        Assert.assertTrue(xml.contains(RAG_WEB_SCAN),
                BOOK_SERVLET + " 必须扫描 com.book.rag.web —— 它才是处理 /api/* 的 DispatcherServlet。"
                        + "注册到 rest 上下文里会启动无异常、映射日志正常、请求却全部 404。");
    }

    /**
     * 且<b>不</b>由 {@code rest-servlet.xml} 扫描。
     *
     * <p>这一半不是凑数：两个上下文都注册同一组 {@code @RequestMapping} 时，
     * 请求走哪个 servlet 由 url-pattern 决定，行为会变得无从推断 ——
     * 而且 REST 的那个永远接不到单（见类注释）。宁可只注册一处。
     */
    @Test
    public void RAG控制器不由restServlet扫描() throws IOException {
        String xml = read(REST_SERVLET);
        Assert.assertFalse(xml.contains(RAG_WEB_SCAN),
                REST_SERVLET + " 不应扫描 com.book.rag.web：/api/ 不是路径映射，"
                        + "该上下文里的 RAG 映射永远收不到请求（日志会显示映射成功，请求却 404）。");
    }

    /** 扫描范围只到 {@code com.book.rag.web}：把整个 RAG 模块扫进 web 上下文会重复注册服务层 bean。 */
    @Test
    public void bookServlet只扫描RAG的web子包() throws IOException {
        String xml = read(BOOK_SERVLET);
        Assert.assertFalse(xml.contains("base-package=\"com.book.rag\""),
                BOOK_SERVLET + " 只应扫描 com.book.rag.web；服务层组件由 book-context.xml 扫描，"
                        + "重复扫描会得到两份单例（含两个 IndexService 的 status 状态）。");
    }

    /**
     * 读项目根下的文件。<b>不假定工作目录</b>：先按相对路径找，找不到再向上逐级找
     * （某些 IDE/CI 会把工作目录设在模块子目录里）。找不到时给出明确消息，
     * 而不是让断言以"xml 里没有这段文字"的假象失败。
     */
    private static String read(String relativePath) throws IOException {
        File file = locate(relativePath);
        Assert.assertNotNull(file,
                "找不到 " + relativePath + "（工作目录：" + new File(".").getAbsolutePath()
                        + "）—— 本用例读取的是 webapp 下的源文件，需在项目根下运行");

        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static File locate(String relativePath) {
        File directory = new File(".").getAbsoluteFile();
        for (int depth = 0; depth < 4 && directory != null; depth++) {
            File candidate = new File(directory, relativePath);
            if (candidate.isFile()) {
                return candidate;
            }
            directory = directory.getParentFile();
        }
        return null;
    }
}
