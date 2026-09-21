package com.book.rag.qa;

import com.book.rag.model.RagDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 管理端上下文构建：{@code payload} 原样使用，<b>含馆藏状态 {@code state}</b>（spec §6.2）。
 *
 * <p>渲染骨架全部来自 {@link AbstractContextBuilder}，本类只做两件事：管理员视角的系统提示词，
 * 以及把 {@code state} 换成<b>实时值</b>。差异越少，两端越不会各自漂移。
 *
 * <h3>为什么 {@code state} 要另取实时值（spec §4.3）</h3>
 * payload 里的 {@code state} 是<b>索引时快照</b>，借出/归还后一直滞后到下次"重建知识库"。
 * 管理端最常问的恰恰是"这本书还在馆吗"，拿快照回答会把一本早已借出的书说成"在馆"，
 * 而且<b>没有任何迹象表明答案已经过期</b>。因此本类在渲染每条图书片段前，
 * 通过 {@link BookStateProvider} 实时查一次当期 {@code book_info.state}，
 * 取到即以它为准（见 {@link AbstractContextBuilder#currentState(RagDocument)}）。
 *
 * <p><b>实时值取不到就退回快照</b>，而不是写"未知"：快照虽然可能滞后，但它仍是一个
 * 真实的读数，比凭空一句"状态未知"更有用；且这条路径的失败方向必须是"行为与改造前一致"，
 * 这样数据库抖动也不会让管理端的回答多出一种新形态。
 *
 * <h3>{@code BookStateProvider} 是可选依赖</h3>
 * 用 setter 注入而非构造器注入，于是：单元测试可以 {@code new} 出一个不接数据库的构建器；
 * 万一装配缺失（{@code null}），本类退回快照、行为与本改造前逐字一致，<b>绝不 NPE</b>。
 *
 * <p>"装配缺失"这条路径要真的可达，setter 必须标 {@code @Autowired(required = false)}
 * —— 否则缺失时抛在上下文启动阶段，兜底分支是死代码。见
 * {@link #setBookStateProvider(BookStateProvider)}。
 *
 * <p>无状态、线程安全；{@code @Component} 供 Task 5 按具体类型注入，测试里可直接 {@code new}。
 */
@Component
public class AdminContextBuilder extends AbstractContextBuilder {

    /**
     * 实时状态读取口；{@code null} 表示未装配 —— 此时本类完全按索引快照工作。
     * 与 {@code ReaderContextBuilder} 的关键差别就在这里：它<b>没有</b>这个字段。
     */
    private BookStateProvider bookStateProvider;

    /**
     * Spring 注入；测试里也可手动设置。
     *
     * <p><b>{@code required = false} 不是可选的风格问题，而是本类"可选依赖"契约的组成部分。</b>
     * {@code @Autowired} 的默认值是 {@code required = true}，那样写的话装配缺失会抛
     * {@code NoSuchBeanDefinitionException} —— 而且抛在<b>上下文启动</b>时，不是调用时：
     * 上面承诺的 {@code null} 兜底分支永远走不到，一个可选 RAG 增强的漏配会把整个应用
     * 拖垮在启动阶段（spec §9.1：RAG 故障不得影响主系统）。用 {@code required = false}
     * 把"缺失"降级成一个普通字段值，兜底分支才真正可达。
     *
     * <p>与 {@code IndexService.setDocumentBuilder} 同一写法：全模块的可选协作者
     * 在 Spring 表面上保持一致的 fail-soft 形态。装配缺失的行为由
     * {@code RagFailSoftWiringTest} 用真实上下文锁定。
     */
    @Autowired(required = false)
    public void setBookStateProvider(BookStateProvider bookStateProvider) {
        if (bookStateProvider != null) {
            this.bookStateProvider = bookStateProvider;
        }
    }

    @Override
    public String systemPrompt() {
        return "你是一名图书馆管理员助手，负责协助馆藏管理、采购分析与读者服务。"
                + "回答需基于给定的检索片段，不得编造。若片段中没有相关信息，明确说明。";
    }

    /**
     * {@inheritDoc}
     *
     * <p>未装配 {@link BookStateProvider} 时返回 {@code null}（= 未知），渲染随即退回快照。
     *
     * <p>取的是 {@code doc.getSourceId()}：它<b>就是</b> {@code bookId}
     * （索引时由 {@code DocumentBuilder.newDocument} 从同一个 {@code Book.bookId} 写入，
     * 与 payload 里的 {@code bookId} 同源）。不再解析一遍 JSON —— 少一次解析，
     * 也避免"payload 坏了就查不到实时状态"这层无谓耦合。基类已保证本方法只对图书文档调用。
     */
    @Override
    protected Integer currentState(RagDocument doc) {
        if (bookStateProvider == null) {
            return null;
        }
        return bookStateProvider.currentState(doc.getSourceId());
    }
}
