package com.book.rag.index;

import com.book.domain.Book;
import com.book.rag.model.RagDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link DocumentBuilder} 的纯单元测试 —— 不连数据库、不调 API。
 *
 * <p>核心验证点是 spec §4.2① 的 <b>content / payload 分离</b>：
 * {@code content} 是送 embedding 的语义正文（含书名/作者/出版社/ISBN/分类/简介，<b>不含 state</b>），
 * {@code payload} 是回答时可见的结构化 JSON（<b>含 state</b>）。
 *
 * <p>所有断言只用方法内局部变量，不引入可变的实例字段 —— surefire 配置了
 * {@code parallel=methods} 且 TestNG 会复用同一个测试类实例，实例字段即共享状态。
 */
public class DocumentBuilderTest {

    /** 只读共享，ObjectMapper 配置完成后线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---------------- 图书切块 ----------------

    @Test
    public void 图书content包含语义检索所需文本() {
        Book book = new Book();
        book.setBookId(10000006L);
        book.setName("人类简史");
        book.setAuthor("[以色列] 尤瓦尔·赫拉利");
        book.setPublish("中信出版社");
        book.setIsbn("9787508647357");
        book.setClassId(11);
        book.setIntroduction("十万年前，地球上至少有六种不同的人");

        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(book)).get(0);

        Assert.assertTrue(doc.getContent().contains("人类简史"));
        Assert.assertTrue(doc.getContent().contains("尤瓦尔·赫拉利"));
        Assert.assertTrue(doc.getContent().contains("中信出版社"));
        Assert.assertEquals(doc.getDocType(), "book");
        Assert.assertEquals(doc.getSourceId(), 10000006L);
        Assert.assertEquals(doc.getDocId(), "book:10000006");
    }

    @Test
    public void 图书content含简介与ISBN但不含state() {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        Assert.assertTrue(doc.getContent().contains("十万年前，地球上至少有六种不同的人"), "简介须进 content");
        Assert.assertTrue(doc.getContent().contains("9787508647357"), "ISBN 须进 content");
        Assert.assertTrue(doc.getContent().contains("11"), "未提供分类名映射时，分类字段退回落分类号");

        // state 不进语义检索：否则"在馆/已借出"会污染向量，"找书"类问题会被馆藏状态带偏
        Assert.assertFalse(doc.getContent().contains("state"), "content 不得出现 state 字样");
        Assert.assertFalse(doc.getContent().contains("在馆"), "content 不得出现馆藏状态描述");
        Assert.assertFalse(doc.getContent().contains("已借出"));
    }

    @Test
    public void 图书不设置embedding与dim_留给IndexService填充() {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        Assert.assertNull(doc.getEmbedding(), "切块阶段不得产生向量");
        Assert.assertEquals(doc.getDim(), 0, "dim 应由 IndexService 按配置填入");
    }

    @Test
    public void 图书title为书名() {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        Assert.assertEquals(doc.getTitle(), "人类简史");
    }

    @Test
    public void 图书字段为null时content不出现null字面量() {
        Book book = new Book();
        book.setBookId(1L);          // name/author/publish/isbn/introduction 全部为 null

        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(book)).get(0);

        Assert.assertFalse(doc.getContent().contains("null"),
                "null 字段必须替换为空串，实际 content=" + doc.getContent());
        Assert.assertEquals(doc.getDocId(), "book:1");
        Assert.assertEquals(doc.getTitle(), "", "title 为 null 时用空串兜底（表约束 NOT NULL）");
    }

    @Test
    public void 简介为null时仍能切块且payload字段齐全() throws Exception {
        Book book = new Book();
        book.setBookId(2L);
        book.setName("无简介的书");
        book.setAuthor("佚名");
        book.setPublish("某社");
        book.setIsbn("9780000000000");
        book.setClassId(3);
        book.setIntroduction(null);

        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(book)).get(0);

        JsonNode payload = MAPPER.readTree(doc.getPayload());
        Assert.assertEquals(payload.get("introduction").asText(), "", "null 简介写为空串");
        Assert.assertFalse(doc.getContent().contains("null"));
    }

    @Test
    public void 空图书列表返回空列表() {
        Assert.assertTrue(new DocumentBuilder().buildBooks(null).isEmpty());
        Assert.assertTrue(new DocumentBuilder()
                .buildBooks(new ArrayList<Book>()).isEmpty());
    }

    // ---------------- payload ----------------

    @Test
    public void payload是合法JSON且含state字段() throws Exception {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        JsonNode payload = MAPPER.readTree(doc.getPayload());
        Assert.assertNotNull(payload, "payload 必须是合法 JSON");

        // spec §4.3 的结构化字段全集
        Assert.assertEquals(payload.get("bookId").asLong(), 10000006L);
        Assert.assertEquals(payload.get("author").asText(), "[以色列] 尤瓦尔·赫拉利");
        Assert.assertEquals(payload.get("publish").asText(), "中信出版社");
        Assert.assertEquals(payload.get("isbn").asText(), "9787508647357");
        Assert.assertEquals(payload.get("introduction").asText(), "十万年前，地球上至少有六种不同的人");
        Assert.assertEquals(payload.get("language").asText(), "中文");
        Assert.assertEquals(payload.get("price").asText(), "45.00");
        Assert.assertEquals(payload.get("pubdate").asText(), "2014-11-01");
        Assert.assertEquals(payload.get("classId").asInt(), 11);
        Assert.assertEquals(payload.get("pressmark").asInt(), 3);
        Assert.assertEquals(payload.get("state").asInt(), 1, "payload 必须含 state（管理端需要）");
    }

    @Test
    public void 分类文档payload含classId与className() throws Exception {
        ClassInfo info = new ClassInfo();
        info.setClassId(9);
        info.setClassName("文学");

        RagDocument doc = new DocumentBuilder().buildClasses(
                Collections.singletonList(info)).get(0);

        JsonNode payload = MAPPER.readTree(doc.getPayload());
        Assert.assertEquals(payload.get("classId").asInt(), 9);
        Assert.assertEquals(payload.get("className").asText(), "文学");
    }

    // ---------------- contentHash ----------------

    @Test
    public void contentHash在内容不变时稳定_内容变化时改变() {
        DocumentBuilder builder = new DocumentBuilder();

        String first = builder.buildBooks(Collections.singletonList(fullBook()))
                .get(0).getContentHash();
        String second = builder.buildBooks(Collections.singletonList(fullBook()))
                .get(0).getContentHash();
        Assert.assertEquals(second, first, "同一本书构建两次，hash 必须相同");

        Book changed = fullBook();
        changed.setIntroduction("换了一段完全不同的简介");
        String afterChange = builder.buildBooks(Collections.singletonList(changed))
                .get(0).getContentHash();
        Assert.assertNotEquals(afterChange, first, "简介变了，hash 必须变");
    }

    @Test
    public void state变化也会改变contentHash() {
        DocumentBuilder builder = new DocumentBuilder();

        Book borrowed = fullBook();
        borrowed.setState(0);   // 已借出
        String hashBorrowed = builder.buildBooks(Collections.singletonList(borrowed))
                .get(0).getContentHash();

        String hashInLibrary = builder.buildBooks(Collections.singletonList(fullBook()))
                .get(0).getContentHash();

        // state 不进 content，但进 payload —— 因此重建时能刷新 payload 中的快照（spec §4.3）
        Assert.assertNotEquals(hashBorrowed, hashInLibrary,
                "state 变了，payload 变了，hash 必须变，否则重建时刷不到快照");
    }

    @Test
    public void contentHash是32位小写十六进制MD5() {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        Assert.assertTrue(doc.getContentHash().matches("[0-9a-f]{32}"),
                "实际：" + doc.getContentHash());
    }

    @Test
    public void contentHash等于content与payload拼接的MD5() throws Exception {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook())).get(0);

        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
        byte[] bytes = digest.digest((doc.getContent() + doc.getPayload()).getBytes("UTF-8"));
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xf, 16));
            hex.append(Character.forDigit(b & 0xf, 16));
        }

        Assert.assertEquals(doc.getContentHash(), hex.toString());
    }

    // ---------------- 分类切块 ----------------

    @Test
    public void 分类文档使用class前缀() {
        ClassInfo info = new ClassInfo();
        info.setClassId(9);
        info.setClassName("文学");

        RagDocument doc = new DocumentBuilder().buildClasses(
                Collections.singletonList(info)).get(0);

        Assert.assertEquals(doc.getDocId(), "class:9");
        Assert.assertEquals(doc.getDocType(), "class");
        Assert.assertEquals(doc.getSourceId(), 9L);
        Assert.assertEquals(doc.getTitle(), "文学");
        Assert.assertTrue(doc.getContent().contains("文学"), "分类名须进 content");
        Assert.assertNull(doc.getEmbedding());
    }

    @Test
    public void 空分类列表返回空列表() {
        Assert.assertTrue(new DocumentBuilder().buildClasses(null).isEmpty());
        Assert.assertTrue(new DocumentBuilder()
                .buildClasses(new ArrayList<ClassInfo>()).isEmpty());
    }

    // ---------------- 分类名解析（IndexService 传入 class_info 的映射） ----------------

    @Test
    public void 传入分类映射时content用分类名而不是分类号() {
        Map<Integer, String> classNames = new HashMap<Integer, String>();
        classNames.put(11, "文学");

        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook()), classNames).get(0);

        Assert.assertTrue(doc.getContent().contains("文学"));
        Assert.assertFalse(doc.getContent().contains("分类：11"),
                "有分类名时不应落分类号，实际：" + doc.getContent());
    }

    @Test
    public void 分类号查不到名字时退回分类号本身() {
        RagDocument doc = new DocumentBuilder().buildBooks(
                Collections.singletonList(fullBook()),
                new HashMap<Integer, String>()).get(0);

        Assert.assertTrue(doc.getContent().contains("11"), "实际：" + doc.getContent());
        Assert.assertFalse(doc.getContent().contains("null"));
    }

    // ---------------- 工具 ----------------

    /** 一本字段齐全的书，供各用例复用（每次返回新实例，避免用例间互相影响）。 */
    private static Book fullBook() {
        Book book = new Book();
        book.setBookId(10000006L);
        book.setName("人类简史");
        book.setAuthor("[以色列] 尤瓦尔·赫拉利");
        book.setPublish("中信出版社");
        book.setIsbn("9787508647357");
        book.setLanguage("中文");
        book.setPrice(new BigDecimal("45.00"));
        // 用本机时区的 2014-11-01 零点，这样"格式化为 yyyy-MM-dd"的期望值在任何时区都成立
        book.setPubdate(new GregorianCalendar(2014, Calendar.NOVEMBER, 1).getTime());
        book.setClassId(11);
        book.setPressmark(3);
        book.setState(1);
        book.setIntroduction("十万年前，地球上至少有六种不同的人");
        return book;
    }
}
