package com.book.rag.web;

import com.book.rag.qa.AdminContextBuilder;
import com.book.rag.qa.ContextBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * 管理端 RAG 接口：前缀 {@code /api/rag/admin}。
 *
 * <table>
 *   <tr><th>方法</th><th>路径</th><th>实现</th></tr>
 *   <tr><td>POST</td><td>{@code /ask}</td><td>{@link #ask} —— 参数 {@code question}</td></tr>
 *   <tr><td>GET</td><td>{@code /references}</td><td>{@link #references} —— 最近一次问答的引用</td></tr>
 *   <tr><td>POST</td><td>{@code /rebuild}</td><td>{@link #rebuild} —— <b>管理端独有</b></td></tr>
 *   <tr><td>GET</td><td>{@code /status}</td><td>{@link #status} —— 知识库状态</td></tr>
 * </table>
 *
 * <h3>权限</h3>
 * 每个方法的第一句都是 {@link #checkAccess(HttpServletRequest)}（继承自
 * {@link AbstractRagController}，{@code final} 不可覆写）：会话里没有 {@code admin} 一律
 * {@code 403}。读者拿着自己的 {@code readercard} 会话打进来同样被拒 ——
 * 校验的是<b>端别</b>，不是"是否已登录"。
 *
 * <h3>视角</h3>
 * 注入的是 {@link AdminContextBuilder} 的<b>具体类型</b>：本端能看到馆藏状态，
 * 且会实时查询当期 {@code book_info.state}（见该类说明）。
 *
 * <h3>为什么每个动词都在本类里显式覆写一遍</h3>
 * 映射本身写在基类，这里覆写只是加 {@code @ResponseBody} 与 {@code @Override} 的<b>声明</b>，
 * 行为零差异。这样做的唯一理由是让本类读起来是一张完整的接口清单 ——
 * 评审时不必再去父类里翻"到底还继承了哪些端点"。刻意不加 {@code @RequestMapping}
 * 覆写：路径一旦在两个类里各写一份，就会出现"改了基类忘了子类"的分叉。
 *
 * <p>本类由 {@code book-servlet.xml} 扫描 —— {@code /api/*} 实际由 {@code book} servlet
 * 处理（{@code web.xml} 给 {@code rest} 的 {@code "/api/"} 不以 {@code /*} 结尾，
 * 按 Servlet 规范是对单个精确路径的映射，不是路径映射；详见
 * {@code RagServletWiringTest} 的类注释）。因此<b>所有</b>方法都是 {@code @ResponseBody}
 * 返回 JSON，<b>绝不返回视图名</b>：这个 servlet <b>有</b>
 * {@code InternalResourceViewResolver}，漏写 {@code @ResponseBody} 不会报错，
 * 而是静默渲染出一个 <b>200 的 JSP</b> —— 那比 500 难发现得多。
 * 页面跳转由前端 {@code window.location} 完成。
 */
@Controller
@RequestMapping("/api/rag/admin")
public class AdminRagController extends AbstractRagController {

    private AdminContextBuilder adminContextBuilder;

    /**
     * Spring 注入<b>具体类型</b>。按 {@code ContextBuilder} 接口注入会因两个实现并存而抛
     * {@code NoUniqueBeanDefinitionException}（Task 1 的 Ruling A 附加条款）。
     */
    @Autowired
    public void setAdminContextBuilder(AdminContextBuilder adminContextBuilder) {
        this.adminContextBuilder = adminContextBuilder;
    }

    @Override
    protected String sessionKey() {
        return SESSION_KEY_ADMIN;
    }

    @Override
    protected String historyKey() {
        return HISTORY_KEY_ADMIN;
    }

    @Override
    protected String referencesKey() {
        return REFERENCES_KEY_ADMIN;
    }

    @Override
    protected ContextBuilder contextBuilder() {
        return adminContextBuilder;
    }

    @Override
    protected String sideName() {
        return "管理端";
    }

    @Override
    protected String wrongSideMessage() {
        return MSG_NEED_ADMIN;
    }

    /** 提问。校验是第一句，被拒绝时不会触发任何检索或生成。 */
    @Override
    @RequestMapping(value = "/ask", method = RequestMethod.POST)
    public @ResponseBody Map<String, Object> ask(HttpServletRequest request) {
        return doAsk(request.getSession(false), request.getParameter("question"));
    }

    /** 最近一次问答的引用。从未提问过时是空数组。 */
    @Override
    @RequestMapping(value = "/references", method = RequestMethod.GET)
    public @ResponseBody Map<String, Object> references(HttpServletRequest request) {
        return doReferences(request.getSession(false));
    }

    /** 知识库状态。 */
    @Override
    @RequestMapping(value = "/status", method = RequestMethod.GET)
    public @ResponseBody Map<String, Object> status(HttpServletRequest request) {
        return doStatus(request.getSession(false));
    }

    /**
     * 重建知识库。<b>只有管理端映射这个路径</b> —— 读者端请求 {@code /api/rag/reader/rebuild}
     * 会 404。这条约束是结构性的：映射写在具体类里，读者端不可能继承过去。
     *
     * <p>权限校验依旧是第一句，因此读者打进来时 {@code IndexService} 一次都不会被碰到。
     * 三种结果的处置见 {@link AbstractRagController#doRebuild(javax.servlet.http.HttpSession)}。
     */
    @RequestMapping(value = "/rebuild", method = RequestMethod.POST)
    public @ResponseBody Map<String, Object> rebuild(HttpServletRequest request) {
        return doRebuild(request.getSession(false));
    }
}
