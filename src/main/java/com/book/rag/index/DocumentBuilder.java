package com.book.rag.index;

import com.book.domain.Book;
import com.book.rag.model.RagDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 语料切块：把 {@code book_info} / {@code class_info} 的行转成待建索引的
 * {@link RagDocument}。<b>一书一档、一分类一档，不做二次切分</b>（spec §4.3）——
 * 最长图书简介约 500 字，远低于 embedding-3 单条 3072 token 上限。
 *
 * <h3>content 与 payload 的分离（spec §4.2①，本模块的核心设计）</h3>
 * <ul>
 *   <li>{@code content} 决定<b>能检索到什么</b>：送 embedding 的语义正文，
 *       形如 {@code 《书名》 作者：X 出版社：Y ISBN：Z 分类：C 简介：I}。<b>不含 state</b> ——
 *       馆藏状态是易变的管理信息，混进向量会把"找书"类查询带偏。</li>
 *   <li>{@code payload} 决定<b>回答时能看到什么</b>：结构化字段 JSON，<b>含 state</b>，
 *       由双端各自的 ContextBuilder 过滤后再送 LLM。</li>
 * </ul>
 * 因此种子向量只有一份、双端共用，权限差异只体现在 ContextBuilder 一个类里。
 *
 * <h3>增量重建</h3>
 * {@code contentHash = MD5(content + payload)}。重建时逐条比对，只对新增/改动的文档
 * 重调 Embedding。注意 {@code state} 虽不进 content 却进 payload，所以图书借出/归还后
 * 重建能刷新 payload 里的快照（spec §4.3「state 的实时性问题」）。
 *
 * <p>本类<b>不设置 embedding 与 dim</b> —— 那由 {@link IndexService} 调 LlmClient 后填入。
 *
 * <p>无状态、线程安全；{@code @Component} 供 Task 5 装配，测试里可直接 {@code new}。
 */
@Component
public class DocumentBuilder {

    /** ObjectMapper 配置完成后线程安全，全类共用一个实例。 */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** 向量模型名由 RagProperties 决定，切块阶段不臆测，留空由 IndexService 填。 */
    private static final int UNASSIGNED_DIM = 0;

    // ---------------- 图书 ----------------

    /** 等价于 {@link #buildBooks(List, Map)} 且无分类名映射（分类字段退回落分类号）。 */
    public List<RagDocument> buildBooks(List<Book> books) {
        return buildBooks(books, Collections.<Integer, String>emptyMap());
    }

    /**
     * @param classNames {@code classId → 分类名}，用于把分类号渲染成可检索的中文名；
     *                   查不到名字时退回分类号本身。
     */
    public List<RagDocument> buildBooks(List<Book> books, Map<Integer, String> classNames) {
        List<RagDocument> docs = new ArrayList<RagDocument>();
        if (books == null) {
            return docs;
        }
        Map<Integer, String> names = classNames == null
                ? Collections.<Integer, String>emptyMap() : classNames;

        for (Book book : books) {
            if (book == null) {
                continue;
            }
            long bookId = book.getBookId();
            String category = renderCategory(book.getClassId(), names);
            String content = "《" + text(book.getName()) + "》"
                    + " 作者：" + text(book.getAuthor())
                    + " 出版社：" + text(book.getPublish())
                    + " ISBN：" + text(book.getIsbn())
                    + " 分类：" + category
                    + " 简介：" + text(book.getIntroduction());

            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("bookId", Long.valueOf(bookId));
            payload.put("author", text(book.getAuthor()));
            payload.put("publish", text(book.getPublish()));
            payload.put("isbn", text(book.getIsbn()));
            payload.put("introduction", text(book.getIntroduction()));
            payload.put("language", text(book.getLanguage()));
            // toPlainString：BigDecimal("1E-2") 直接 toString 会得到科学计数法，读起来不像价格
            payload.put("price", book.getPrice() == null ? "" : book.getPrice().toPlainString());
            payload.put("pubdate", formatDate(book.getPubdate()));
            payload.put("classId", Integer.valueOf(book.getClassId()));
            payload.put("pressmark", Integer.valueOf(book.getPressmark()));
            // state 是索引时快照；回答馆藏状态时由 ContextBuilder 实时查库，不用这个值
            payload.put("state", Integer.valueOf(book.getState()));

            String json = toJson(payload);
            docs.add(newDocument("book:" + bookId, "book", bookId, text(book.getName()),
                    content, json));
        }
        return docs;
    }

    // ---------------- 分类 ----------------

    public List<RagDocument> buildClasses(List<ClassInfo> classes) {
        List<RagDocument> docs = new ArrayList<RagDocument>();
        if (classes == null) {
            return docs;
        }
        for (ClassInfo info : classes) {
            if (info == null) {
                continue;
            }
            int classId = info.getClassId();
            String className = text(info.getClassName());

            // 与图书 content 同构：先给"标题"式的主题词，再给结构化补充，便于语义匹配
            String content = "《" + className + "》 分类：" + className
                    + " 分类号：" + classId;

            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("classId", Integer.valueOf(classId));
            payload.put("className", className);

            docs.add(newDocument("class:" + classId, "class", classId, className,
                    content, toJson(payload)));
        }
        return docs;
    }

    // ---------------- 内部工具 ----------------

    private static RagDocument newDocument(String docId, String docType, long sourceId,
                                           String title, String content, String payload) {
        RagDocument doc = new RagDocument();
        doc.setDocId(docId);
        doc.setDocType(docType);
        doc.setSourceId(sourceId);
        doc.setTitle(title);
        doc.setContent(content);
        doc.setPayload(payload);
        // embedding / model 留待 IndexService 填充；dim 显式置零，避免读到未初始化的语义
        doc.setEmbedding(null);
        doc.setDim(UNASSIGNED_DIM);
        doc.setModel(null);
        doc.setContentHash(md5(content + payload));
        doc.setUpdatedAt(null);
        return doc;
    }

    /** 分类号的渲染：优先中文名，查不到时退回数字，都没有则留空。 */
    private static String renderCategory(int classId, Map<Integer, String> classNames) {
        if (classId <= 0) {
            return "";
        }
        String name = classNames.get(Integer.valueOf(classId));
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }
        return String.valueOf(classId);
    }

    /** null 一律替换为空串，避免 {@code "null"} 字面量进 content 污染向量。 */
    private static String text(String value) {
        return value == null ? "" : value;
    }

    /** 按本机时区格式化 —— 与 {@code BookDao} 用 {@code ResultSet.getDate} 读出的语义一致。 */
    private static String formatDate(Date date) {
        if (date == null) {
            return "";
        }
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date);
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return OBJECT_MAPPER.writeValueAsString(payload);
        } catch (Exception e) {
            // 纯 Map<String,Object>（字符串/整数）的序列化不可能失败；真失败说明环境异常，直接暴露
            throw new IllegalStateException("payload 序列化失败: " + e.getMessage(), e);
        }
    }

    /** 32 位小写十六进制 MD5，用于增量重建时比对。 */
    static String md5(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("MD5").digest(text.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            // MD5 与 UTF-8 都是 JDK 必备算法，不可能缺失
            throw new IllegalStateException("计算 contentHash 失败: " + e.getMessage(), e);
        }
    }
}
