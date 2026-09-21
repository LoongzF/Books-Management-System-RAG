package com.book.rag.qa;

import com.book.rag.model.Reference;
import com.book.rag.model.RetrievedDoc;

import java.util.List;

/**
 * 检索片段 → 送 LLM 的提示词上下文（spec §6.2：<b>双端差异的唯一收敛点</b>）。
 *
 * <p>两端各有一个实现，语料与向量完全共用，权限差异只在这里体现：
 * <ul>
 *   <li>{@link AdminContextBuilder} —— 保留 payload 全部字段（含 {@code state}）；</li>
 *   <li>{@link ReaderContextBuilder} —— 剔除 {@code state}，且系统提示词声明馆藏状态不可用。</li>
 * </ul>
 *
 * <p><b>过滤发生在构造阶段，即送 LLM 之前</b>（spec §6.3）—— 不是在输出后过滤，
 * 避免模型在推理中接触到受限字段。
 *
 * <p>实现类均为无状态、线程安全，且标了 {@code @Component} 供 Task 5 装配。两个实现同时存在，
 * 因此注入方必须<b>按具体类型</b>注入（按本接口注入会产生歧义）。
 */
public interface ContextBuilder {

    /** 端侧视角的系统提示词。 */
    String systemPrompt();

    /** 把检索片段渲染成提示词上下文；无片段时返回空字符串。 */
    String buildContext(List<RetrievedDoc> docs);

    /** 映射为前端展示用的引用列表；序号与 {@link #buildContext(List)} 中的 {@code [n]} 一一对应。 */
    List<Reference> buildReferences(List<RetrievedDoc> docs);
}
