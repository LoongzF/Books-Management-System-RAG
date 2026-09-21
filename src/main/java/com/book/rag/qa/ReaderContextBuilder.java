package com.book.rag.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/**
 * 读者端上下文构建：<b>在送 LLM 之前就把 {@code state} 从 payload 里剔除</b>（spec §6.3）。
 *
 * <h3>为什么是"剔除"而不是"不渲染"</h3>
 * 剔除发生在<b>上下文构造阶段</b>，不是在输出后过滤 —— 模型自始至终接触不到馆藏状态，
 * 也就没有"推理中用到受限字段再被事后抹掉"的机会。渲染骨架由
 * {@link AbstractContextBuilder} 统一持有，本类唯一的差异点就是下面这个方法。
 *
 * <h3>为什么用 Jackson 而非字符串替换</h3>
 * {@link ObjectNode#remove(String)} 作用在解析后的 JSON 树上，按<b>键</b>删除；
 * 而 {@code replace("state", "")} 之类的手术会误伤简介正文里赫然写着的
 * "本书讨论 state 概念" —— 键与文本是两回事，只有前者才该删。
 *
 * <h3>本类<b>不</b>发起实时状态查询（spec §4.3）</h3>
 * 管理端会用 {@link BookStateProvider} 到 {@code book_info} 取当期状态，读者端则不会 ——
 * 既然 {@code state} 对读者根本不可见，为它查一次库既是浪费也是越权。
 * 这一点由结构保证：本类不持有 {@link BookStateProvider}，也不覆写
 * {@link AbstractContextBuilder#currentState(RagDocument)}（基类默认返回 {@code null}），
 * 因此"读者端不会查库"不是约定，而是一条可以断言的类型事实。
 *
 * <p>无状态、线程安全；{@code @Component} 供 Task 5 按具体类型注入，测试里可直接 {@code new}。
 */
@Component
public class ReaderContextBuilder extends AbstractContextBuilder {

    @Override
    public String systemPrompt() {
        return "你是一名图书馆读者服务助手，帮助读者找书、了解图书内容与获取推荐。"
                + "回答需基于给定的检索片段，不得编造。"
                + "馆藏状态（在馆/已借出）你无法获知，若读者询问请说明该信息仅管理员可见。";
    }

    /**
     * 读者可见的 payload = 原 payload 去掉 {@code state} 键。
     * 键不存在时 {@code remove} 是空操作，因此对分类文档、老数据都安全。
     *
     * <p><b>注意 Jackson 2.8 的返回语义</b>：{@code ObjectNode.remove(String)} 返回的是
     * <b>被摘掉的那个子节点</b>（不存在时为 {@code null}），不是被操作的父节点 ——
     * 写成链式返回会把 payload 整个换成 state 的数值。因此必须分两步：
     * 先 {@code remove} 就地修改，再返回 {@code node} 本身。
     * {@code ReaderContextBuilderTest} 的字段断言正是为拦住这类错误而写。
     */
    @Override
    protected JsonNode visiblePayload(JsonNode payload) {
        if (payload.isObject()) {
            ObjectNode node = (ObjectNode) payload;
            node.remove(STATE_KEY);
            return node;
        }
        return payload;
    }
}
