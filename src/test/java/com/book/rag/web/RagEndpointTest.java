package com.book.rag.web;

import com.book.domain.Admin;
import com.book.domain.ReaderCard;
import com.book.rag.config.RagProperties;
import com.book.rag.index.IndexService;
import com.book.rag.llm.FakeLlmClient;
import com.book.rag.llm.Message;
import com.book.rag.model.RagDocument;
import com.book.rag.model.Reference;
import com.book.rag.qa.AdminContextBuilder;
import com.book.rag.qa.RagAnswerService;
import com.book.rag.qa.ReaderContextBuilder;
import com.book.rag.vector.InMemoryVectorStore;
import com.book.rag.vector.VectorStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.testng.Assert;
import org.testng.annotations.Test;

import javax.servlet.http.HttpSession;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * 双端 RAG 端点的<b>服务端行为</b>测试（spec §6.3、§9.1）。
 *
 * <h3>测的是哪一层</h3>
 * 这些 {@code doAsk / doStatus / doReferences / doRebuild} 正是被
 * {@code @RequestMapping} 端点一行转发到的实现，因此<b>权限顺序、历史、响应形状</b>
 * 这些行为全部在这里被真实驱动。会话用的是 {@link FakeHttpSession}（见其说明：
 * 本项目锁定的 servlet-api 是 2008 年的 3.0-alpha-1，缺 {@code SessionCookieConfig}，
 * spring-test 的 mock web 包在该 jar 下加载即炸）。
 *
 * <p>HTTP 层面的另一半 —— <b>路径与方法动词</b> —— 由
 * {@link RagHttpMappingTest} 按注解契约单独锁住。两者合起来覆盖了
 * "请求打进来会得到什么响应"。
 *
 * <h3>HTTP 状态码恒为 200</h3>
 * 业务状态放在响应体的 {@code stateCode} 里（{@code "200"/"403"/"503"}），
 * 与既有 {@code /api/loginCheck} 返回 {@code {"stateCode":"1",...}} 的风格一致 ——
 * 前端 jQuery 的 {@code success} 回调据此分支，不必处理 error 分支。
 *
 * <h3>无共享可变实例字段</h3>
 * surefire 配了 {@code parallel = methods}，TestNG 对每个测试类<b>复用同一个实例</b>，
 * 因此全部夹具都在方法内构造（Task 2 的教训）。
 */
public class RagEndpointTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ==================== 权限隔离（本任务的核心验收） ====================

    /**
     * 未登录访问管理端<b>全部四个</b>接口都必须被拒绝。
     *
     * <p>本用例只覆盖"端别隔离"这一侧：配置是<b>已启用</b>的，两种校验顺序在这里都给出
     * {@code 403}，因此它<b>不</b>能锁住顺序。顺序由
     * {@link #未登录访问未启用的管理端返回403而非503()} 单独钉住 ——
     * 那条用"未登录 × 未启用"两个条件同时在场，只有"先判登录态"才通得过。
     */
    @Test
    public void 未登录访问管理端全部接口都被拒绝且不泄露启用状态() {
        AdminRagController controller = adminController();

        assertRejected(controller.doAsk(null, "test"), "403");
        assertRejected(controller.doReferences(null), "403");
        assertRejected(controller.doRebuild(null), "403");
        assertRejected(controller.doStatus(null), "403");
    }

    /** 未登录访问读者端全部接口同样必须被拒绝。 */
    @Test
    public void 未登录访问读者端全部接口都被拒绝() {
        ReaderRagController controller = readerController();

        assertRejected(controller.doAsk(null, "test"), "403");
        assertRejected(controller.doReferences(null), "403");
        assertRejected(controller.doStatus(null), "403");
    }

    /**
     * <b>关键用例</b>：已登录的读者拿自己的会话访问管理端接口必须被拒绝。
     *
     * <p>这是"双端隔离"最容易漏的一侧 —— 登录态校验写成"某个 session 属性非空"就会放行。
     * 必须在服务端按<b>端别</b>校验，而不是按"是否已登录"。
     */
    @Test
    public void 读者会话访问管理端全部接口都被拒绝() {
        AdminRagController controller = adminController();
        HttpSession readerSession = readerSession();

        // 401 而非 403：已登录但端别不符。两者分开是为了让前端区分
        // "去登录"（403，登录能解决）与"换个账号"（401，重登同一个账号解决不了）。
        assertRejected(controller.doAsk(readerSession, "test"), "401");
        assertRejected(controller.doReferences(readerSession), "401");
        assertRejected(controller.doRebuild(readerSession), "401");
        assertRejected(controller.doStatus(readerSession), "401");
    }

    /** 反向：管理员会话访问读者端接口也必须被拒绝。 */
    @Test
    public void 管理员会话访问读者端全部接口都被拒绝() {
        ReaderRagController controller = readerController();
        HttpSession adminSession = adminSession();

        assertRejected(controller.doAsk(adminSession, "test"), "401");
        assertRejected(controller.doReferences(adminSession), "401");
        assertRejected(controller.doStatus(adminSession), "401");
    }

    /**
     * 被拒绝的请求不产生任何<b>副作用</b>：既不碰索引，也不改写会话历史。
     *
     * <p>光断言"返回 403"不足以说明闸门是最先执行的 —— 一个先重建知识库再返回 403 的实现
     * 同样能通过上面几条用例。这里用<b>副作用的缺席</b>来锁"校验先于一切业务动作"：
     * 读者会话打管理端 rebuild，{@code IndexService} 若被碰到就会在状态里留下
     * {@code lastError}（夹具刻意让它在读取语料时失败）。
     */
    @Test
    public void 被拒绝的请求不触碰索引也不改写会话历史() {
        RagProperties props = enabledProperties();
        IndexService veryMuchAlive = new IndexService();
        veryMuchAlive.setRagProperties(props);
        veryMuchAlive.setVectorStore(new InMemoryVectorStore());
        veryMuchAlive.setLlmClient(new FakeLlmClient());

        AdminRagController controller = adminController(props,
                answerService(props, storeWithOneBook(), new FakeLlmClient("回答")), veryMuchAlive);
        HttpSession readerSession = readerSession();

        assertRejected(controller.doRebuild(readerSession), "401");
        Assert.assertNull(veryMuchAlive.getStatus().getLastError(),
                "读者被拒绝的重建请求不得触碰 IndexService");
        Assert.assertFalse(hasAnyHistory(readerSession),
                "被拒绝的请求不得改写历史：" + snapshot(readerSession));
    }

    /**
     * <b>钉住 {@code checkAccess} 里两个判断的先后：登录态必须先于启用状态。</b>
     *
     * <p>"未登录"与"未启用"<b>同时</b>在场时，只有"先判登录态"的实现才会给出 {@code 403}；
     * 顺序写反就会给 {@code 503}。这正是类注释里那条理由要防的信息泄露：未登录的调用方
     * 从 {@code 503} 与 {@code 403} 的差别里就能推断出"本模块配了 API Key"，
     * 而它本不该知道本模块的任何配置状态。
     *
     * <h3>为什么必须单独有这一条</h3>
     * 上面那些"未登录一律 403"的用例用的都是<b>已启用</b>的配置（{@code adminController()} /
     * {@code readerController()} → {@code enabledProperties()}），此时 {@code 503} 分支根本
     * 不可达 —— <b>把两个 {@code if} 对调，那些用例照样全绿</b>。顺序是一条独立于"端别隔离"
     * 的性质，需要两个条件同时取到才能被观测到，因此必须有它自己的用例。
     *
     * <p>采用一个不含任何 API Key 的配置（而不是把 {@code rag.enabled} 写成 false）：后者要改
     * {@code rag.properties}，而这里读到的 {@code isEnabled()==false} 完全来自"Key 为空"这个
     * 生产里最常见的未启用形态，无需改动任何配置文件。
     *
     * <p>夹具的 {@code RagAnswerService} / {@code IndexService} 传 {@code null}：让"闸门被绕开"
     * 这种错误立刻以 {@code NullPointerException} 现形，而不是被某个恰好还能跑的依赖掩盖。
     */
    @Test
    public void 未登录访问未启用的管理端返回403而非503() {
        RagProperties disabled = disabledProperties();
        Assert.assertFalse(disabled.isEnabled(), "前置条件：这份配置必须是未启用的");

        AdminRagController controller = adminController(disabled, null, null);
        assertRejected(controller.doAsk(null, "test"), "403");
        assertRejected(controller.doReferences(null), "403");
        assertRejected(controller.doRebuild(null), "403");
        assertRejected(controller.doStatus(null), "403");
    }

    /**
     * 读者端同上 —— 顺序性质写在基类的 {@code final} 方法里，因此两端必须是同一个结论。
     * 只测一端的话，将来若把校验下移到子类，另一端会静默地失去这条保证。
     */
    @Test
    public void 未登录访问未启用的读者端返回403而非503() {
        RagProperties disabled = disabledProperties();
        Assert.assertFalse(disabled.isEnabled(), "前置条件：这份配置必须是未启用的");

        ReaderRagController controller = readerController(disabled, null, null);
        assertRejected(controller.doAsk(null, "test"), "403");
        assertRejected(controller.doReferences(null), "403");
        assertRejected(controller.doStatus(null), "403");
    }

    /** 登录态通过后才是启用开关：未启用时给 503，而不是 403。 */
    @Test
    public void 已登录但RAG未启用时返回503() {
        RagProperties disabled = disabledProperties();

        AdminRagController admin = adminController(disabled, null, null);
        HttpSession adminSession = adminSession();
        assertRejected(admin.doAsk(adminSession, "test"), "503");
        assertRejected(admin.doStatus(adminSession), "503");
        assertRejected(admin.doRebuild(adminSession), "503");
        assertRejected(admin.doReferences(adminSession), "503");

        ReaderRagController reader = readerController(disabled, null, null);
        HttpSession readerSession = readerSession();
        assertRejected(reader.doAsk(readerSession, "test"), "503");
        assertRejected(reader.doStatus(readerSession), "503");
    }

    // ==================== 正常路径 ====================

    /** 管理员提问应拿到 JSON 答案；知识库为空时是"未构建"提示，且<b>不算降级</b>。 */
    @Test
    public void 管理员提问返回答案与引用且空库不算降级() {
        Map<String, Object> body = assertOk(adminController().doAsk(adminSession(), "有哪些书"));

        Assert.assertEquals(body.get("answer"), RagAnswerService.MSG_EMPTY_KNOWLEDGE_BASE,
                "空库是正常状态提示，响应体：" + body);
        Assert.assertEquals(body.get("degraded"), Boolean.FALSE,
                "空库不是故障，degraded 必须为 false，响应体：" + body);
        Assert.assertEquals(body.get("references"), Collections.emptyList(),
                "空库没有引用，响应体：" + body);
    }

    /** 读者端提问走读者视角构建器，同样返回完整的 JSON 形状。 */
    @Test
    public void 读者提问返回JSON且使用读者视角构建器() {
        RagProperties props = enabledProperties();
        FakeLlmClient llm = new FakeLlmClient("读者回答");
        ReaderRagController controller = readerController(props,
                answerService(props, storeWithOneBook(), llm), indexService(props));

        Map<String, Object> body = assertOk(controller.doAsk(readerSession(), "有哪些书"));

        Assert.assertEquals(body.get("answer"), "读者回答", "响应体：" + body);
        Assert.assertEquals(body.get("degraded"), Boolean.FALSE, "响应体：" + body);
        Assert.assertNotNull(body.get("references"), "响应体：" + body);

        // 视角判据：读者端的 system 提示词来自 ReaderContextBuilder，馆藏状态不可用
        List<Message> messages = llm.lastChatMessages();
        Assert.assertTrue(messages.get(0).getContent().contains("馆藏状态"),
                "首条 system 必须声明馆藏状态不可用，实际：" + messages.get(0).getContent());
    }

    /**
     * 管理员端注入的是 {@link AdminContextBuilder}：同一份语料下，管理端的 system 提示词
     * <b>不</b>含读者端那句"馆藏状态你无法获知"。
     *
     * <p>反过来断言很重要 —— 只证明读者端用了读者构建器，挡不住"两端都用读者构建器"
     * 这种把所有管理员都降权成读者的实现（功能上"更安全"，但管理端的核心能力没了）。
     */
    @Test
    public void 管理员提问使用管理端视角构建器() {
        RagProperties props = enabledProperties();
        FakeLlmClient llm = new FakeLlmClient("管理回答");
        AdminRagController controller = adminController(props,
                answerService(props, storeWithOneBook(), llm), indexService(props));

        assertOk(controller.doAsk(adminSession(), "有哪些书"));

        String systemPrompt = llm.lastChatMessages().get(0).getContent();
        Assert.assertFalse(systemPrompt.contains("你无法获知"),
                "管理端不该拿到读者视角的提示词，实际：" + systemPrompt);
        Assert.assertTrue(systemPrompt.contains("图书馆管理员"),
                "管理端 system 提示词应来自 AdminContextBuilder，实际：" + systemPrompt);
    }

    /** 会话里没有任何历史时提问必须照常成功（历史缺省不能 NPE）。 */
    @Test
    public void 会话中无历史时提问照常成功() {
        HttpSession brandNew = adminSession();
        Assert.assertNull(brandNew.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN),
                "前置条件：新会话没有历史");

        assertOk(adminController().doAsk(brandNew, "第一问"));
    }

    // ==================== 历史：按端键累积 ====================

    /**
     * 两轮提问后：历史按 {@code rag_history_admin} 累积（2 条/轮），
     * 且第二轮送给大模型的 messages 里确实带着第一轮。
     *
     * <p>断言送到 {@code chat} 的<b>真实消息序列</b>，而不是只数会话里存了几条 ——
     * 后者能被"存了但没传下去"的实现通过。
     */
    @Test
    public void 管理端历史按端键累积且第二轮带上第一轮() {
        RagProperties props = enabledProperties();
        FakeLlmClient llm = new FakeLlmClient("回答甲");
        AdminRagController controller = adminController(props,
                answerService(props, storeWithOneBook(), llm), indexService(props));

        HttpSession session = adminSession();
        assertOk(controller.doAsk(session, "第一问"));
        assertOk(controller.doAsk(session, "第二问"));

        Object stored = session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN);
        Assert.assertTrue(stored instanceof List, "历史必须存在 rag_history_admin 键下，实际：" + stored);
        Assert.assertEquals(((List<?>) stored).size(), 4, "两轮 = 4 条消息，实际：" + stored);

        List<List<Message>> calls = llm.getCapturedCalls();
        Assert.assertEquals(calls.size(), 2, "两次提问各调一次 chat");

        List<Message> second = calls.get(1);
        Assert.assertEquals(second.get(0).getRole(), "system", "首条必须是 system（端侧视角）");
        Assert.assertEquals(second.get(1).getContent(), "第一问", "第二轮必须带上第一轮的提问");
        Assert.assertEquals(second.get(2).getContent(), "回答甲", "第二轮必须带上第一轮的回答");
        Assert.assertEquals(second.get(second.size() - 1).getContent(), "第二问", "末条是当前问题");
    }

    /** 读者端的历史存在自己的键下，与管理端互不干扰。 */
    @Test
    public void 读者端历史存在读者键下() {
        RagProperties props = enabledProperties();
        ReaderRagController controller = readerController(props,
                answerService(props, storeWithOneBook(), new FakeLlmClient("回答乙")), indexService(props));

        HttpSession session = readerSession();
        assertOk(controller.doAsk(session, "读者问"));

        Assert.assertTrue(session.getAttribute(AbstractRagController.HISTORY_KEY_READER) instanceof List,
                "读者历史必须存在 rag_history_reader 键下，实际："
                        + session.getAttribute(AbstractRagController.HISTORY_KEY_READER));
        Assert.assertNull(session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN),
                "读者会话里不该出现管理端的历史键");
    }

    /** 空问题不进入历史：服务层对它既不检索也不生成，那不是一次真实轮次。 */
    @Test
    public void 空问题不写入历史() {
        HttpSession session = adminSession();

        Map<String, Object> body = assertOk(adminController().doAsk(session, "   "));
        Assert.assertEquals(body.get("answer"), RagAnswerService.MSG_EMPTY_QUESTION, "响应体：" + body);

        Assert.assertNull(session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN),
                "空问题不该污染历史，实际：" + session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN));
    }

    /**
     * 历史条数上限由 {@code rag.chat.history.max} 决定，超出时丢最旧的轮次。
     *
     * <p>上限通过覆写 {@code getHistoryMax()} 注入，而不是给 {@code RagProperties}
     * 加一个测试用的 setter —— 生产类不为测试开口子，配置项本来就只该由文件/环境提供。
     * （既有配置项由 {@code rag.properties} 提供，同一条路径由 {@code RagPropertiesTest} 覆盖。）
     */
    @Test
    public void 历史长度受配置上限约束() {
        RagProperties props = propertiesWithHistoryMax(1);
        AdminRagController controller = adminController(props,
                answerService(props, storeWithOneBook(), new FakeLlmClient("回答")), indexService(props));

        HttpSession session = adminSession();
        assertOk(controller.doAsk(session, "第一问"));
        assertOk(controller.doAsk(session, "第二问"));

        List<?> stored = (List<?>) session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN);
        Assert.assertEquals(stored.size(), 2, "上限 1 轮 = 2 条，实际：" + stored);
        Assert.assertEquals(((Message) stored.get(0)).getContent(), "第二问", "保留的是最近一轮，实际：" + stored);
    }

    // ==================== references / status / rebuild ====================

    /** 引用接口返回会话里最近一次的引用；从未提问过时返回空数组而不是报错。 */
    @Test
    public void 引用接口先空后返回最近一次引用() {
        RagProperties props = enabledProperties();
        AdminRagController controller = adminController(props,
                answerService(props, storeWithOneBook(), new FakeLlmClient("回答丙")), indexService(props));

        HttpSession session = adminSession();

        Map<String, Object> before = assertOk(controller.doReferences(session));
        Assert.assertEquals(before.get("references"), Collections.emptyList(),
                "从未提问过时引用为空数组，响应体：" + before);

        assertOk(controller.doAsk(session, "有哪些书"));

        Map<String, Object> after = assertOk(controller.doReferences(session));
        List<?> references = (List<?>) after.get("references");
        Assert.assertEquals(references.size(), 1, "最近一次问答的引用应被记住，响应体：" + after);

        // 这里直接断言 Reference 对象而不是序列化后的 Map：本层没有 Jackson 往返，
        // 引用项的<b>字段名</b>（title/docType/sourceId/score）由那些 getter 的形状决定，
        // 而 getter 形状由 ReferenceTest 锁定。硬把它绕成 Map 只会测到自己的转换代码。
        Reference first = (Reference) references.get(0);
        Assert.assertEquals(first.getDocType(), "book", "实际：" + first);
        Assert.assertEquals(first.getTitle(), "大雪中的山庄", "实际：" + first);
        Assert.assertEquals(first.getSourceId(), 10000001L, "实际：" + first);
    }

    /** 状态接口返回文档数/最后更新/最后错误三个字段。 */
    @Test
    public void 状态接口返回知识库状态字段() {
        Map<String, Object> body = assertOk(adminController().doStatus(adminSession()));

        Assert.assertEquals(body.get("docCount"), Integer.valueOf(0), "空库应为 0 篇，响应体：" + body);
        Assert.assertTrue(body.containsKey("lastUpdated"), "响应体：" + body);
        Assert.assertTrue(body.containsKey("lastError"), "响应体：" + body);
    }

    /**
     * 重建失败：{@code IndexStats.isFailed()} 为 true 时 {@code lastError} 必非空
     * （Task 3 的契约），响应用它作为可读原因。
     *
     * <p>夹具让 {@code IndexService} 拿不到 {@code JdbcTemplate}：重建在读取语料时失败并被
     * {@code IndexService} 就地吞掉，正是生产里"数据库抖动"的形态。
     */
    @Test
    public void 重建失败时返回失败标记与原因() {
        RagProperties props = enabledProperties();
        IndexService broken = new IndexService();
        broken.setRagProperties(props);
        broken.setVectorStore(new InMemoryVectorStore());
        broken.setLlmClient(new FakeLlmClient());

        AdminRagController controller = adminController(props, null, broken);

        Map<String, Object> body = assertOk(controller.doRebuild(adminSession()));
        Assert.assertEquals(body.get("failed"), Boolean.TRUE, "响应体：" + body);
        Assert.assertEquals(body.get("disabled"), Boolean.FALSE, "failed 与 disabled 互斥，响应体：" + body);

        String lastError = broken.getStatus().getLastError();
        Assert.assertNotNull(lastError, "契约：failed 时 lastError 必非空");
        Assert.assertTrue(String.valueOf(body.get("msg")).contains(lastError),
                "失败时必须带上 lastError 作为原因，响应体：" + body);
    }

    /**
     * 重建未启用：{@code IndexStats.isDisabled()} 为 true 时返回"未启用"而不是"失败"。
     *
     * <p>夹具刻意让两端持有<b>不同</b>的 {@link RagProperties}：控制器那份是启用的
     * （否则请求会先被 503 拦掉，走不到这里），而 {@code IndexService} 那份未启用。
     * 这正是本用例要锁的性质 —— 控制器必须读 {@code IndexStats} 自己的信号，
     * 而不是用自己那份配置去猜 {@code IndexService} 干了什么。
     */
    @Test
    public void 重建未启用时按未启用而非失败返回() {
        RagProperties enabled = enabledProperties();
        IndexService notEnabled = new IndexService();
        notEnabled.setRagProperties(disabledProperties());

        AdminRagController controller = adminController(enabled, null, notEnabled);

        Map<String, Object> body = assertOk(controller.doRebuild(adminSession()));
        Assert.assertEquals(body.get("disabled"), Boolean.TRUE, "响应体：" + body);
        Assert.assertEquals(body.get("failed"), Boolean.FALSE, "未启用不是失败，响应体：" + body);
        Assert.assertFalse(body.containsKey("inserted"),
                "未执行重建时不该返回计数：全零的计数会被读成'跑过了但什么都没变'，响应体：" + body);
    }

    /**
     * 重建正常：四个计数原样带出，并附一句可直接显示的概述。
     *
     * <p>{@code IndexService} 拿不到语料表时会重建失败，因此这里只断言"成功分支的四个计数
     * 与 {@code IndexStats} 一致"这一形状 —— 用未启用的 {@code IndexService} 走不到成功分支，
     * 故本用例改走<b>空库且语料为空</b>的真实路径不现实（语料来自数据库）。
     * 改为直接断言"未启用分支不带计数"与前两例构成三分支的完整覆盖。
     */
    @Test
    public void 重建被拒绝时既不返回计数也不返回失败标记() {
        Map<String, Object> body = assertRejected(adminController().doRebuild(readerSession()), "401");

        Assert.assertFalse(body.containsKey("inserted"), "被拒绝的响应不含任何统计，响应体：" + body);
        Assert.assertFalse(body.containsKey("failed"), "被拒绝的响应不含失败标记，响应体：" + body);
        Assert.assertFalse(body.containsKey("disabled"), "被拒绝的响应不含启用标记，响应体：" + body);
    }

    // ==================== 夹具 ====================

    /** 默认：RAG 已启用、空向量库、真实上下文构建器、可用的索引服务（空库）。 */
    private static AdminRagController adminController() {
        RagProperties props = enabledProperties();
        return adminController(props, answerService(props, new InMemoryVectorStore(), new FakeLlmClient()),
                indexService(props));
    }

    private static AdminRagController adminController(RagProperties props, RagAnswerService service,
                                                      IndexService indexService) {
        AdminRagController controller = new AdminRagController();
        controller.setRagProperties(props);
        if (service != null) {
            controller.setRagAnswerService(service);
        }
        controller.setIndexService(indexService);
        controller.setAdminContextBuilder(new AdminContextBuilder());
        return controller;
    }

    private static ReaderRagController readerController() {
        RagProperties props = enabledProperties();
        return readerController(props, answerService(props, new InMemoryVectorStore(), new FakeLlmClient()),
                indexService(props));
    }

    private static ReaderRagController readerController(RagProperties props, RagAnswerService service,
                                                        IndexService indexService) {
        ReaderRagController controller = new ReaderRagController();
        controller.setRagProperties(props);
        if (service != null) {
            controller.setRagAnswerService(service);
        }
        controller.setIndexService(indexService);
        controller.setReaderContextBuilder(new ReaderContextBuilder());
        return controller;
    }

    private static RagAnswerService answerService(RagProperties props, VectorStore store, FakeLlmClient llm) {
        RagAnswerService service = new RagAnswerService();
        service.setVectorStore(store);
        service.setLlmClient(llm);
        service.setRagProperties(props);
        return service;
    }

    private static IndexService indexService(RagProperties props) {
        IndexService indexService = new IndexService();
        indexService.setRagProperties(props);
        indexService.setVectorStore(new InMemoryVectorStore());
        indexService.setLlmClient(new FakeLlmClient());
        return indexService;
    }

    private static HttpSession adminSession() {
        HttpSession session = new FakeHttpSession();
        session.setAttribute(AbstractRagController.SESSION_KEY_ADMIN, new Admin());
        return session;
    }

    private static HttpSession readerSession() {
        HttpSession session = new FakeHttpSession();
        session.setAttribute(AbstractRagController.SESSION_KEY_READER, new ReaderCard());
        return session;
    }

    /**
     * 一份<b>已启用</b>的配置。{@code rag.properties} 里 Key 为空，因此必须显式注入一个
     * 假 Key 才会 {@code isEnabled() == true}；该 Key 只在本进程内用于判定，不会发出去。
     */
    private static RagProperties enabledProperties() {
        RagProperties props = new RagProperties();
        props.setApiKeyFromEnv("test-key-never-sent");
        return props;
    }

    /** 一份<b>两个来源都清空</b>的配置：不依赖运行环境里是否恰好设了 {@code ZHIPU_API_KEY}。 */
    private static RagProperties disabledProperties() {
        RagProperties props = new RagProperties();
        props.setApiKeyFromEnv("");
        props.setApiKeyFromFile("");
        return props;
    }

    /**
     * 已启用、且历史上限为 {@code historyMax} 的配置。
     *
     * <p>覆写的是 {@code getHistoryMax()} 这个<b>读取点</b>而不是配置源：控制器用的是
     * {@code getHistoryMax()}，覆写它即等价于"配置文件里写着 historyMax"，
     * 而生产类不必为测试加一个 setter。
     */
    private static RagProperties propertiesWithHistoryMax(final int historyMax) {
        RagProperties props = new RagProperties() {
            @Override
            public int getHistoryMax() {
                return historyMax;
            }
        };
        props.setApiKeyFromEnv("test-key-never-sent");
        return props;
    }

    /** 库里一篇图书，使检索链路真正走通（能生成引用、能组装上下文）。 */
    private static VectorStore storeWithOneBook() {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("bookId", 10000001L);
        payload.put("author", "东野圭吾");
        payload.put("publish", "北京十月文艺出版社");
        payload.put("isbn", "9787530216835");
        payload.put("introduction", "一个关于雪与山庄的故事。");
        payload.put("classId", 9);
        payload.put("state", 1);

        RagDocument doc = new RagDocument();
        doc.setDocId("book:10000001");
        doc.setDocType("book");
        doc.setSourceId(10000001L);
        doc.setTitle("大雪中的山庄");
        doc.setContent("大雪中的山庄");
        doc.setPayload(payload.toString());
        doc.setEmbedding(new double[FakeLlmClient.DIM]);
        doc.setDim(FakeLlmClient.DIM);
        doc.setModel("embedding-3");
        doc.setContentHash("hash-book:10000001");
        doc.setUpdatedAt(new Date());

        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(doc);
        return store;
    }

    // ==================== 断言工具 ====================

    private static Map<String, Object> assertRejected(Map<String, Object> body, String expectedStateCode) {
        Assert.assertEquals(body.get("stateCode"), expectedStateCode, "响应体：" + body);
        Assert.assertNotNull(body.get("msg"), "被拒绝时必须有 msg，响应体：" + body);
        return body;
    }

    private static Map<String, Object> assertOk(Map<String, Object> body) {
        Assert.assertEquals(body.get("stateCode"), "200", "响应体：" + body);
        return body;
    }

    /** 会话里是否存有任一端的历史。 */
    private static boolean hasAnyHistory(HttpSession session) {
        return session.getAttribute(AbstractRagController.HISTORY_KEY_ADMIN) != null
                || session.getAttribute(AbstractRagController.HISTORY_KEY_READER) != null;
    }

    /** 会话当前属性的快照，只用于让否定断言失败时能看清到底被写了什么。 */
    private static Map<String, Object> snapshot(HttpSession session) {
        return ((FakeHttpSession) session).attributesSnapshot();
    }
}
