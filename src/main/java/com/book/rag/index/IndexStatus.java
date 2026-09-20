package com.book.rag.index;

/**
 * 知识库当前状态，供管理端状态接口/页面展示（spec §5.1）。
 *
 * <p>{@code lastError} 保留"最近一次失败"的原因，直到<b>下一次重建成功</b>才清空。
 * 因此它不会在失败后立刻消失，也不会被反复失败刷成空。
 * 注意 {@code rag.enabled=false}（未启用）属于正常配置，<b>不</b>写 {@code lastError}。
 */
public class IndexStatus {

    private int docCount;
    private String lastUpdated;
    private String lastError;

    public IndexStatus() {
    }

    public IndexStatus(int docCount, String lastUpdated, String lastError) {
        this.docCount = docCount;
        this.lastUpdated = lastUpdated;
        this.lastError = lastError;
    }

    /** 向量表中的文档总数。 */
    public int getDocCount() {
        return docCount;
    }

    public void setDocCount(int docCount) {
        this.docCount = docCount;
    }

    /** 最后一次成功重建的时间（{@code yyyy-MM-dd HH:mm:ss}）；从未成功构建时为 null。 */
    public String getLastUpdated() {
        return lastUpdated;
    }

    public void setLastUpdated(String lastUpdated) {
        this.lastUpdated = lastUpdated;
    }

    /** 最后一次失败的摘要；最后一次构建成功时为 null。 */
    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    @Override
    public String toString() {
        return "IndexStatus{docCount=" + docCount + ", lastUpdated=" + lastUpdated
                + ", lastError=" + lastError + "}";
    }
}
