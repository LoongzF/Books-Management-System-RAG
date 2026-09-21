package com.book.rag.qa;

import com.book.domain.Book;
import com.book.rag.index.DocumentBuilder;
import com.book.rag.model.RagDocument;
import com.book.rag.model.Reference;
import com.book.rag.model.RetrievedDoc;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link AdminContextBuilder} 的测试。
 *
 * <p>与 {@code ReaderContextBuilderTest} 互为镜像：同一份含 {@code state} 的 payload，
 * 管理端<b>必须</b>看得到馆藏状态 —— 否则"隔离"就退化成"两端都拿不到"，
 * 读者端不泄露的断言也就失去了意义。
 *
 * <p>另有一组用例覆盖 {@code state} 的<b>实时性</b>（spec §4.3）：管理端渲染图书片段时，
 * 用 {@link BookStateProvider} 取当期值覆盖 payload 里的索引快照。
 *
 * <p>所有断言只用方法内局部变量，不引入可变的实例字段（surefire {@code parallel=methods}
 * 下 TestNG 会复用同一个测试类实例）。替身 {@link RecordingBookStateProvider} 自身有可变状态，
 * 但它由<b>每个测试方法各自 new 出来</b>，不随测试类实例被复用。
 */
public class AdminContextBuilderTest {

    /** 只读共享，ObjectMapper 配置完成后线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void 管理端上下文包含馆藏状态() {
        String context = new AdminContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000001", "大雪中的山庄",
                        bookPayload(1, "一个关于雪与山庄的故事。")))));

        Assert.assertTrue(context.contains("馆藏状态"), "管理端须能看到馆藏状态字段，实际：" + context);
        Assert.assertTrue(context.contains("在馆"), "state=1 应渲染为在馆，实际：" + context);
    }

    @Test
    public void 管理端上下文区分已借出() {
        String context = new AdminContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000002", "造彩虹的人",
                        bookPayload(0, "关于梦想与成长。")))));

        Assert.assertTrue(context.contains("已借出"), "state=0 应渲染为已借出，实际：" + context);
    }

    @Test
    public void 管理端系统提示词为管理员视角() {
        String prompt = new AdminContextBuilder().systemPrompt();

        Assert.assertTrue(prompt.contains("管理员"), "提示词须为管理员视角，实际：" + prompt);
        Assert.assertTrue(prompt.contains("不得编造"), "提示词须约束不得编造，实际：" + prompt);
        Assert.assertFalse(prompt.contains("仅管理员可见"),
                "管理端不需要声明馆藏状态不可见，实际：" + prompt);
    }

    @Test
    public void 管理端上下文保留payload其余字段() {
        String context = new AdminContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000001", "大雪中的山庄",
                        bookPayload(1, "一个关于雪与山庄的故事。")))));

        Assert.assertTrue(context.contains("大雪中的山庄"), context);
        Assert.assertTrue(context.contains("东野圭吾"), context);
        Assert.assertTrue(context.contains("北京十月文艺出版社"), context);
        Assert.assertTrue(context.contains("9787530216835"), "ISBN 属 payload 字段，应保留，实际：" + context);
        Assert.assertTrue(context.contains("一个关于雪与山庄的故事。"), context);
        Assert.assertTrue(context.contains("[1]"), "应带序号，便于与引用列表对应，实际：" + context);
    }

    @Test
    public void 真实切块的图书payload在管理端可见馆藏状态() {
        Book book = new Book();
        book.setBookId(10000001L);
        book.setName("大雪中的山庄");
        book.setAuthor("东野圭吾");
        book.setPublish("北京十月文艺出版社");
        book.setIsbn("9787530216835");
        book.setClassId(9);
        book.setIntroduction("一个关于雪与山庄的故事。");
        book.setState(1);

        RagDocument doc = new DocumentBuilder().buildBooks(Collections.singletonList(book)).get(0);

        String context = new AdminContextBuilder().buildContext(
                Collections.singletonList(new RetrievedDoc(doc, 0.9d)));

        Assert.assertTrue(context.contains("在馆"), "真实切块的 payload 在管理端应可见馆藏状态，实际：" + context);
    }

    @Test
    public void 分类文档以分类名呈现() {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("classId", 9);
        payload.put("className", "文学");

        String context = new AdminContextBuilder().buildContext(
                Collections.singletonList(retrieved(classDoc("class:9", "文学", payload.toString()))));

        Assert.assertTrue(context.contains("文学"), context);
        Assert.assertTrue(context.contains("9"), context);
    }

    @Test
    public void payload非法或缺失时不抛异常且回退到标题() {
        AdminContextBuilder builder = new AdminContextBuilder();
        String broken = builder.buildContext(Collections.singletonList(
                retrieved(bookDoc("book:10000003", "坏 JSON 的书", "{这不是合法 JSON"))));
        String empty = builder.buildContext(Collections.singletonList(
                retrieved(bookDoc("book:10000004", "空 payload 的书", null))));

        Assert.assertTrue(broken.contains("坏 JSON 的书"), broken);
        Assert.assertFalse(broken.contains("馆藏状态"), "无 state 可读时不得编造，实际：" + broken);
        Assert.assertTrue(empty.contains("空 payload 的书"), empty);
        Assert.assertFalse(empty.contains("null"), "不得把 null 字面量写进上下文，实际：" + empty);
    }

    @Test
    public void 空文档列表返回空字符串() {
        AdminContextBuilder builder = new AdminContextBuilder();

        Assert.assertEquals(builder.buildContext(null), "");
        Assert.assertEquals(builder.buildContext(Collections.<RetrievedDoc>emptyList()), "");
    }

    @Test
    public void 管理端引用映射含标题类型来源与得分() {
        RetrievedDoc doc = new RetrievedDoc(
                bookDoc("book:10000001", "大雪中的山庄", bookPayload(1, "简介。")), 0.87d);

        List<Reference> refs = new AdminContextBuilder().buildReferences(Collections.singletonList(doc));

        Assert.assertEquals(refs.size(), 1);
        Assert.assertEquals(refs.get(0).getTitle(), "大雪中的山庄");
        Assert.assertEquals(refs.get(0).getDocType(), "book");
        Assert.assertEquals(refs.get(0).getSourceId(), 10000001L);
        Assert.assertEquals(refs.get(0).getScore(), 0.87d, 1e-9);
    }

    // ---------------- 馆藏状态的实时值（spec §4.3） ----------------

    /**
     * 验收标准 5 的核心场景：一本书在<b>上次重建索引之后</b>被借走了 ——
     * payload 里的快照还写着"在馆"，而此刻的真实答案是"已借出"。
     * 改造前这里会答错，且答案没有任何"已过期"的迹象。
     */
    @Test
    public void 管理端馆藏状态取实时值而非索引快照() {
        RecordingBookStateProvider provider = providerReturning(10000001L, 0);

        AdminContextBuilder builder = new AdminContextBuilder();
        builder.setBookStateProvider(provider);

        String context = builder.buildContext(Collections.singletonList(retrieved(
                bookDoc("book:10000001", "造彩虹的人", bookPayload(1, "一本关于梦想与成长的小说。")))));

        Assert.assertTrue(context.contains("已借出"),
                "实时值（已借出）应覆盖索引快照（在馆），实际：" + context);
        Assert.assertFalse(context.contains("在馆"),
                "快照里的'在馆'必须被覆盖，否则读者会以为书还在架上，实际：" + context);
        Assert.assertEquals(provider.callCount(), 1, "每条图书片段恰好查一次");
        Assert.assertEquals(provider.calledBookIds(),
                Collections.singletonList(Long.valueOf(10000001L)), "查询用的必须是该书的 bookId");
    }

    /**
     * 实时值取不到（书被删、id 对不上、{@code state} 列为 NULL）时按快照回答 ——
     * 行为与改造前<b>逐字一致</b>。失败方向刻意选"保持原样"而不是"多出一种未知态"：
     * 快照虽可能滞后，仍是一个真实读数；凭空一句"状态未知"反而更没用。
     */
    @Test
    public void 实时值为空时管理端退回索引快照() {
        RecordingBookStateProvider provider = new RecordingBookStateProvider(
                new HashMap<Long, Integer>(), false);

        AdminContextBuilder builder = new AdminContextBuilder();
        builder.setBookStateProvider(provider);

        String onShelf = builder.buildContext(Collections.singletonList(retrieved(
                bookDoc("book:10000001", "大雪中的山庄", bookPayload(1, "普通简介。")))));
        String lentOut = builder.buildContext(Collections.singletonList(retrieved(
                bookDoc("book:10000002", "造彩虹的人", bookPayload(10000002L, 0, "普通简介。")))));

        Assert.assertTrue(onShelf.contains("馆藏状态：在馆"), "取不到实时值时按快照渲染，实际：" + onShelf);
        Assert.assertTrue(lentOut.contains("馆藏状态：已借出"), "取不到实时值时按快照渲染，实际：" + lentOut);
        Assert.assertEquals(provider.callCount(), 2, "取不到值也照常发起查询（每条图书一次）");
    }

    /**
     * 装配漏配（{@code provider} 为 {@code null}）时不得 NPE，且行为与改造前一致。
     * 这是"可选依赖"这个设计选择的直接代价测试 —— 注入是 {@code @Autowired} setter，
     * 没配上时它就是一个普通的 {@code null} 字段。
     */
    @Test
    public void 未装配实时状态读取口时管理端不抛异常并退回索引快照() {
        AdminContextBuilder builder = new AdminContextBuilder();

        String context = builder.buildContext(Collections.singletonList(retrieved(
                bookDoc("book:10000001", "大雪中的山庄", bookPayload(1, "普通简介。")))));

        Assert.assertTrue(context.contains("馆藏状态：在馆"), "未接入实时源时按快照渲染，实际：" + context);
    }

    /**
     * 装配缺失是<b>整条链</b>都要能走通的退化，不只是一条片段：一批结果里既有图书
     * （各有自己的快照）、又有分类文档，未装配读取口时全部按快照渲染，引用照常映射。
     *
     * <p>与 {@link #未装配实时状态读取口时管理端不抛异常并退回索引快照} 的分工：那条钉的是
     * "单条图书不 NPE"，这条钉的是"end to end 仍然是一次可用的回答"—— 任何一条片段出问题，
     * 或引用列表掉链子，都会在这里变红。
     */
    @Test
    public void 未装配实时状态读取口时整批片段仍按快照端到端渲染() {
        AdminContextBuilder builder = new AdminContextBuilder();

        ObjectNode classPayload = MAPPER.createObjectNode();
        classPayload.put("classId", 9);
        classPayload.put("className", "文学");

        List<RetrievedDoc> hits = Arrays.asList(
                retrieved(bookDoc("book:10000001", "第一本", bookPayload(10000001L, 1, "甲。"))),
                retrieved(bookDoc("book:10000002", "第二本", bookPayload(10000002L, 0, "乙。"))),
                retrieved(classDoc("class:9", "文学", classPayload.toString())));

        String context = builder.buildContext(hits);

        Assert.assertTrue(context.contains("馆藏状态：在馆"), "第一条按快照渲染，实际：" + context);
        Assert.assertTrue(context.contains("馆藏状态：已借出"), "第二条按快照渲染，实际：" + context);
        Assert.assertTrue(context.contains("文学"), "分类文档照常渲染，实际：" + context);
        Assert.assertTrue(context.contains("[3]"), "三条片段都应带序号，实际：" + context);

        List<Reference> refs = builder.buildReferences(hits);
        Assert.assertEquals(refs.size(), 3, "未装配读取口不影响引用映射");
        Assert.assertEquals(refs.get(1).getSourceId(), 10000002L);
    }

    /**
     * 实时查询抛异常必须在构建器内就地吞掉（spec §9.1：RAG 故障不得影响主系统）。
     * 这次查询跑在请求线程上，数据库抖动绝不能把一次提问打成 500。
     */
    @Test
    public void 实时状态查询抛异常时不外泄且退回索引快照() {
        RecordingBookStateProvider provider = new RecordingBookStateProvider(
                new HashMap<Long, Integer>(), true);

        AdminContextBuilder builder = new AdminContextBuilder();
        builder.setBookStateProvider(provider);

        String context = builder.buildContext(Collections.singletonList(retrieved(
                bookDoc("book:10000001", "大雪中的山庄", bookPayload(1, "普通简介。")))));

        Assert.assertTrue(context.contains("馆藏状态：在馆"), "查询失败应退回快照，实际：" + context);
        Assert.assertEquals(provider.callCount(), 1, "异常发生在查询之后，应确实发起过一次");
    }

    /**
     * 分类文档没有 {@code state}，不该产生一次无谓的点查 —— 检索结果里分类文档占比不低，
     * 每条都查一次库是白白的开销。
     */
    @Test
    public void 分类文档不发起实时状态查询() {
        RecordingBookStateProvider provider = providerReturning(9L, 1);

        AdminContextBuilder builder = new AdminContextBuilder();
        builder.setBookStateProvider(provider);

        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("classId", 9);
        payload.put("className", "文学");

        String context = builder.buildContext(Collections.singletonList(
                retrieved(classDoc("class:9", "文学", payload.toString()))));

        Assert.assertTrue(context.contains("文学"), context);
        Assert.assertEquals(provider.callCount(), 0, "分类文档不触发查询，实际查询了 " + provider.callCount() + " 次");
    }

    /**
     * 逐条片段各查各的：同一批结果里两条图书的快照与实时值是<b>交叉</b>的
     * （第一条 1→0、第二条 0→1）。两个方向都断言，免得"全渲染成同一个值"也能蒙混过关。
     */
    @Test
    public void 逐条图书片段各自取自己的实时状态() {
        Map<Long, Integer> live = new HashMap<Long, Integer>();
        live.put(Long.valueOf(10000001L), Integer.valueOf(0));
        live.put(Long.valueOf(10000002L), Integer.valueOf(1));
        RecordingBookStateProvider provider = new RecordingBookStateProvider(live, false);

        AdminContextBuilder builder = new AdminContextBuilder();
        builder.setBookStateProvider(provider);

        String context = builder.buildContext(Arrays.asList(
                retrieved(bookDoc("book:10000001", "第一本", bookPayload(10000001L, 1, "甲。"))),
                retrieved(bookDoc("book:10000002", "第二本", bookPayload(10000002L, 0, "乙。")))));

        Assert.assertTrue(context.contains("已借出"), "第一条的实时值是已借出，实际：" + context);
        Assert.assertTrue(context.contains("在馆"), "第二条的实时值是在馆，实际：" + context);
        Assert.assertEquals(provider.calledBookIds(),
                Arrays.asList(Long.valueOf(10000001L), Long.valueOf(10000002L)),
                "两条图书各查一次，且顺序与片段顺序一致");
    }

    // ---------------- 测试夹具 ----------------

    /** 构造一个"当期状态"固定的替身。 */
    private static RecordingBookStateProvider providerReturning(long bookId, int state) {
        Map<Long, Integer> live = new HashMap<Long, Integer>();
        live.put(Long.valueOf(bookId), Integer.valueOf(state));
        return new RecordingBookStateProvider(live, false);
    }

    /**
     * 可编排的 {@link BookStateProvider} 替身：按 {@code bookId} 给出"当期值"，
     * 并记录每一次调用 —— 调用次数是"分类文档不该查库"这类断言的唯一凭据。
     *
     * <p>它自身可变，但每个测试方法各自 {@code new} 一个，不跨方法共享。
     */
    private static final class RecordingBookStateProvider implements BookStateProvider {

        /** bookId → 当期状态；键不存在即"查不到"，返回 null。 */
        private final Map<Long, Integer> liveStates;
        private final boolean explode;
        private final List<Long> calls = new ArrayList<Long>();

        private RecordingBookStateProvider(Map<Long, Integer> liveStates, boolean explode) {
            this.liveStates = liveStates;
            this.explode = explode;
        }

        @Override
        public Integer currentState(long bookId) {
            calls.add(Long.valueOf(bookId));
            if (explode) {
                throw new IllegalStateException("模拟数据库不可用");
            }
            return liveStates.get(Long.valueOf(bookId));
        }

        private int callCount() {
            return calls.size();
        }

        private List<Long> calledBookIds() {
            return new ArrayList<Long>(calls);
        }
    }

    /** 与 {@link DocumentBuilder} 产出的图书 payload 同构（字段名必须一致）。 */
    private static String bookPayload(int state, String introduction) {
        return bookPayload(10000001L, state, introduction);
    }

    /** 同上，但指定 {@code bookId}，供"一批结果里多条图书"的用例使用。 */
    private static String bookPayload(long bookId, int state, String introduction) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("bookId", bookId);
        node.put("author", "东野圭吾");
        node.put("publish", "北京十月文艺出版社");
        node.put("isbn", "9787530216835");
        node.put("introduction", introduction);
        node.put("language", "中文");
        node.put("price", "39.50");
        node.put("pubdate", "2015-01-01");
        node.put("classId", 9);
        node.put("pressmark", 13);
        node.put("state", state);
        return node.toString();
    }

    /**
     * 构造"生产环境会真实存在"的文档：{@code JdbcVectorStore} 对
     * title/content/payload/model/contentHash 均为 NOT NULL，替身不校验，故此处一律填满。
     */
    private static RagDocument bookDoc(String docId, String title, String payload) {
        return doc(docId, "book", sourceId(docId), title, payload);
    }

    private static RagDocument classDoc(String docId, String title, String payload) {
        return doc(docId, "class", sourceId(docId), title, payload);
    }

    private static RagDocument doc(String docId, String docType, long sourceId,
                                   String title, String payload) {
        RagDocument doc = new RagDocument();
        doc.setDocId(docId);
        doc.setDocType(docType);
        doc.setSourceId(sourceId);
        doc.setTitle(title);
        doc.setContent(title);
        doc.setPayload(payload);
        doc.setModel("embedding-3");
        doc.setContentHash("hash-" + docId);
        doc.setUpdatedAt(new Date());
        return doc;
    }

    private static long sourceId(String docId) {
        return Long.parseLong(docId.substring(docId.indexOf(':') + 1));
    }

    private static RetrievedDoc retrieved(RagDocument doc) {
        return new RetrievedDoc(doc, 0.9d);
    }
}
