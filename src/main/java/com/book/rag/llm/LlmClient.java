package com.book.rag.llm;

import java.util.List;

/** LLM 调用接缝：屏蔽具体厂商的 HTTP 细节，便于测试替换。 */
public interface LlmClient {

    /** 批量向量化，返回顺序与输入一致。 */
    List<double[]> embed(List<String> texts);

    /** 单轮对话生成，messages 首条应为 system。 */
    String chat(List<Message> messages);
}
