package com.book.rag.model;

import java.io.Serializable;
import java.util.Date;

/**
 * 向量库中的一篇文档（对应 {@code rag_document} 表的一行）。
 *
 * <p>设计要点（见 spec §4.2）：
 * <ul>
 *   <li>{@code content} 决定<b>能检索到什么</b> —— 送 embedding 的语义正文，双端共用同一份向量；</li>
 *   <li>{@code payload} 决定<b>回答时能看到什么</b> —— 结构化字段 JSON，由双端各自的
 *       ContextBuilder 过滤后再送 LLM。</li>
 * </ul>
 */
public class RagDocument implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 主键，形如 {@code book:10000006} / {@code class:11}。 */
    private String docId;
    /** {@code book} | {@code class}。 */
    private String docType;
    /** 来源表主键。 */
    private long sourceId;
    /** 书名/分类名，用于引用展示。 */
    private String title;
    /** 送 embedding 的语义正文。 */
    private String content;
    /** 结构化字段 JSON 字符串。 */
    private String payload;
    /** 向量；可能为 null（例如仅需比对 content_hash 时未装载向量）。 */
    private double[] embedding;
    /** 向量维度，正常应等于 {@code RagProperties.getEmbeddingDim()}。 */
    private int dim;
    /** 产生该向量的 embedding 模型名，如 {@code embedding-3}。 */
    private String model;
    /** MD5(content + payload)，用于增量重建时判断是否需要重新调 embedding。 */
    private String contentHash;
    /** 最后一次写入时间。 */
    private Date updatedAt;

    public RagDocument() {
    }

    public RagDocument(String docId, String docType, long sourceId, String title, String content,
                       String payload, double[] embedding, int dim, String model,
                       String contentHash, Date updatedAt) {
        this.docId = docId;
        this.docType = docType;
        this.sourceId = sourceId;
        this.title = title;
        this.content = content;
        this.payload = payload;
        this.embedding = embedding;
        this.dim = dim;
        this.model = model;
        this.contentHash = contentHash;
        this.updatedAt = updatedAt;
    }

    public String getDocId() {
        return docId;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public String getDocType() {
        return docType;
    }

    public void setDocType(String docType) {
        this.docType = docType;
    }

    public long getSourceId() {
        return sourceId;
    }

    public void setSourceId(long sourceId) {
        this.sourceId = sourceId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public double[] getEmbedding() {
        return embedding;
    }

    public void setEmbedding(double[] embedding) {
        this.embedding = embedding;
    }

    public int getDim() {
        return dim;
    }

    public void setDim(int dim) {
        this.dim = dim;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public Date getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Date updatedAt) {
        this.updatedAt = updatedAt;
    }

    @Override
    public String toString() {
        return "RagDocument{" + docId + ", type=" + docType + ", title=" + title
                + ", dim=" + dim + ", model=" + model + "}";
    }
}
