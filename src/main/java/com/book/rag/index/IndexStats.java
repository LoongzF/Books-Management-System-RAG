package com.book.rag.index;

/**
 * 一次索引重建的统计结果，用于管理端"重建知识库"的反馈与日志。
 *
 * <h3>三种互斥的结果状态</h3>
 * <ol>
 *   <li><b>正常</b>：{@code disabled == false}、{@code failed == false}，四个计数描述本次增量；</li>
 *   <li><b>未启用</b>：{@code disabled == true}、{@code failed == false}、四个计数全为 0。
 *       这是 {@code rag.enabled=false} 或未配置 API Key 的<b>正常配置</b>，不是错误，
 *       因此不写 {@link IndexStatus#getLastError()}；</li>
 *   <li><b>失败</b>：{@code failed == true}、{@code disabled == false}，此时
 *       {@link IndexStatus#getLastError()} 必为非空原因，四个计数只是"中断前已处理的部分"，
 *       不代表索引已一致。</li>
 * </ol>
 *
 * <p>{@code disabled} 与 {@code failed} <b>永不同时为 true</b>：调用方据此可以放心地把
 * {@code failed} 当作"出错了、去看 lastError"，把 {@code disabled} 当作"没启用、无需处理"，
 * 不会再出现"失败但没有原因"的自相矛盾状态。
 *
 * <p>四个计数互斥且覆盖全部语料：{@code inserted + updated + unchanged} 等于本次语料篇数，
 * {@code deleted} 是索引中源已不存在的篇数。
 */
public class IndexStats {

    private int inserted;
    private int updated;
    private int deleted;
    private int unchanged;
    private boolean failed;
    private boolean disabled;

    public IndexStats() {
    }

    public IndexStats(int inserted, int updated, int deleted, int unchanged) {
        this.inserted = inserted;
        this.updated = updated;
        this.deleted = deleted;
        this.unchanged = unchanged;
    }

    /**
     * 未启用（{@code rag.enabled=false} 或未配置 API Key）时的统计：
     * 零计数、{@code disabled=true}、{@code failed=false}。
     */
    public static IndexStats disabled() {
        IndexStats stats = new IndexStats(0, 0, 0, 0);
        stats.setDisabled(true);
        return stats;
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

    /**
     * 重建是否因异常中断。为 true 时 {@link IndexStatus#getLastError()} 必为非空原因
     * （异常被吞掉并记入其中）。
     *
     * <p>本方法<b>只</b>表示真正的异常；"未启用"走 {@link #isDisabled()}。
     * 因此不会出现"failed 为 true 但 lastError 为空"的自相矛盾状态。
     */
    public boolean isFailed() {
        return failed;
    }

    public void setFailed(boolean failed) {
        this.failed = failed;
    }

    /**
     * 是否因 RAG 未启用而根本没有执行重建（正常配置，非错误）。
     * 为 true 时四个计数必为 0、{@link #isFailed()} 必为 false。
     */
    public boolean isDisabled() {
        return disabled;
    }

    public void setDisabled(boolean disabled) {
        this.disabled = disabled;
    }

    @Override
    public String toString() {
        if (disabled) {
            return "未启用，未执行重建";
        }
        return "新增 " + inserted + " / 更新 " + updated + " / 删除 " + deleted
                + " / 未变 " + unchanged + (failed ? "（失败）" : "");
    }
}
