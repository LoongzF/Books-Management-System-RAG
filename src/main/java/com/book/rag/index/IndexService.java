package com.book.rag.index;

import com.book.domain.Book;
import com.book.rag.config.RagProperties;
import com.book.rag.llm.LlmClient;
import com.book.rag.model.RagDocument;
import com.book.rag.vector.VectorStore;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 索引构建与增量重建（spec §5.1）。
 *
 * <h3>流程</h3>
 * <ol>
 *   <li>读全部图书与分类，交 {@link DocumentBuilder} 切块（{@code content} / {@code payload} 已分离）；</li>
 *   <li>载入现有索引，建 {@code docId → contentHash} 映射；</li>
 *   <li>逐条比对：hash 相同 <b>且</b> 维度/模型与当前配置一致 → {@code unchanged}，<b>不调 API</b>；
 *       否则需重新向量化；</li>
 *   <li>把需向量化的文档分批（每批 ≤ {@value #EMBED_BATCH_SIZE} 条，智谱单次上限）调
 *       {@link LlmClient#embed(List)}；同一批的文档共享 hash、模型与维度，因此<b>合并为一次 upsert</b>，
 *       省下 N-1 次数据库往返；</li>
 *   <li>删除源已不存在的 docId；</li>
 *   <li>返回 {@link IndexStats}。</li>
 * </ol>
 *
 * <h3>为什么第 3 步还要比维度与模型</h3>
 * 改了 {@code rag.embedding.dim} 或换了 embedding 模型后，正文一个字都没变 ——
 * 只看 hash 会认为"无需重建"，于是库里留着旧维度的向量，检索时要么报错、要么静默错位。
 * 这正是 spec §4.2③「model + dim 落库」要防的事。换模型时（{@code rag.embedding.model}）
 * 维度可能恰好相同，所以两个字段都要比。
 *
 * <h3>异常处理</h3>
 * {@link #rebuildAll()} 与 {@link #rebuildIfNeeded()} <b>绝不向上抛异常</b>：
 * 记入 {@link IndexStatus#getLastError()} 并返回。API Key 未配、大模型不可用、网络不通，
 * 应用都必须照常启动 —— RAG 是附加模块，不得成为启动的单点故障。
 *
 * <p><b>未启用不等于失败</b>：{@code rag.enabled=false} 或未配置 API Key 时，
 * {@link #rebuildAll()} 返回 {@link IndexStats#isDisabled()} 为 true 的零计数统计
 * （{@link IndexStats#isFailed()} 为 false、不写 {@code lastError}），
 * 管理端据此提示"未启用"而不是"失败但没原因"。
 *
 * <p>本类不在构造时读取任何配置：{@code rag.enabled} 是每次调用时现读的，
 * 这样测试与运维都能在运行中改配置并立即生效。
 *
 * <p>日志只输出文档数、篇数与异常摘要，<b>绝不输出 API Key</b>。
 */
@Component
public class IndexService {

    private static final Log log = LogFactory.getLog(IndexService.class);

    /** 智谱 embeddings 接口单次请求上限。 */
    static final int EMBED_BATCH_SIZE = 64;

    /** lastError 存进状态对象后会经 JSON 返回页面，限制长度避免刷屏。 */
    private static final int MAX_ERROR_LENGTH = 300;

    private static final String SELECT_ALL_BOOKS_SQL = "SELECT * FROM book_info";
    private static final String SELECT_ALL_CLASSES_SQL = "SELECT class_id, class_name FROM class_info";
    private static final String TIMESTAMP_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private JdbcTemplate jdbcTemplate;
    private VectorStore vectorStore;
    private LlmClient llmClient;
    private RagProperties ragProperties;
    private DocumentBuilder documentBuilder = new DocumentBuilder();

    private volatile IndexStatus status = new IndexStatus();

    /** Spring 注入三件套；测试里也可直接 {@code new} 后手动设置。 */
    @Autowired
    public void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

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

    @Autowired(required = false)
    public void setDocumentBuilder(DocumentBuilder documentBuilder) {
        if (documentBuilder != null) {
            this.documentBuilder = documentBuilder;
        }
    }

    // ---------------- 对外入口 ----------------

    /**
     * 全量比对 + 增量重建。无变化时也返回全 {@code unchanged} 的统计（不改库、不调 API）。
     *
     * <p>三种结果互斥：<b>未启用</b> → {@link IndexStats#isDisabled()} 为 true、零计数、
     * 不写 {@code lastError}；<b>正常</b> → 四个计数描述本次增量；<b>失败</b> → 不向上抛，
     * 转为 {@link IndexStats#isFailed()} 且 {@link IndexStatus#getLastError()} 非空。
     * {@code failed} 与 {@code disabled} 永不同时为 true。
     */
    public IndexStats rebuildAll() {
        if (!isEnabled()) {
            // 未启用是正常配置而非错误：用 disabled 区别于 failed，故不写 lastError
            log.info("RAG 未启用（rag.enabled=false 或未配置 API Key），跳过索引重建");
            return IndexStats.disabled();
        }
        try {
            IndexStats stats = doRebuild();
            recordSuccess(stats);
            return stats;
        } catch (Exception e) {
            return fail(e);
        }
    }

    /**
     * 启动路径专用：无变化时返回 {@code null}，避免每次启动都白跑一趟写库；有变化时等同
     * {@link #rebuildAll()}。
     *
     * <p>未启用时也返回 {@code null}（属于正常配置，不记 {@code lastError}）；
     * 失败时返回 {@code null} 并把原因记入 {@link IndexStatus#getLastError()}，
     * 启动线程据此只记日志、不中断启动。
     */
    public IndexStats rebuildIfNeeded() {
        IndexStats stats = rebuildAll();
        if (stats.isFailed() || stats.isDisabled() || !stats.hasChanges()) {
            return null;
        }
        return stats;
    }

    /**
     * 当前状态。{@code docCount} 实时取自向量表，读不到时保留上次已知值。
     * 返回的是副本 —— 调用方（页面/接口）拿到的对象不能反过来改到内部状态。
     */
    public IndexStatus getStatus() {
        return snapshot();
    }

    private synchronized IndexStatus snapshot() {
        status.setDocCount(safeCount());
        return new IndexStatus(status.getDocCount(), status.getLastUpdated(), status.getLastError());
    }

    // ---------------- 语料读取 ----------------

    /**
     * 读出全部语料并切块：14 本图书 + 22 个分类。图书的分类号会用 {@code class_info}
     * 的中文名渲染，便于按主题检索。
     *
     * <p>包级可见（非 private）：单元测试可通过覆写它注入固定语料，
     * 从而精确构造"某篇改了/删了"的增量场景，而不依赖真实库的数据。
     */
    protected List<RagDocument> loadCorpus() {
        List<ClassInfo> classes = loadClasses();

        Map<Integer, String> classNames = new HashMap<Integer, String>();
        for (ClassInfo info : classes) {
            classNames.put(Integer.valueOf(info.getClassId()), info.getClassName());
        }

        List<RagDocument> corpus = new ArrayList<RagDocument>();
        corpus.addAll(documentBuilder.buildBooks(loadBooks(), classNames));
        corpus.addAll(documentBuilder.buildClasses(classes));
        return corpus;
    }

    private List<Book> loadBooks() {
        final List<Book> books = new ArrayList<Book>();
        jdbcTemplate.query(SELECT_ALL_BOOKS_SQL, new RowCallbackHandler() {
            public void processRow(ResultSet rs) throws SQLException {
                Book book = new Book();
                book.setBookId(rs.getLong("book_id"));
                book.setName(rs.getString("name"));
                book.setAuthor(rs.getString("author"));
                book.setPublish(rs.getString("publish"));
                book.setIsbn(rs.getString("isbn"));
                book.setIntroduction(rs.getString("introduction"));
                book.setLanguage(rs.getString("language"));
                book.setPrice(rs.getBigDecimal("price"));
                book.setPubdate(rs.getDate("pubdate"));
                book.setClassId(rs.getInt("class_id"));
                book.setPressmark(rs.getInt("pressmark"));
                book.setState(rs.getInt("state"));
                books.add(book);
            }
        });
        return books;
    }

    private List<ClassInfo> loadClasses() {
        final List<ClassInfo> classes = new ArrayList<ClassInfo>();
        jdbcTemplate.query(SELECT_ALL_CLASSES_SQL, new RowCallbackHandler() {
            public void processRow(ResultSet rs) throws SQLException {
                classes.add(new ClassInfo(rs.getInt("class_id"), rs.getString("class_name")));
            }
        });
        return classes;
    }

    // ---------------- 增量重建 ----------------

    private IndexStats doRebuild() {
        int dim = ragProperties.getEmbeddingDim();
        String model = ragProperties.getEmbeddingModel();

        List<RagDocument> corpus = loadCorpus();
        Map<String, RagDocument> existing = indexExistingById();
        Set<String> corpusIds = new HashSet<String>();

        for (RagDocument doc : corpus) {
            corpusIds.add(doc.getDocId());
        }

        List<RagDocument> needEmbedding = new ArrayList<RagDocument>();
        int unchanged = 0;
        for (RagDocument doc : corpus) {
            RagDocument current = existing.get(doc.getDocId());
            if (current == null) {
                needEmbedding.add(doc);
            } else if (isUpToDate(current, doc, dim, model)) {
                unchanged++;
            } else {
                needEmbedding.add(doc);
            }
        }

        int deleted = 0;
        for (String docId : existing.keySet()) {
            if (!corpusIds.contains(docId)) {
                vectorStore.delete(docId);
                deleted++;
            }
        }

        if (needEmbedding.isEmpty()) {
            log.info("索引无需更新：语料 " + corpus.size() + " 篇全部未变（不消耗 API 调用）");
            return new IndexStats(0, 0, deleted, unchanged);
        }

        Date now = new Date();
        for (int start = 0; start < needEmbedding.size(); start += EMBED_BATCH_SIZE) {
            int end = Math.min(start + EMBED_BATCH_SIZE, needEmbedding.size());
            writeBatch(needEmbedding.subList(start, end), dim, model, now);
        }

        // 走到这里说明每批都成功写入；新增与更新的划分按"存量里有没有这个 docId"
        int inserted = countNew(corpus, existing);
        IndexStats stats = new IndexStats(inserted, needEmbedding.size() - inserted, deleted, unchanged);
        log.info("索引重建完成：" + stats);
        return stats;
    }

    /**
     * 对一批文档调一次 embedding，并按位置 zip 回文档后逐条 upsert。
     * 任一条不合法就抛异常，让整次重建失败 —— 绝不写入可能错位的向量。
     */
    private void writeBatch(List<RagDocument> batch, int dim, String model, Date now) {
        List<String> texts = new ArrayList<String>(batch.size());
        for (RagDocument doc : batch) {
            texts.add(doc.getContent());
        }

        List<double[]> vectors = llmClient.embed(texts);
        if (vectors == null || vectors.size() != batch.size()) {
            // 1:1 契约被破坏：宁可整批失败，也绝不能按位置错配 —— 那会让每篇文档拿到别人的向量，
            // 检索结果全错且毫无症状。
            throw new IllegalStateException("embed 返回 " + (vectors == null ? "null" : vectors.size())
                    + " 条向量，与请求的 " + batch.size() + " 条不一致，拒绝写入以免向量错位");
        }

        for (int i = 0; i < batch.size(); i++) {
            RagDocument doc = batch.get(i);
            double[] vector = vectors.get(i);
            if (vector == null || vector.length != dim) {
                throw new IllegalStateException("docId=" + doc.getDocId() + " 的向量长度为 "
                        + (vector == null ? "null" : String.valueOf(vector.length))
                        + "，与配置维度 " + dim + " 不符");
            }
            doc.setEmbedding(vector);
            doc.setDim(dim);
            doc.setModel(model);
            doc.setUpdatedAt(now);
            vectorStore.upsert(doc);
        }
    }

    /** 存量中不存在的（=本次新增）篇数。 */
    private static int countNew(List<RagDocument> corpus, Map<String, RagDocument> existing) {
        int count = 0;
        for (RagDocument doc : corpus) {
            if (!existing.containsKey(doc.getDocId())) {
                count++;
            }
        }
        return count;
    }

    /**
     * 存量那篇是否可以原样留用：正文字段一字未变、维度与模型与当前配置一致。
     * 任一条不满足就必须重新向量化。
     */
    private static boolean isUpToDate(RagDocument current, RagDocument fresh, int dim, String model) {
        if (current.getContentHash() == null
                || !current.getContentHash().equals(fresh.getContentHash())) {
            return false;
        }
        if (current.getDim() != dim) {
            return false;
        }
        return model != null && model.equals(current.getModel());
    }

    private Map<String, RagDocument> indexExistingById() {
        Map<String, RagDocument> byId = new HashMap<String, RagDocument>();
        List<RagDocument> existing = vectorStore.loadAll();
        if (existing == null) {
            return byId;
        }
        for (RagDocument doc : existing) {
            if (doc != null && doc.getDocId() != null) {
                byId.put(doc.getDocId(), doc);
            }
        }
        return byId;
    }

    // ---------------- 启用开关与状态记录 ----------------

    private boolean isEnabled() {
        return ragProperties != null && ragProperties.isEnabled();
    }

    private static IndexStats failed() {
        IndexStats stats = new IndexStats();
        stats.setFailed(true);
        return stats;
    }

    private synchronized void recordSuccess(IndexStats stats) {
        status.setLastError(null);
        if (stats.hasChanges()) {
            status.setLastUpdated(now());
        }
        status.setDocCount(safeCount());
    }

    /** 异常一律吞掉，只记日志与状态 —— RAG 不得成为启动的单点故障。 */
    private synchronized IndexStats fail(Throwable e) {
        String reason = summary(e);
        status.setLastError(reason);
        status.setDocCount(safeCount());
        log.warn("索引重建失败（不影响主系统功能）：" + reason);
        return failed();
    }

    private int safeCount() {
        try {
            return vectorStore.count();
        } catch (Exception e) {
            log.warn("读取索引文档数失败：" + summary(e));
            return status.getDocCount();
        }
    }

    private static String now() {
        return new SimpleDateFormat(TIMESTAMP_PATTERN, Locale.US).format(new Date());
    }

    /** 单行、限长的原因摘要（异常 message 可能很长或含换行）。 */
    private static String summary(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        String text = "重建索引失败：" + message.replaceAll("\\s+", " ").trim();
        if (text.length() > MAX_ERROR_LENGTH) {
            return text.substring(0, MAX_ERROR_LENGTH) + "...";
        }
        return text;
    }
}
