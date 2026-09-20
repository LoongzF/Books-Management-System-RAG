package com.book.rag.model;

/**
 * 一次检索命中的结果：文档本身 + 它与查询向量的余弦相似度得分。
 *
 * <p>得分越高越相关，取值 {@code [-1, 1]}；零向量（空白文档）恒为 {@code 0}。
 */
public class RetrievedDoc {

    private RagDocument doc;
    private double score;

    public RetrievedDoc() {
    }

    public RetrievedDoc(RagDocument doc, double score) {
        this.doc = doc;
        this.score = score;
    }

    public RagDocument getDoc() {
        return doc;
    }

    public void setDoc(RagDocument doc) {
        this.doc = doc;
    }

    public double getScore() {
        return score;
    }

    public void setScore(double score) {
        this.score = score;
    }

    @Override
    public String toString() {
        return "RetrievedDoc{" + (doc == null ? "null" : doc.getDocId()) + ", score=" + score + "}";
    }
}
