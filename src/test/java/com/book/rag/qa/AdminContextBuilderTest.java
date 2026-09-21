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

import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * {@link AdminContextBuilder} 的测试。
 *
 * <p>与 {@code ReaderContextBuilderTest} 互为镜像：同一份含 {@code state} 的 payload，
 * 管理端<b>必须</b>看得到馆藏状态 —— 否则"隔离"就退化成"两端都拿不到"，
 * 读者端不泄露的断言也就失去了意义。
 *
 * <p>所有断言只用方法内局部变量，不引入可变的实例字段（surefire {@code parallel=methods}
 * 下 TestNG 会复用同一个测试类实例）。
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

    // ---------------- 测试夹具 ----------------

    /** 与 {@link DocumentBuilder} 产出的图书 payload 同构（字段名必须一致）。 */
    private static String bookPayload(int state, String introduction) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("bookId", 10000001L);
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
