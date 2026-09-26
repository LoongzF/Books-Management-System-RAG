package com.book.rag.web;

import com.book.rag.config.RagProperties;
import com.book.rag.index.IndexService;
import com.book.rag.index.IndexStats;
import com.book.rag.index.IndexStatus;
import com.book.rag.llm.Message;
import com.book.rag.model.RagAnswer;
import com.book.rag.model.Reference;
import com.book.rag.qa.ContextBuilder;
import com.book.rag.qa.RagAnswerService;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 双端 RAG 接口的共用骨架：权限闸门、历史累积、JSON 响应形状只写一份。
 *
 * <h3>为什么权限闸门在基类且是 {@code final}</h3>
 * "双端隔离在服务端强制"（spec §6.3）是一条安全性质，不是两个实现各自的约定。
 * 若两端各写一遍校验，一端改松、另一端没跟上，从 diff 里很难看出来 —— 这类"两侧实现分歧
 * 冒充隔离"的问题恰恰是最难评审的一种。因此：
 * <ul>
 *   <li>{@link #checkAccess(HttpServletRequest)} 是 {@code final} 的，子类<b>无法</b>放宽它，
 *       只能通过 {@link #sessionKey()} 声明"我认哪张门票"；</li>
 *   <li>子类只声明视角（{@link #contextBuilder()}）与历史键（{@link #historyKey()}），
 *       这两个都是<b>取值</b>而非<b>流程</b>，漏改的后果是"看不到/看不到"而不是"越权"。</li>
 * </ul>
 *
 * <h3>权限校验的两个顺序要求（都是刻意的）</h3>
 * <ol>
 *   <li><b>登录态先于启用状态</b>：未登录的调用方不该从 {@code 503} 与 {@code 403} 的差别里
 *       推断出"本模块配了 API Key"。未登录一律 {@code 403}，信息量为零。</li>
 *   <li><b>校验先于一切业务动作</b>：闸门是每个处理方法的<b>第一条语句</b>，
 *       在取参数、读会话、碰索引之前就返回。因此被拒绝的请求不会触发任何检索、
 *       不会调用大模型、也不会改写会话状态。</li>
 * </ol>
 *
 * <h3>HTTP 状态码恒为 200</h3>
 * 业务状态放响应体的 {@code stateCode}（{@code "200" / "403" / "503"}），
 * 与既有 {@code /api/loginCheck} 的 {@code {"stateCode":"1",...}} 同一种风格：
 * 前端 jQuery 只需处理 {@code success} 回调，不必为每个接口再写一遍 error 分支。
 *
 * <h3>本类不属于组件扫描</h3>
 * 抽象类且无 {@code @Component}，因此 {@code book-servlet.xml} 对 {@code com.book.rag.web}
 * 的扫描只会注册两个具体控制器（它们各自带 {@code @Controller} + 类级 {@code @RequestMapping}）。
 *
 * <h3>异常一律就地消化（spec §9.1）</h3>
 * 控制器是 RAG 的边界：越界抛出的异常会变成 Tomcat 错误页，让一次 RAG 故障看起来像主系统崩溃。
 * 因此这里兜住一切，转成 {@code degraded=true} 的 JSON 答复 —— 与 {@code RagAnswerService}
 * 的降级语义一致，前端可用同一套渲染逻辑。
 */
public abstract class AbstractRagController {

    private static final Log log = LogFactory.getLog(AbstractRagController.class);

    /** 会话门票：管理员。与 {@code LoginController} 写入的键一致。 */
    public static final String SESSION_KEY_ADMIN = "admin";
    /** 会话门票：读者。与 {@code LoginController} 写入的键一致。 */
    public static final String SESSION_KEY_READER = "readercard";

    public static final String HISTORY_KEY_ADMIN = "rag_history_admin";
    public static final String HISTORY_KEY_READER = "rag_history_reader";
    public static final String REFERENCES_KEY_ADMIN = "rag_references_admin";
    public static final String REFERENCES_KEY_READER = "rag_references_reader";

    static final String CODE_OK = "200";
    /**
     * 未登录：**完全没有**登录凭据（会话里两张门票都没有）。
     * 前端据此跳登录页 —— 这一步是有意义的，因为去登录确实能解决问题。
     */
    static final String CODE_FORBIDDEN = "403";
    /**
     * 已登录，但登的是**另一端**。与 {@link #CODE_FORBIDDEN} 分开的理由是用户体验：
     * 两者此前共用 403 与同一句"请先登录"，前端一律跳登录页，
     * 结果是**已经登录的用户被踢回登录页，而重新登录同样的账号仍然被拒** ——
     * 一个走不出去的死循环（端别根本不符，重登一百次也没用）。
     * 因此这里单独给码，让前端显示"需要另一类账号"而不是跳转。
     */
    static final String CODE_WRONG_SIDE = "401";
    static final String CODE_DISABLED = "503";

    /** 完全无凭据。措辞不区分端别结构。 */
    static final String MSG_NOT_LOGGED_IN = "请先登录";
    /**
     * 已登录但端别不符。会明说"需要哪一类账号"，因为这不构成信息泄露：
     * 用户自己刚用那个账号登录过，本来就知道；
     * 而含糊其辞的代价是用户对着登录页反复重登却始终进不去。
     */
    static final String MSG_NEED_ADMIN = "当前登录的是读者账号，此功能仅管理员可用";
    static final String MSG_NEED_READER = "当前登录的是管理员账号，此功能仅读者可用";
    /** 未启用：{@code rag.enabled=false} 或未配置 API Key。 */
    static final String MSG_DISABLED = "智能问答未启用";
    /**
     * RAG 边界内的意外异常。措辞刻意不携带任何内部细节（类名、SQL、URL）——
     * 细节只进服务端日志，页面拿到的是可读提示而不是异常栈。
     */
    static final String MSG_UNEXPECTED_ERROR = "智能问答暂时不可用，请稍后重试";

    /** 重建成功时的概述；由服务端拼好，页面直接显示，避免前端再实现一遍计数文案。 */
    private static final String MSG_REBUILD_DONE = "重建完成：新增 %d / 更新 %d / 删除 %d / 未变 %d";
    private static final String MSG_REBUILD_FAILED = "重建失败：";
    private static final String MSG_REBUILD_DISABLED = "智能问答未启用，未执行重建";

    private static final String ROLE_USER = "user";
    private static final String ROLE_ASSISTANT = "assistant";

    /** 日志里原因摘要的长度上限（与 {@code IndexService.MAX_ERROR_LENGTH} 同一取值）。 */
    private static final int MAX_ERROR_LENGTH = 300;

    private RagProperties ragProperties;
    private RagAnswerService ragAnswerService;
    private IndexService indexService;

    /**
     * Spring 注入。三个都是<b>必需</b>依赖（与 {@code RagAnswerService} 同构）：
     * 装配缺失应当响亮失败，而不是静默降级 —— 后者会把"接口不可用"伪装成"功能正常"。
     */
    @Autowired
    public void setRagProperties(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    @Autowired
    public void setRagAnswerService(RagAnswerService ragAnswerService) {
        this.ragAnswerService = ragAnswerService;
    }

    @Autowired
    public void setIndexService(IndexService indexService) {
        this.indexService = indexService;
    }

    // ---------------- 端别声明（子类唯一的差异点） ----------------

    /** 本端认哪张会话门票：{@link #SESSION_KEY_ADMIN} 或 {@link #SESSION_KEY_READER}。 */
    protected abstract String sessionKey();

    /** 本端的历史键：{@link #HISTORY_KEY_ADMIN} 或 {@link #HISTORY_KEY_READER}。 */
    protected abstract String historyKey();

    /** 本端最近引用的键：{@link #REFERENCES_KEY_ADMIN} 或 {@link #REFERENCES_KEY_READER}。 */
    protected abstract String referencesKey();

    /**
     * 本端的上下文构建器。两端各注入<b>具体类型</b>（{@code AdminContextBuilder} /
     * {@code ReaderContextBuilder}）—— 按 {@code ContextBuilder} 接口注入会因两个实现并存而歧义。
     */
    protected abstract ContextBuilder contextBuilder();

    /** 端别名称，只用于日志。 */
    protected abstract String sideName();

    // ---------------- 权限闸门 ----------------

    /**
     * 端别权限闸门。返回 {@code null} 表示放行，否则返回应原样交付的拒绝响应体。
     *
     * <p><b>{@code final}：子类不得覆写。</b>这是本模块"双端隔离在服务端强制"的可证明性所在 ——
     * 差异只可能来自 {@link #sessionKey()} 这个返回值，不可能来自校验逻辑本身。
     *
     * <p>参数允许为 {@code null}（= 请求没带会话）：未登录的探测不该为它创建一个会话，
     * 因此端点传进来的是 {@code request.getSession(false)}。
     *
     * <p><b>三种拒绝要分清</b>（这是本方法唯一复杂的地方）：
     * <ol>
     *   <li>没有会话，或会话里本端与他端门票<b>都没有</b> → {@code 403}。
     *       真未登录，前端跳登录页是对的；</li>
     *   <li>会话里<b>有他端门票、没有本端门票</b> → {@code 401}。
     *       已登录但端别不符，前端**不跳转**，改为提示"当前是另一类账号"。
     *       早先这里与第 1 种共用 403，导致已登录用户被踢回登录页且重登无解；</li>
     *   <li>本端门票在场但模块未启用 → {@code 503}。</li>
     * </ol>
     *
     * <p>顺序：先门票、后启用开关。反过来会让未登录的调用方通过 {@code 503}/{@code 403}
     * 的差别推断出本模块的配置状态。附带的好处是即使装配出了岔子（{@code ragProperties}
     * 为 {@code null}），未登录的请求也在碰它之前就返回了 —— 闸门始终是"关"的方向。
     */
    protected final Map<String, Object> checkAccess(HttpSession session) {
        if (session == null || session.getAttribute(sessionKey()) == null) {
            // 本端门票不在。再看他端有没有：有 → 已登录但走错了端，给 401 而非 403。
            boolean otherSideLoggedIn = session != null
                    && session.getAttribute(otherSessionKey()) != null;
            if (otherSideLoggedIn) {
                return error(CODE_WRONG_SIDE, wrongSideMessage());
            }
            return error(CODE_FORBIDDEN, MSG_NOT_LOGGED_IN);
        }
        if (!ragProperties.isEnabled()) {
            return error(CODE_DISABLED, MSG_DISABLED);
        }
        return null;
    }

    /**
     * 另一端的会话门票键。用于区分"完全未登录"与"登录了另一端"。
     *
     * <p>实现放在本类而不是交给子类覆写：它可以从 {@link #sessionKey()} 直接推出，
     * 让子类多实现一个方法只会多一个写错的机会，而写错的后果是权限判定出错。
     */
    private String otherSessionKey() {
        return SESSION_KEY_ADMIN.equals(sessionKey()) ? SESSION_KEY_READER : SESSION_KEY_ADMIN;
    }

    /**
     * 登错端时的提示文案。**由子类声明**，而不是拿 {@link #sideName()} 去反推 ——
     * 后者是日志用的端别名，与面向用户的文案不是一回事，
     * 用它拼文案会在改日志措辞时悄悄改掉用户看到的提示。
     */
    protected abstract String wrongSideMessage();

    // ---------------- 处理方法的共用实现 ----------------
    //
    // 这些方法取 HttpSession 而不是 HttpServletRequest：会话是它们唯一需要的东西，
    // 把参数收窄到真正用到的那个，端点层负责 request → session 的一行翻译。
    // 好处不止是整洁 —— 测试可以只提供一个 HttpSession 替身就完整驱动这些方法，
    // 不必伪造整个 Servlet 请求（本项目锁定的 servlet-api 是 2008 年的 3.0-alpha-1，
    // 缺 SessionCookieConfig，spring-test 的 mock web 包在该 jar 下根本加载不了）。

    /**
     * 提问。
     *
     * <p>会话里没有历史时按<b>空历史</b>提问（不是报错、也不是跳过历史参数）：
     * 历史是增强，不是前提。
     *
     * <p>闸门是第一句：被拒绝时不会检索、不会调用大模型、也不会改写会话里的历史。
     */
    protected final Map<String, Object> doAsk(HttpSession session, String question) {
        Map<String, Object> denied = checkAccess(session);
        if (denied != null) {
            return denied;
        }

        RagAnswer answer;
        try {
            answer = ragAnswerService.answer(question, history(session), contextBuilder());
        } catch (Exception e) {
            // RagAnswerService 承诺不抛异常；真抛了也不能把栈泄给调用方，更不能影响主系统
            log.warn("[" + sideName() + "] 问答过程抛出未预期异常，按不可用降级：" + summary(e));
            return degradedAnswer();
        }

        remember(session, question, answer);

        Map<String, Object> body = ok();
        body.put("answer", answer.getAnswer());
        body.put("references", answer.getReferences());
        body.put("degraded", Boolean.valueOf(answer.isDegraded()));
        return body;
    }

    /**
     * 知识库状态。两端同构 —— 读者也知道"有没有内容可问"，
     * 否则知识库为空时读者只会看到一句无从判断的提示。
     */
    protected final Map<String, Object> doStatus(HttpSession session) {
        Map<String, Object> denied = checkAccess(session);
        if (denied != null) {
            return denied;
        }

        IndexStatus status = indexService.getStatus();
        Map<String, Object> body = ok();
        body.put("docCount", Integer.valueOf(status.getDocCount()));
        body.put("lastUpdated", status.getLastUpdated());
        body.put("lastError", status.getLastError());
        return body;
    }

    /**
     * 最近一次问答的引用。从未提问过时是空数组 —— 这是"还没问过"，
     * 不是错误，所以照常 200。
     */
    protected final Map<String, Object> doReferences(HttpSession session) {
        Map<String, Object> denied = checkAccess(session);
        if (denied != null) {
            return denied;
        }

        Map<String, Object> body = ok();
        body.put("references", recentReferences(session));
        return body;
    }

    /**
     * 重建知识库。
     *
     * <p><b>刻意只有实现、没有映射</b>：本方法不标 {@code @RequestMapping}，
     * 映射留在 {@code AdminRagController} 里。读者端因此<b>结构上</b>拿不到这个接口 ——
     * 它不会因为继承了共用骨架而顺带继承一条管理能力。
     *
     * <p>逐条对上 {@link IndexStats} 的三种互斥结果：
     * <ol>
     *   <li>{@link IndexStats#isDisabled()} —— 未启用，零计数，<b>不是失败</b>；
     *       "没启用"本来就没有原因可报，也不该去报一个；</li>
     *   <li>{@link IndexStats#isFailed()} —— 真异常，原因取 {@link IndexStatus#getLastError()}
     *       （Task 3 的契约保证此时非空，因此这里<b>没有</b>"失败但没原因"的兜底分支 ——
     *       那种状态已不可能出现，为它写分支只会让读者以为它可能存在）；</li>
     *   <li>其余 —— 正常完成，四个计数描述本次增量。</li>
     * </ol>
     *
     * <p>生产里第 1 条通常已被 {@link #checkAccess} 的 {@code 503} 先截住
     * （控制器与 {@code IndexService} 共用同一个 {@code RagProperties} bean）。仍然按它写，
     * 是因为"本次重建究竟干了什么"的权威信号是 {@link IndexStats} 自己，
     * 而不是调用方手里那份配置的副本。
     *
     * <p>三种结果都是 HTTP 200 + {@code stateCode:"200"}：它们都是<b>已成功交付</b>的业务结论，
     * 页面据 {@code disabled} / {@code failed} / 正常 三种分支显示即可。
     */
    protected final Map<String, Object> doRebuild(HttpSession session) {
        Map<String, Object> denied = checkAccess(session);
        if (denied != null) {
            return denied;
        }

        IndexStats stats = indexService.rebuildAll();

        Map<String, Object> body = ok();
        if (stats.isDisabled()) {
            body.put("disabled", Boolean.TRUE);
            body.put("failed", Boolean.FALSE);
            body.put("msg", MSG_REBUILD_DISABLED);
            return body;
        }
        if (stats.isFailed()) {
            body.put("failed", Boolean.TRUE);
            body.put("disabled", Boolean.FALSE);
            body.put("msg", MSG_REBUILD_FAILED + indexService.getStatus().getLastError());
            return body;
        }

        body.put("failed", Boolean.FALSE);
        body.put("disabled", Boolean.FALSE);
        body.put("inserted", Integer.valueOf(stats.getInserted()));
        body.put("updated", Integer.valueOf(stats.getUpdated()));
        body.put("deleted", Integer.valueOf(stats.getDeleted()));
        body.put("unchanged", Integer.valueOf(stats.getUnchanged()));
        // 固定 Locale.US：%d 在部分区域设置下会输出非 ASCII 数字（与 IndexService 的既有写法一致）
        body.put("msg", String.format(Locale.US, MSG_REBUILD_DONE,
                Integer.valueOf(stats.getInserted()), Integer.valueOf(stats.getUpdated()),
                Integer.valueOf(stats.getDeleted()), Integer.valueOf(stats.getUnchanged())));
        return body;
    }

    // ---------------- 会话状态 ----------------

    /** 会话里的历史消息；缺失、类型不符、混入异物一律按"能用的那部分"处理，绝不抛异常。 */
    private List<Message> history(HttpSession session) {
        List<Message> messages = new ArrayList<Message>();
        Object stored = session.getAttribute(historyKey());
        if (!(stored instanceof List)) {
            return messages;
        }
        for (Object item : (List<?>) stored) {
            if (item instanceof Message) {
                messages.add((Message) item);
            }
        }
        return messages;
    }

    /**
     * 把本轮问答追加进会话历史，并只保留最近 {@code rag.chat.history.max} 轮。
     *
     * <p>两处刻意跳过：
     * <ul>
     *   <li><b>空问题不记</b>：服务层对空问题直接返回"请输入要查询的问题"、既不检索也不生成，
     *       那不是一个真实轮次，记进去只会污染下一轮的上下文；</li>
     *   <li><b>{@code historyMax <= 0} 不记</b>：配置说了不保留历史，就不该在会话里悄悄攒着。</li>
     * </ul>
     *
     * <p>键都是<b>端别专属</b>的（{@code rag_history_admin} / {@code rag_history_reader}）：
     * 同一个浏览器同时登两端时，两份历史互不覆盖。会话里的消息是纯值对象（role + content），
     * 从不包含用户身份对象或 API Key。
     */
    private void remember(HttpSession session, String question, RagAnswer answer) {
        if (answer == null || isBlank(question)) {
            return;
        }
        int max = ragProperties.getHistoryMax();
        if (max <= 0) {
            return;
        }

        List<Message> messages = history(session);
        messages.add(new Message(ROLE_USER, question));
        messages.add(new Message(ROLE_ASSISTANT, answer.getAnswer()));

        int keep = max * 2;
        if (messages.size() > keep) {
            messages = new ArrayList<Message>(messages.subList(messages.size() - keep, messages.size()));
        }
        session.setAttribute(historyKey(), messages);

        // 引用单独存一份：references 接口要的是"最近一次"，它与历史一起滚动会改变语义
        session.setAttribute(referencesKey(), answer.getReferences());
    }

    /** 会话里最近一次的引用；缺失或类型不符时返回空列表。 */
    private List<Reference> recentReferences(HttpSession session) {
        Object stored = session.getAttribute(referencesKey());
        List<Reference> references = new ArrayList<Reference>();
        if (!(stored instanceof List)) {
            return references;
        }
        for (Object item : (List<?>) stored) {
            if (item instanceof Reference) {
                references.add((Reference) item);
            }
        }
        return references;
    }

    // ---------------- 响应体工具 ----------------

    /** 成功响应：先放 {@code stateCode}，调用方再补自己的字段。 */
    private static Map<String, Object> ok() {
        Map<String, Object> body = new HashMap<String, Object>();
        body.put("stateCode", CODE_OK);
        return body;
    }

    /** 拒绝/失败响应：{@code {stateCode, msg}}。 */
    private static Map<String, Object> error(String stateCode, String msg) {
        Map<String, Object> body = new HashMap<String, Object>();
        body.put("stateCode", stateCode);
        body.put("msg", msg);
        return body;
    }

    /** 意外异常时的兜底答复；形状与正常降级一致，前端不必特判。 */
    private static Map<String, Object> degradedAnswer() {
        Map<String, Object> body = ok();
        body.put("answer", MSG_UNEXPECTED_ERROR);
        body.put("references", new ArrayList<Reference>());
        body.put("degraded", Boolean.TRUE);
        return body;
    }

    /**
     * 单行、限长的原因摘要。日志只记摘要 —— <b>绝不记 API Key</b>。
     *
     * <p>折叠空白之外还必须<b>截断</b>：一条 SQL 异常会把整条多行语句与驱动前言带进 message，
     * 只折叠空白照样能刷掉整屏日志。上限与 {@code IndexService} 取同一个值 ——
     * 那里的注释已经写明这是"文本会进日志/进 JSON 响应"的通用防线。
     */
    private static String summary(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        String text = message.replaceAll("\\s+", " ").trim();
        if (text.length() > MAX_ERROR_LENGTH) {
            return text.substring(0, MAX_ERROR_LENGTH) + "...";
        }
        return text;
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    // ---------------- 端点映射 ----------------
    //
    // 两端<b>共有</b>的三个动词（ask / status / references）的映射写在基类，子类继承即可。
    // 两个具体类各自带 @Controller + 类级 @RequestMapping，路径前缀由各自声明，
    // 因此基类这里的路径都是相对的（"/ask" 而不是 "/api/rag/admin/ask"）。
    //
    // 管理端独有的 rebuild 刻意<b>不放</b>在这里：它的映射写在 AdminRagController 内。
    // 若把它也搬上来，读者端会连同映射一起继承过去，"读者不能重建知识库"这条约束
    // 就从结构保证退化成一句注释。

    // 端点这一层只做 request → session/参数 的翻译，一行转发到底下的 doXxx；
    // 因此"校验是第一句"这条性质对每个动词都只有一份实现，子类的覆写是纯声明。

    @RequestMapping(value = "/ask", method = RequestMethod.POST)
    public @ResponseBody Map<String, Object> ask(HttpServletRequest request) {
        // getSession(false)：一个没带会话的提问不该凭空被建出一个会话
        return doAsk(request.getSession(false), request.getParameter("question"));
    }

    @RequestMapping(value = "/status", method = RequestMethod.GET)
    public @ResponseBody Map<String, Object> status(HttpServletRequest request) {
        return doStatus(request.getSession(false));
    }

    @RequestMapping(value = "/references", method = RequestMethod.GET)
    public @ResponseBody Map<String, Object> references(HttpServletRequest request) {
        return doReferences(request.getSession(false));
    }
}
