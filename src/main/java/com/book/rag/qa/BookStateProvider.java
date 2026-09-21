package com.book.rag.qa;

/**
 * 馆藏状态的<b>实时</b>读取口（spec §4.3）。
 *
 * <h3>为什么需要它</h3>
 * payload 里的 {@code state} 是<b>索引时快照</b>：图书借出/归还后向量表不会自动更新，
 * 会一直滞后到下次"重建知识库"。而"这套书在馆吗"是一个必须问当期 {@code book_info} 的问题 ——
 * 拿快照回答，就会把一本早已借出的书说成"在馆"。
 * 因此管理端在渲染回答上下文时，对本条片段实时查一次当期状态，<b>实时值优先于快照</b>。
 *
 * <h3>为什么是窄接口而不是直接给 {@code JdbcTemplate}</h3>
 * 接口只有一个方法、返回值只有三种情况（有值 / 未知 / 查失败），因此：
 * <ul>
 *   <li>{@code AdminContextBuilder} 的单元测试可以用一个几行的计数替身精确制造
 *       "实时值不同 / 返回 null / 抛异常"三种输入 —— 不需要数据库、不需要 mock 框架；</li>
 *   <li>读者端<b>结构上</b>拿不到这个口（{@link ReaderContextBuilder} 不持有、不接收、不调用它），
 *       "读者端不会发起实时查询"于是从一句承诺变成一条可以断言的类型事实；</li>
 *   <li>换实现（缓存、别的表）不影响构建器。</li>
 * </ul>
 *
 * <h3>契约</h3>
 * 实现<b>不得抛异常</b>，查不到/查失败一律返回 {@code null} —— 调用方据此退回 payload 快照。
 * 这不只是防御性编程：RAG 的任何故障都不得影响主系统（spec §9.1），
 * 而"状态查不到"完全不该让一次提问失败。
 */
public interface BookStateProvider {

    /**
     * 实时读取某本书当前的馆藏状态。
     *
     * @param bookId {@code book_info.book_id}
     * @return {@code 1} = 在馆、{@code 0} = 已借出；<b>未知 / 查不到 / 查询失败一律 {@code null}</b>
     */
    Integer currentState(long bookId);
}
