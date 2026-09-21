package com.book.rag.model;

/**
 * 问答结果中的一条引用来源（spec §5.2 第 6 步）。
 *
 * <p>字段刻意只保留展示与跳转所需的最小集：{@code docType} 区分 {@code book} / {@code class}，
 * {@code sourceId} 供前端拼详情页链接（管理端 {@code bookdetail.html?bookId=}、
 * 读者端 {@code readerbookdetail.html?bookId=}）。
 *
 * <p><b>不含馆藏状态</b> —— 引用两端共用同一结构，读者端不会经由这里拿到受限字段。
 *
 * <p>不可变；Jackson 按 getter 序列化为 {@code {"title":...,"docType":...,"sourceId":...,"score":...}}。
 */
public class Reference {

    private final String title;
    private final String docType;
    private final long sourceId;
    private final double score;

    public Reference(String title, String docType, long sourceId, double score) {
        this.title = title == null ? "" : title;
        this.docType = docType == null ? "" : docType;
        this.sourceId = sourceId;
        this.score = score;
    }

    /** 书名 / 分类名。 */
    public String getTitle() {
        return title;
    }

    /** {@code book} | {@code class}。 */
    public String getDocType() {
        return docType;
    }

    /** 来源表主键，前端据此跳转详情页。 */
    public long getSourceId() {
        return sourceId;
    }

    /** 与当前问题的余弦相似度，取值 {@code [-1, 1]}。 */
    public double getScore() {
        return score;
    }

    @Override
    public String toString() {
        return "Reference{" + docType + ":" + sourceId + ", title=" + title
                + ", score=" + score + "}";
    }
}
