package com.book.rag.llm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 供后续任务测试使用的 {@link LlmClient} 替身：不访问网络，行为完全确定。
 *
 * <ul>
 *   <li>{@link #embed(List)}：严格 1:1，长度恒等于输入；非空白文本返回按内容 hash 生成的伪向量
 *       （同一文本始终得到同一向量），空白与 {@code null} 位置返回零向量。</li>
 *   <li>{@link #chat(List)}：返回 {@link #setChatResponse(String)} 设定的固定回复，
 *       并把收到的 messages 记录到 {@link #capturedCalls} 供断言。</li>
 *   <li>{@link #setChatThrows(Exception)}：让 {@code chat} 抛异常，用于测试降级路径。</li>
 * </ul>
 */
public class FakeLlmClient implements LlmClient {

    /** 与真实模型保持一致的向量维度，避免上层维度校验误判。 */
    public static final int DIM = 1024;

    private final List<List<Message>> capturedCalls =
            Collections.synchronizedList(new ArrayList<List<Message>>());
    private final List<List<String>> capturedEmbedInputs =
            Collections.synchronizedList(new ArrayList<List<String>>());

    private volatile String chatResponse;
    private volatile Exception chatThrows;
    private volatile int chatDelayMs;

    public FakeLlmClient() {
        this("固定回复");
    }

    public FakeLlmClient(String chatResponse) {
        this.chatResponse = chatResponse;
    }

    public void setChatResponse(String chatResponse) {
        this.chatResponse = chatResponse;
    }

    public void setChatThrows(Exception chatThrows) {
        this.chatThrows = chatThrows;
    }

    /** 模拟慢响应，用于测试超时/耗时展示。 */
    public void setChatDelayMs(int chatDelayMs) {
        this.chatDelayMs = chatDelayMs;
    }

    /** 收到的全部 chat 调用，按调用先后顺序。 */
    public List<List<Message>> getCapturedCalls() {
        return capturedCalls;
    }

    /** 最近一次 chat 调用收到的 messages；从未调用时返回空列表。 */
    public List<Message> lastChatMessages() {
        synchronized (capturedCalls) {
            if (capturedCalls.isEmpty()) {
                return Collections.emptyList();
            }
            return capturedCalls.get(capturedCalls.size() - 1);
        }
    }

    /** 收到的全部 embed 调用入参。 */
    public List<List<String>> getCapturedEmbedInputs() {
        return capturedEmbedInputs;
    }

    public void reset() {
        capturedCalls.clear();
        capturedEmbedInputs.clear();
    }

    /**
     * 与 {@link LlmClient#embed(List)} 的契约一致：长度恒等于 {@code texts.size()}，
     * 按位置一一对应；空白与 {@code null} 位置返回零向量（见 {@link #pseudoVector(String)}）。
     */
    @Override
    public List<double[]> embed(List<String> texts) {
        capturedEmbedInputs.add(texts == null ? null : new ArrayList<String>(texts));
        if (texts == null || texts.isEmpty()) {
            return new ArrayList<double[]>();
        }
        List<double[]> vectors = new ArrayList<double[]>(texts.size());
        for (String text : texts) {
            vectors.add(pseudoVector(text));
        }
        return vectors;
    }

    @Override
    public String chat(List<Message> messages) {
        capturedCalls.add(messages == null ? null : new ArrayList<Message>(messages));
        if (chatDelayMs > 0) {
            try {
                Thread.sleep(chatDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (chatThrows != null) {
            if (chatThrows instanceof RuntimeException) {
                throw (RuntimeException) chatThrows;
            }
            throw new RuntimeException(chatThrows);
        }
        return chatResponse;
    }

    /**
     * 同一非空白文本恒得同一向量；首维编码文本 hash，其余填固定值，便于断言顺序。
     *
     * <p>空白与 {@code null} 文本返回**零向量**，与 {@link ZhipuLlmClient} 的真实行为一致
     * （真实客户端对空白位置也填零向量）。零向量与任何向量的余弦相似度都是 0，
     * 因此测试中空白文档同样不会被检索命中。
     */
    static double[] pseudoVector(String text) {
        double[] vector = new double[DIM];
        if (isBlank(text)) {
            return vector;
        }
        for (int i = 0; i < DIM; i++) {
            vector[i] = 0.1d;
        }
        vector[0] = text.hashCode();
        return vector;
    }

    /** 与 {@link ZhipuLlmClient#isBlank(String)} 同一判定：{@code null}、空串、纯空白。 */
    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }
}
