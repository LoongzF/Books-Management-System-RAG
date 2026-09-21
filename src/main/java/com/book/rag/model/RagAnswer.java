package com.book.rag.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次问答的交付结果（spec §5.2 第 6 步、§5.3）。
 *
 * <h3>{@code degraded} 的语义（统一定义，前端据此切换提示样式）</h3>
 * {@code degraded == true} 表示 <b>答案不是由大模型生成的</b>：
 * <ul>
 *   <li>正常生成 → {@code false}；</li>
 *   <li><b>生成失败</b> → {@code true}，此时 {@code references} 仍带检索结果
 *       （"生成失败，以下是检索到的相关结果："）—— 检索与生成解耦，用户至少拿到检索产出；</li>
 *   <li><b>检索失败</b> → {@code true}，{@code references} 为空；</li>
 *   <li><b>知识库为空</b> → {@code false}：这是正常状态提示，不是故障，不该显示成降级。</li>
 * </ul>
 *
 * <p>不可变；Jackson 按 getter 序列化为
 * {@code {"answer":...,"references":[...],"degraded":...}}。
 */
public class RagAnswer {

    private final String answer;
    private final List<Reference> references;
    private final boolean degraded;

    public RagAnswer(String answer, List<Reference> references, boolean degraded) {
        this.answer = answer == null ? "" : answer;
        this.references = references == null
                ? new ArrayList<Reference>()
                : Collections.unmodifiableList(new ArrayList<Reference>(references));
        this.degraded = degraded;
    }

    /** 面向用户的答案，或降级/空库时的提示语。 */
    public String getAnswer() {
        return answer;
    }

    /** 本次答案所依据的检索结果；可能为空，但不会为 {@code null}。 */
    public List<Reference> getReferences() {
        return references;
    }

    /** {@code true} 表示答案非大模型生成（生成失败或检索失败），见类注释。 */
    public boolean isDegraded() {
        return degraded;
    }

    @Override
    public String toString() {
        return "RagAnswer{degraded=" + degraded + ", references=" + references.size()
                + ", answer=" + answer + "}";
    }
}
