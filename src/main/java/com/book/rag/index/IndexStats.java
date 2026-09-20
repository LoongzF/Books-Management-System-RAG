package com.book.rag.index;

/**
 * 一次索引重建的统计结果，用于管理端"重建知识库"的反馈与日志。
 *
 * <p>四个计数互斥且覆盖全部语料：{@code inserted + updated + unchanged} 等于本次语料篇数，
 * {@code deleted} 是索引中源已不存在的篇数。{@code failed} 为 true 表示重建过程中断了，
 * 此时四个计数只是"中断前已处理的部分"，不代表索引已一致。
 */
public class IndexStats {

    private int inserted;
    private int updated;
    private int deleted;
    private int unchanged;
    private boolean failed;

    public IndexStats() {
    }

    public IndexStats(int inserted, int updated, int deleted, int unchanged) {
        this.inserted = inserted;
        this.updated = updated;
        this.deleted = deleted;
        this.unchanged = unchanged;
    }

    /** 有增、删、改任一发生；全 unchanged 时为 false。 */
    public boolean hasChanges() {
        return inserted > 0 || updated > 0 || deleted > 0;
    }

    /** 新增篇数。 */
    public int getInserted() {
        return inserted;
    }

    public void setInserted(int inserted) {
        this.inserted = inserted;
    }

    /** 内容或向量维度/模型变化而重建的篇数。 */
    public int getUpdated() {
        return updated;
    }

    public void setUpdated(int updated) {
        this.updated = updated;
    }

    /** 源已不存在、从索引中删除的篇数。 */
    public int getDeleted() {
        return deleted;
    }

    public void setDeleted(int deleted) {
        this.deleted = deleted;
    }

    /** 内容未变、被跳过的篇数（这些不会消耗 API 调用）。 */
    public int getUnchanged() {
        return unchanged;
    }

    public void setUnchanged(int unchanged) {
        this.unchanged = unchanged;
    }

    /** 重建是否失败（异常被吞掉并记入 {@link IndexStatus#getLastError()}）。 */
    public boolean isFailed() {
        return failed;
    }

    public void setFailed(boolean failed) {
        this.failed = failed;
    }

    @Override
    public String toString() {
        return "新增 " + inserted + " / 更新 " + updated + " / 删除 " + deleted
                + " / 未变 " + unchanged + (failed ? "（失败）" : "");
    }
}
