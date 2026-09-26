package com.book.rag.web;

import com.book.rag.qa.ContextBuilder;
import com.book.rag.qa.ReaderContextBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * 读者端 RAG 接口：前缀 {@code /api/rag/reader}。
 *
 * <table>
 *   <tr><th>方法</th><th>路径</th><th>实现</th></tr>
 *   <tr><td>POST</td><td>{@code /ask}</td><td>{@link #ask} —— 参数 {@code question}</td></tr>
 *   <tr><td>GET</td><td>{@code /references}</td><td>{@link #references}</td></tr>
 *   <tr><td>GET</td><td>{@code /status}</td><td>{@link #status}</td></tr>
 * </table>
 *
 * <h3>没有 {@code /rebuild}（说明为什么，而不只是"没写"）</h3>
 * 重建知识库是全馆的写操作，属于管理能力。本类<b>不映射</b>该路径，因此
 * {@code POST /api/rag/reader/rebuild} 是 404，而不是"映射到了但被 403 拦住"。
 * 这层差别是有意的：一条管理能力不该因为"读者端忘了写校验"而变得可达，
 * 最稳的形态是它根本不存在于读者端的处理器映射里。实现上也做了保证 ——
 * {@link AbstractRagController#doRebuild(HttpServletRequest)} 只有实现、没有映射，
 * 映射留在 {@link AdminRagController}，本类继承不到。
 *
 * <h3>权限</h3>
 * 每个方法的第一句都是 {@link #checkAccess(HttpServletRequest)}（{@code final} 不可覆写）：
 * 会话里没有 {@code readercard} 一律 {@code 403} —— 管理员会话打进来同样被拒。
 *
 * <h3>视角</h3>
 * 注入的是 {@link ReaderContextBuilder} 的<b>具体类型</b>（按 {@code ContextBuilder} 接口注入
 * 会因两个实现并存而歧义）。该构建器在送 LLM 之前就把 {@code state} 从 payload 里剔除了，
 * 因此读者端的答案里不会出现馆藏状态 —— 过滤发生在构造阶段，不是事后抹掉。
 *
 * <p>所有方法均为 {@code @ResponseBody} 返回 JSON。本类由 {@code book-servlet.xml} 扫描，
 * 那个 servlet <b>有</b>视图解析器，因此漏写 {@code @ResponseBody} 不会是 500，
 * 而会静默渲染一个 200 的 JSP —— 必须显式声明返回 JSON。
 */
@Controller
@RequestMapping("/api/rag/reader")
public class ReaderRagController extends AbstractRagController {

    private ReaderContextBuilder readerContextBuilder;

    /** Spring 注入<b>具体类型</b>，理由同 {@code AdminRagController}。 */
    @Autowired
    public void setReaderContextBuilder(ReaderContextBuilder readerContextBuilder) {
        this.readerContextBuilder = readerContextBuilder;
    }

    @Override
    protected String sessionKey() {
        return SESSION_KEY_READER;
    }

    @Override
    protected String historyKey() {
        return HISTORY_KEY_READER;
    }

    @Override
    protected String referencesKey() {
        return REFERENCES_KEY_READER;
    }

    @Override
    protected ContextBuilder contextBuilder() {
        return readerContextBuilder;
    }

    @Override
    protected String sideName() {
        return "读者端";
    }

    @Override
    protected String wrongSideMessage() {
        return MSG_NEED_READER;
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

    /**
     * 知识库状态。读者端同样提供 —— 否则知识库为空时，读者只会看到一句无从判断的提示。
     * 只暴露篇数与最后更新时间/错误，不含任何馆藏或读者数据。
     */
    @Override
    @RequestMapping(value = "/status", method = RequestMethod.GET)
    public @ResponseBody Map<String, Object> status(HttpServletRequest request) {
        return doStatus(request.getSession(false));
    }
}
