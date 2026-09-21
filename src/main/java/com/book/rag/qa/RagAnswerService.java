package com.book.rag.qa;

import com.book.rag.config.RagProperties;
import com.book.rag.llm.LlmClient;
import com.book.rag.llm.Message;
import com.book.rag.model.RagAnswer;
import com.book.rag.model.RagDocument;
import com.book.rag.model.Reference;
import com.book.rag.model.RetrievedDoc;
import com.book.rag.vector.CosineSimilarity;
import com.book.rag.vector.VectorStore;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 问答编排（spec §5.2）：检索 → 组装上下文 → 生成 → 交付，失败一律降级（spec §5.3）。
 *
 * <h3>流程</h3>
 * <ol>
 *   <li>{@code vectorStore.loadAll()} —— 空库返回"知识库未构建"（{@code degraded=false}，
 *       属正常状态而非故障），且<b>不消耗任何 API 调用</b>；</li>
 *   <li>用**当前问题原文**调 embedding（spec §5.2 明确不做 query 改写）；</li>
 *   <li>遍历全部文档算余弦相似度 → 按得分降序 → 取 {@code topK}；</li>
 *   <li>由传入的 {@link ContextBuilder} 组装 system + 检索片段 + 最近 {@code historyMax} 轮历史
 *       + 当前问题；</li>
 *   <li>{@code llmClient.chat(messages)}；</li>
 *   <li>成功 → {@code degraded=false}；</li>
 *   <li><b>生成失败</b> → 仍交付检索结果，{@code degraded=true}；</li>
 *   <li><b>检索失败</b> → 空引用 + 不可用提示，{@code degraded=true}。</li>
 * </ol>
 *
 * <h3>降级语义</h3>
 * {@code degraded == true} 表示<b>答案不是由大模型生成的</b>（生成失败或检索失败）；
 * 知识库为空是正常状态提示，{@code degraded=false}。详见 {@link RagAnswer}。
 *
 * <h3>为什么本类不吞掉"库为空"以外的所有异常</h3>
 * RAG 的任何失败都不得拖垮主系统（spec §9.1），因此 {@code loadAll} / {@code embed} /
 * {@code chat} 三处外部调用全部就地捕获并转成用户可读提示，本方法<b>不向上抛异常</b>。
 *
 * <p>无状态（依赖均为只读引用）；{@code @Component} 供 Task 5 装配，
 * 同时保留 {@code setter} 注入以便单元测试直接 {@code new}。
 */
@Component
public class RagAnswerService {

    private static final Log log = LogFactory.getLog(RagAnswerService.class);

    /** 知识库为空：正常状态提示，{@code degraded=false}。 */
    public static final String MSG_EMPTY_KNOWLEDGE_BASE = "知识库未构建，请联系管理员";
    /** 生成失败：检索结果另行通过 references 交付。 */
    public static final String MSG_GENERATION_FAILED = "生成失败，以下是检索到的相关结果：";
    /** 检索不可用（embedding 调用失败或向量库读取失败）。 */
    public static final String MSG_RETRIEVAL_UNAVAILABLE = "检索服务暂不可用，请稍后重试";
    /** 空问题：用户没输入，不该浪费一次 API 调用。 */
    public static final String MSG_EMPTY_QUESTION = "请输入要查询的问题";

    private static final String ROLE_SYSTEM = "system";
    private static final String ROLE_USER = "user";
    private static final String ROLE_ASSISTANT = "assistant";

    /** 检索片段的引导语，与 spec §5.2 第 4 步的"检索片段"对应。 */
    private static final String CONTEXT_HEADER = "以下是检索到的相关片段，请据此回答：";

    /** 日志里原因摘要的长度上限（与 {@code IndexService.MAX_ERROR_LENGTH} 同一取值）。 */
    private static final int MAX_ERROR_LENGTH = 300;

    /**
     * 未显式传入 ContextBuilder 时的兜底视角。
     * 刻意取<b>读者端</b>：万一装配漏传，失败方向是"少给权限"而不是"多给权限"。
     */
    private final ContextBuilder defaultContextBuilder = new ReaderContextBuilder();

    private VectorStore vectorStore;
    private LlmClient llmClient;
    private RagProperties ragProperties;

    /** Spring 注入三件套；测试里也可直接 {@code new} 后手动设置（与 {@code IndexService} 同构）。 */
    @Autowired
    public void setVectorStore(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    @Autowired
    public void setLlmClient(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    @Autowired
    public void setRagProperties(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    /**
     * 回答一个问题。
     *
     * @param question 当前问题（送 embedding 的是原文，不做改写）
     * @param history  已发生的历史对话（user/assistant 交替）；截断至最近
     *                 {@code rag.chat.history.max} 轮。其中的 system 消息会被丢弃 ——
     *                 端侧视角只能由 {@code builder} 决定，不能被历史改写
     * @param builder  端侧上下文构建器（{@link AdminContextBuilder} / {@link ReaderContextBuilder}）
     * @return 永不返回 {@code null}，也永不抛异常
     */
    public RagAnswer answer(String question, List<Message> history, ContextBuilder builder) {
        ContextBuilder effective = builder == null ? defaultContextBuilder : builder;

        if (question == null || question.trim().isEmpty()) {
            return new RagAnswer(MSG_EMPTY_QUESTION, new ArrayList<Reference>(), false);
        }

        List<RagDocument> all;
        try {
            all = vectorStore == null ? null : vectorStore.loadAll();
        } catch (Exception e) {
            // 库不可用与库为空是两回事：前者是故障（降级），后者是正常状态
            log.warn("读取向量库失败，按检索不可用降级：" + summary(e));
            return degraded(MSG_RETRIEVAL_UNAVAILABLE);
        }
        if (all == null || all.isEmpty()) {
            return new RagAnswer(MSG_EMPTY_KNOWLEDGE_BASE, new ArrayList<Reference>(), false);
        }

        List<RetrievedDoc> hits;
        try {
            hits = retrieve(question, all);
        } catch (Exception e) {
            log.warn("检索失败，按检索不可用降级：" + summary(e));
            return degraded(MSG_RETRIEVAL_UNAVAILABLE);
        }

        List<Reference> references = effective.buildReferences(hits);

        String generated;
        try {
            generated = llmClient.chat(
                    buildMessages(effective.systemPrompt(), effective.buildContext(hits), history, question));
        } catch (Exception e) {
            log.warn("生成失败，降级返回检索结果（" + references.size() + " 条）：" + summary(e));
            return new RagAnswer(MSG_GENERATION_FAILED, references, true);
        }
        if (isBlank(generated)) {
            // 空回答等于没生成：宁可降级交付检索结果，也不把空字符串当答案返回
            log.warn("生成返回空内容，按生成失败降级");
            return new RagAnswer(MSG_GENERATION_FAILED, references, true);
        }
        return new RagAnswer(generated.trim(), references, false);
    }

    // ---------------- 检索 ----------------

    private List<RetrievedDoc> retrieve(String question, List<RagDocument> all) {
        int topK = ragProperties == null ? 0 : ragProperties.getTopK();
        if (topK <= 0) {
            // 误配置时宁可不给片段，也不返回全库 —— 后者会把提示词撑爆
            log.warn("rag.retrieval.topk=" + topK + " 不是正数，本次不返回任何检索片段");
            return new ArrayList<RetrievedDoc>();
        }

        List<double[]> vectors = llmClient.embed(Collections.singletonList(question));
        if (vectors == null || vectors.isEmpty() || vectors.get(0) == null) {
            throw new IllegalStateException("embed 未返回查询向量");
        }
        double[] query = vectors.get(0);

        List<Scored> scored = new ArrayList<Scored>();
        int skipped = 0;
        for (RagDocument doc : all) {
            if (doc == null || doc.getDocId() == null) {
                continue;
            }
            double[] embedding = doc.getEmbedding();
            if (embedding == null || embedding.length != query.length) {
                // 多半是换过 embedding 模型留下的旧维度向量：跳过这一篇，
                // 而不是让 CosineSimilarity 抛异常、把整次提问打成"检索不可用"
                skipped++;
                continue;
            }
            scored.add(new Scored(doc, CosineSimilarity.cosine(query, embedding)));
        }
        if (skipped > 0) {
            log.warn("有 " + skipped + " 篇文档的向量维度与查询向量不符，本次检索跳过（建议重建知识库）");
        }

        // Collections.sort 是稳定排序：得分相同时保持 loadAll 给出的原始顺序，结果可复现
        Collections.sort(scored, new Comparator<Scored>() {
            public int compare(Scored a, Scored b) {
                return Double.compare(b.score, a.score);
            }
        });

        int limit = Math.min(topK, scored.size());
        List<RetrievedDoc> hits = new ArrayList<RetrievedDoc>(limit);
        for (int i = 0; i < limit; i++) {
            Scored item = scored.get(i);
            hits.add(new RetrievedDoc(item.doc, item.score));
        }
        return hits;
    }

    // ---------------- 提示词组装 ----------------

    private List<Message> buildMessages(String systemPrompt, String context,
                                        List<Message> history, String question) {
        List<Message> messages = new ArrayList<Message>();
        messages.add(new Message(ROLE_SYSTEM, systemPrompt));
        for (Message message : recentHistory(history)) {
            messages.add(message);
        }
        if (!isBlank(context)) {
            messages.add(new Message(ROLE_USER, CONTEXT_HEADER + "\n" + context));
        }
        messages.add(new Message(ROLE_USER, question));
        return messages;
    }

    /**
     * 取<b>最近</b> {@code historyMax} 轮（不是最早 N 轮）。
     *
     * <p>先过滤掉非 user/assistant 的消息再计数：历史里混进来的 system 消息
     * （例如从前端伪造的）既不能挤掉真实轮次，也不能改变端侧视角 ——
     * 首条 system 永远来自 {@link ContextBuilder#systemPrompt()}。
     */
    private List<Message> recentHistory(List<Message> history) {
        List<Message> recent = new ArrayList<Message>();
        if (history == null || history.isEmpty()) {
            return recent;
        }
        int max = ragProperties == null ? 0 : ragProperties.getHistoryMax();
        if (max <= 0) {
            return recent;
        }

        List<Message> rounds = new ArrayList<Message>();
        for (Message message : history) {
            if (message == null || isBlank(message.getContent())) {
                continue;
            }
            String role = message.getRole();
            if (ROLE_USER.equals(role) || ROLE_ASSISTANT.equals(role)) {
                rounds.add(message);
            }
        }

        int from = Math.max(0, rounds.size() - max * 2);
        for (int i = from; i < rounds.size(); i++) {
            recent.add(rounds.get(i));
        }
        return recent;
    }

    // ---------------- 工具 ----------------

    private static RagAnswer degraded(String message) {
        return new RagAnswer(message, new ArrayList<Reference>(), true);
    }

    /**
     * 单行、限长的原因摘要（异常 message 可能很长或含换行）。
     * 日志只记摘要，<b>绝不记 API Key</b>。
     *
     * <p>折叠空白之外还必须截断：一条 SQL 异常会把整条多行语句与驱动前言带进 message，
     * 只折叠空白照样能刷掉整屏日志。上限与 {@code IndexService} 取同一个值。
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

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    /** 文档 + 相似度，排序用；只为 collect 阶段服务，不对外暴露。 */
    private static final class Scored {

        private final RagDocument doc;
        private final double score;

        private Scored(RagDocument doc, double score) {
            this.doc = doc;
            this.score = score;
        }
    }
}
