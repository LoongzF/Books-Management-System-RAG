package com.book.rag.qa;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * {@link BookStateProvider} 的 MySQL 实现：按需到 {@code book_info} 取<b>当期</b>状态（spec §4.3）。
 *
 * <p>只查这一次、一本书、一个列 —— 没有缓存。缓存的正确性前提（"借还频繁度低到可以容忍滞后"）
 * 恰恰是本类要消灭的那个假设，所以这里不引入它：一次主键点查的成本远低于它带来的错误风险。
 *
 * <h3>为什么用 {@code queryForList} 而不是 {@code queryForObject}</h3>
 * 后者的契约是"结果必须恰好一行"，查不到会抛 {@code EmptyResultDataAccessException} ——
 * 而"查不到"在这里是<b>正常输入</b>（书被删了、id 传错了），不是异常。
 * {@code queryForList} 用"空列表 / 首元素为 null"就能同时表达<b>找不到</b>与
 * <b>state 列为 NULL</b> 两种"未知"，无需靠捕获异常来区分。
 *
 * <h3>为什么列名写在 SQL 里</h3>
 * 单列点查用列名显式取值，避免将来给 {@code book_info} 加列时被 {@code SELECT *} 多带回来。
 *
 * <p>无状态、线程安全；{@code @Component} 供 Task 5 装配，测试里也可直接 {@code new} 后手动设置。
 */
@Component
public class JdbcBookStateProvider implements BookStateProvider {

    private static final Log log = LogFactory.getLog(JdbcBookStateProvider.class);

    /** 主键点查，列名显式列出。 */
    private static final String SELECT_STATE_SQL = "SELECT state FROM book_info WHERE book_id = ?";

    /** 日志里原因摘要的长度上限（与 {@code IndexService.MAX_ERROR_LENGTH} 同一取值）。 */
    private static final int MAX_ERROR_LENGTH = 300;

    private JdbcTemplate jdbcTemplate;

    /**
     * Spring 注入；测试里也可直接 {@code new} 后手动设置（与 {@code JdbcVectorStore} 同构）。
     *
     * <p><b>{@code required = false}</b>：本类是 RAG 的一个可选增强，装配缺失时应当是
     * "实时状态取不到、退回索引快照"，而不是把应用拖垮在启动阶段。默认的
     * {@code required = true} 会让 {@code JdbcTemplate} 缺失时抛
     * {@code NoSuchBeanDefinitionException}，{@link #currentState(long)} 里那条
     * {@code null} 兜底分支就永远走不到（spec §9.1：RAG 故障不得影响主系统）。
     *
     * <p>与 {@code IndexService.setDocumentBuilder} 同一写法；装配缺失的行为由
     * {@code RagFailSoftWiringTest} 用真实上下文锁定。
     */
    @Autowired(required = false)
    public void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
        if (jdbcTemplate != null) {
            this.jdbcTemplate = jdbcTemplate;
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>永不抛异常</b>：JdbcTemplate 在包装 SQLException 时会把它包成
     * {@code DataAccessException}，消息里只有 SQL 与驱动报错，不含连接串与口令。
     * 失败在这里就地转成 {@code null} 并记一条 warn —— 状态取不到只是功能降级
     * （退回索引快照），绝不该让一次提问失败（spec §9.1）。
     */
    @Override
    public Integer currentState(long bookId) {
        if (jdbcTemplate == null) {
            // 未装配（手工 new，或 Spring 装配时该 bean 缺失 —— setter 标了 required = false）：
            // 按"未知"处理，由调用方退回快照，绝不抛异常
            return null;
        }
        try {
            List<Integer> found = jdbcTemplate.queryForList(
                    SELECT_STATE_SQL, Integer.class, Long.valueOf(bookId));
            if (found == null || found.isEmpty() || found.get(0) == null) {
                return null;
            }
            return found.get(0);
        } catch (Exception e) {
            log.warn("实时查询 book_id=" + bookId + " 的馆藏状态失败，本次退回索引快照："
                    + summary(e));
            return null;
        }
    }

    /**
     * 单行、限长的摘要（异常 message 可能很长或含换行）。
     *
     * <p>折叠空白之外还必须截断：{@code DataAccessException} 的 message 会把整条多行 SQL
     * 与驱动前言一并带上，只折叠空白照样能刷掉整屏日志。上限与 {@code IndexService} 同一取值。
     */
    private static String summary(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        String text = message.replaceAll("\\s+", " ").trim();
        if (text.length() > MAX_ERROR_LENGTH) {
            return text.substring(0, MAX_ERROR_LENGTH) + "...";
        }
        return text;
    }
}
