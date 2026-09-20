package com.book.rag.llm;

import java.util.List;

/** LLM 调用接缝：屏蔽具体厂商的 HTTP 细节，便于测试替换。 */
public interface LlmClient {

    /**
     * 批量向量化。**严格 1:1**：返回列表长度恒等于 {@code texts.size()}，且第 i 个向量
     * 对应第 i 个输入文本，调用方可以直接按位置 zip 回文档。
     *
     * <p>空白字符串（{@code ""}、纯空白）与 {@code null} 元素对应**零向量**——
     * 零向量与任何向量的余弦相似度都是 0，因此空白文档永远不会被检索命中，但位置对齐始终成立。
     *
     * <p>入参为 {@code null} 或空列表时返回空列表。
     */
    List<double[]> embed(List<String> texts);

    /** 单轮对话生成，messages 首条应为 system。 */
    String chat(List<Message> messages);
}
