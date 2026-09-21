package com.book.rag.qa;

import org.springframework.stereotype.Component;

/**
 * 管理端上下文构建：{@code payload} 原样使用，<b>含馆藏状态 {@code state}</b>（spec §6.2）。
 *
 * <p>渲染骨架全部来自 {@link AbstractContextBuilder}，本类只提供管理员视角的系统提示词 ——
 * 差异越少，两端越不会各自漂移。
 *
 * <p>{@code state} 数值会渲染成"在馆"/"已借出"，这是对索引快照的<b>查表</b>而非推断；
 * 键不存在时整个字段省略，绝不渲染出空值行。
 *
 * <p>无状态、线程安全；{@code @Component} 供 Task 5 按具体类型注入，测试里可直接 {@code new}。
 */
@Component
public class AdminContextBuilder extends AbstractContextBuilder {

    @Override
    public String systemPrompt() {
        return "你是一名图书馆管理员助手，负责协助馆藏管理、采购分析与读者服务。"
                + "回答需基于给定的检索片段，不得编造。若片段中没有相关信息，明确说明。";
    }
}
