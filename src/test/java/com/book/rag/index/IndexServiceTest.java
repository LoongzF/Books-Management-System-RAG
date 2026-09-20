package com.book.rag.index;

import com.book.domain.Book;
import com.book.rag.config.RagProperties;
import com.book.rag.llm.FakeLlmClient;
import com.book.rag.llm.LlmClient;
import com.book.rag.llm.Message;
import com.book.rag.model.RagDocument;
import com.book.rag.vector.InMemoryVectorStore;
import com.book.rag.vector.JdbcVectorStore;
import com.book.rag.vector.VectorStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link IndexService} 的测试。
 *
 * <p><b>绝大多数用例不碰数据库</b>：依赖用 {@link InMemoryVectorStore} + {@link FakeLlmClient}
 * 替换，语料用 {@link FixedCorpusIndexService} 注入 —— 因此"哪些文档需要重新向量化"
 * 这类核心逻辑可以精确构造，不受真实库数据变动影响。
 *
 * <p>唯一写真实 MySQL 的用例是 {@link #真实MySQL写入与读取往返一致()}，
 * 它用 {@code t3-<纳秒>-} 前缀隔离数据并在 finally 里删除，既不污染真实索引，
 * 也不会与同样在写 {@code rag_document} 的 {@code JdbcVectorStoreTest} 互相干扰。
 *
 * <p>类级 {@code singleThreaded = true}：surefire 配置了 {@code parallel=methods}，
 * 类内方法串行执行，避免共享的真实表被并发读写。
 *
 * <p>所有断言只用方法内局部变量；类级 static 字段仅在 {@code @BeforeClass} 中初始化一次后只读。
 */
@Test(singleThreaded = true)
public class IndexServiceTest {

    private static ClassPathXmlApplicationContext context;
    private static JdbcTemplate jdbcTemplate;
    private static JdbcVectorStore jdbcStore;

    @BeforeClass
    public static void setUpClass() {
        context = new ClassPathXmlApplicationContext("book-context.xml");
        jdbcTemplate = (JdbcTemplate) context.getBean("jdbcTemplate");
        jdbcStore = new JdbcVectorStore();
        jdbcStore.setJdbcTemplate(jdbcTemplate);
    }

    @AfterClass(alwaysRun = true)
    public static void tearDownClass() {
        if (context != null) {
            context.close();
        }
    }

    // ---------------- 语料切块（读真实库，不写） ----------------

    @Test
    public void 真实语料被切成图书与分类两类且数量与源表一致() {
        IndexService service = service(new InMemoryVectorStore(), new FakeLlmClient());

        List<RagDocument> corpus = service.loadCorpus();

        int bookRows = countOf("SELECT COUNT(*) FROM book_info");
        int classRows = countOf("SELECT COUNT(*) FROM class_info");
        Assert.assertEquals(corpus.size(), bookRows + classRows,
                "语料应等于两表之和：book=" + bookRows + ", class=" + classRows);

        int books = 0;
        int classes = 0;
        List<String> ids = new ArrayList<String>();
        for (RagDocument doc : corpus) {
            ids.add(doc.getDocId());
            if ("book".equals(doc.getDocType())) {
                books++;
                Assert.assertTrue(doc.getDocId().startsWith("book:"));
                Assert.assertTrue(doc.getContent().contains("《"),
                        "图书正文应含书名，实际：" + doc.getContent());
                Assert.assertTrue(doc.getContent().contains(doc.getTitle()),
                        "正文应含标题 " + doc.getTitle());
            } else if ("class".equals(doc.getDocType())) {
                classes++;
                Assert.assertTrue(doc.getDocId().startsWith("class:"));
            } else {
                Assert.fail("未知 docType：" + doc.getDocType());
            }
            Assert.assertFalse(doc.getContent().contains("null"),
                    "null 字段不得以字面量进入正文：" + doc.getContent());
            Assert.assertFalse(doc.getContent().contains("state"), "正文不含 state");
        }
        Assert.assertEquals(books, bookRows);
        Assert.assertEquals(classes, classRows);
        Assert.assertEquals(new java.util.HashSet<String>(ids).size(), ids.size(), "docId 不得重复");
    }

    /**
     * Task 3 Step 7：<b>对真实语料</b>验证增量重建不重复调 API。
     *
     * <p>断言的是"第二次 embed 调用次数不增"，比数字符 API 请求次数更强 ——
     * 它直接证明了跳过发生在调用之前，而不是"调了但结果一样"。
     * 由于用的全是替身，本用例不写库、不触网。
     */
    @Test
    public void 真实语料第二次重建零API调用() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        CountingLlmClient spy = new CountingLlmClient();
        IndexService service = service(store, spy);

        IndexStats first = service.rebuildAll();
        int corpusSize = service.loadCorpus().size();
        Assert.assertEquals(first.getInserted(), corpusSize, "首轮应把全部语料写入");
        Assert.assertEquals(first.getUpdated(), 0);
        Assert.assertEquals(first.getDeleted(), 0);
        Assert.assertEquals(first.getUnchanged(), 0);
        Assert.assertEquals(store.count(), corpusSize);
        int batchesAfterFirst = spy.batchCount();
        int textsAfterFirst = spy.textCount();
        Assert.assertTrue(batchesAfterFirst >= 1, "首轮必须至少调一次 embed");

        IndexStats second = service.rebuildAll();

        Assert.assertEquals(second.getUnchanged(), corpusSize, "第二轮应全部跳过");
        Assert.assertEquals(second.getInserted(), 0);
        Assert.assertEquals(second.getUpdated(), 0);
        Assert.assertEquals(second.getDeleted(), 0);
        Assert.assertFalse(second.hasChanges());
        Assert.assertEquals(spy.batchCount(), batchesAfterFirst, "第二轮不得新增 embed 调用");
        Assert.assertEquals(spy.textCount(), textsAfterFirst, "第二轮不得新增被向量化的文本");
        Assert.assertEquals(store.count(), corpusSize, "文档数不变");
    }

    @Test
    public void 真实语料按每批64条发送() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        CountingLlmClient spy = new CountingLlmClient();
        IndexService service = service(store, spy);

        service.rebuildAll();

        int corpusSize = store.count();
        int expectedBatches = (corpusSize + IndexService.EMBED_BATCH_SIZE - 1)
                / IndexService.EMBED_BATCH_SIZE;
        Assert.assertEquals(spy.batchCount(), expectedBatches,
                "语料 " + corpusSize + " 篇，每批上限 " + IndexService.EMBED_BATCH_SIZE);
        Assert.assertEquals(spy.textCount(), corpusSize);
    }

    // ---------------- 全量构建与增量比对（纯内存） ----------------

    @Test
    public void 全量构建写入全部文档并填充向量与维度() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(3);
        IndexService service = fixedCorpusService(corpus, store, fake);

        IndexStats stats = service.rebuildAll();

        Assert.assertEquals(stats.getInserted(), 3);
        Assert.assertEquals(stats.getUpdated(), 0);
        Assert.assertEquals(stats.getDeleted(), 0);
        Assert.assertEquals(stats.getUnchanged(), 0);
        Assert.assertTrue(stats.hasChanges());
        Assert.assertEquals(store.count(), 3);

        for (RagDocument doc : corpus) {
            RagDocument saved = store.findByDocId(doc.getDocId());
            Assert.assertNotNull(saved, doc.getDocId() + " 应已入库");
            Assert.assertEquals(saved.getEmbedding().length, 1024, "向量维度应为配置值");
            Assert.assertEquals(saved.getDim(), 1024);
            Assert.assertEquals(saved.getModel(), "embedding-3");
            Assert.assertNotNull(saved.getUpdatedAt(), "写入时间应由 IndexService 填充");
            Assert.assertNotNull(saved.getContentHash());
            Assert.assertEquals(saved.getContent(), doc.getContent());
        }
    }

    @Test
    public void 再次重建全部unchanged且不再调embed() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        IndexService service = fixedCorpusService(syntheticBooks(3), store, fake);

        service.rebuildAll();
        int embedCallsAfterFirst = fake.getCapturedEmbedInputs().size();

        IndexStats second = service.rebuildAll();

        Assert.assertEquals(second.getUnchanged(), 3, "语料没变，应全部跳过");
        Assert.assertEquals(second.getInserted(), 0);
        Assert.assertEquals(second.getUpdated(), 0);
        Assert.assertEquals(second.getDeleted(), 0);
        Assert.assertFalse(second.hasChanges(), "无变化时 hasChanges 应为 false");
        Assert.assertEquals(fake.getCapturedEmbedInputs().size(), embedCallsAfterFirst,
                "第二次重建不得再调用 embed（增量重建的核心价值）");
    }

    @Test
    public void 内容变化时只重算变化的那一篇() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(3);
        IndexService service = fixedCorpusService(corpus, store, fake);
        service.rebuildAll();
        fake.reset();

        RagDocument changed = book("简介已被彻底改写");
        corpus.set(0, changed);

        IndexStats stats = service.rebuildAll();

        Assert.assertEquals(stats.getUpdated(), 1, "只有改动的那一篇需要重算");
        Assert.assertEquals(stats.getUnchanged(), 2);
        Assert.assertEquals(stats.getInserted(), 0);
        Assert.assertEquals(fake.getCapturedEmbedInputs().size(), 1, "应恰好一批");
        Assert.assertEquals(fake.getCapturedEmbedInputs().get(0).size(), 1, "该批只含 1 条");
        Assert.assertEquals(fake.getCapturedEmbedInputs().get(0).get(0), changed.getContent());
        Assert.assertEquals(store.findByDocId(changed.getDocId()).getContent(), changed.getContent());
        Assert.assertEquals(store.count(), 3, "更新不应新增行");
    }

    @Test
    public void 源中已删除的文档被清理_删空时索引清空() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(3);
        IndexService service = fixedCorpusService(corpus, store, fake);
        service.rebuildAll();
        fake.reset();

        String removedId = corpus.remove(2).getDocId();
        IndexStats stats = service.rebuildAll();

        Assert.assertEquals(stats.getDeleted(), 1);
        Assert.assertEquals(stats.getUnchanged(), 2);
        Assert.assertNull(store.findByDocId(removedId), "源已不存在的文档必须从索引里删掉");
        Assert.assertEquals(store.count(), 2);
        Assert.assertTrue(fake.getCapturedEmbedInputs().isEmpty(), "删除不需要调 embed");

        corpus.clear();
        IndexStats emptied = service.rebuildAll();

        Assert.assertEquals(emptied.getDeleted(), 2, "语料为空时索引应被清空");
        Assert.assertEquals(store.count(), 0);
        Assert.assertTrue(fake.getCapturedEmbedInputs().isEmpty());
    }

    @Test
    public void 维度不匹配的存量索引会被重建() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(1);
        IndexService service = fixedCorpusService(corpus, store, fake);
        service.rebuildAll();

        // 模拟"改了 rag.embedding.dim"后的残留：正文没变，但向量维度与当前配置不符
        RagDocument stale = store.findByDocId(corpus.get(0).getDocId());
        stale.setDim(8);
        stale.setEmbedding(new double[8]);

        IndexStats stats = service.rebuildAll();

        Assert.assertEquals(stats.getUpdated(), 1, "维度不符必须重建，否则会静默返回错误检索结果");
        Assert.assertEquals(stats.getUnchanged(), 0);
        Assert.assertEquals(store.findByDocId(corpus.get(0).getDocId()).getDim(), 1024);
    }

    @Test
    public void 换模型后存量索引会被重建() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(1);
        IndexService service = fixedCorpusService(corpus, store, fake);
        service.rebuildAll();

        store.findByDocId(corpus.get(0).getDocId()).setModel("embedding-2");

        IndexStats stats = service.rebuildAll();

        Assert.assertEquals(stats.getUpdated(), 1);
        Assert.assertEquals(store.findByDocId(corpus.get(0).getDocId()).getModel(), "embedding-3");
    }

    // ---------------- 批量边界 ----------------

    @Test
    public void 每批不超过64条_64与65条分别一批与两批() {
        FakeLlmClient fake64 = new FakeLlmClient();
        fixedCorpusService(syntheticBooks(64), new InMemoryVectorStore(), fake64).rebuildAll();
        Assert.assertEquals(fake64.getCapturedEmbedInputs().size(), 1, "恰好 64 条应只需一批");
        Assert.assertEquals(fake64.getCapturedEmbedInputs().get(0).size(), 64);

        FakeLlmClient fake65 = new FakeLlmClient();
        List<RagDocument> corpus65 = syntheticBooks(65);
        fixedCorpusService(corpus65, new InMemoryVectorStore(), fake65).rebuildAll();

        List<List<String>> batches = fake65.getCapturedEmbedInputs();
        Assert.assertEquals(batches.size(), 2, "65 条应分两批（智谱单次上限 64）");
        Assert.assertEquals(batches.get(0).size(), 64);
        Assert.assertEquals(batches.get(1).size(), 1);
        Assert.assertEquals(batches.get(0).get(0), corpus65.get(0).getContent(), "批次顺序不得错位");
        Assert.assertEquals(batches.get(1).get(0), corpus65.get(64).getContent());
    }

    // ---------------- rebuildIfNeeded ----------------

    @Test
    public void rebuildIfNeeded无变化时返回null_有变化时返回统计() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = syntheticBooks(2);
        IndexService service = fixedCorpusService(corpus, store, fake);

        IndexStats first = service.rebuildIfNeeded();
        Assert.assertNotNull(first, "首次应建索引");
        Assert.assertEquals(first.getInserted(), 2);
        int embedCalls = fake.getCapturedEmbedInputs().size();

        Assert.assertNull(service.rebuildIfNeeded(), "无变化时必须返回 null，避免启动时无谓写库");
        Assert.assertEquals(fake.getCapturedEmbedInputs().size(), embedCalls, "无变化不得调 embed");

        corpus.set(0, book("换一版简介"));
        IndexStats afterChange = service.rebuildIfNeeded();
        Assert.assertNotNull(afterChange, "有变化时应返回统计");
        Assert.assertEquals(afterChange.getUpdated(), 1);
    }

    @Test
    public void 未启用时rebuildIfNeeded直接返回null且不调embed() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        IndexService service = fixedCorpusService(syntheticBooks(2), store, fake);
        service.setRagProperties(disabledProperties());

        Assert.assertNull(service.rebuildIfNeeded());
        Assert.assertTrue(fake.getCapturedEmbedInputs().isEmpty(), "未启用时不得发起 API 调用");
        Assert.assertEquals(store.count(), 0);
    }

    /**
     * 回归：未启用必须走 {@code disabled} 这一条独立信号，<b>不能</b>复用 {@code failed}。
     *
     * <p>历史问题：早先版本对 {@code !isEnabled()} 返回 {@code failed=true} 且不写
     * {@code lastError}，于是出现 {@code isFailed()==true} ∧ {@code lastError==null}
     * 的自相矛盾状态 —— 管理端会显示"失败但没有原因"。
     */
    @Test
    public void 未启用时是disabled而非failed且计数全零() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        FakeLlmClient fake = new FakeLlmClient();
        IndexService service = fixedCorpusService(syntheticBooks(3), store, fake);
        service.setRagProperties(disabledProperties());

        IndexStats stats = service.rebuildAll();

        Assert.assertTrue(stats.isDisabled(), "未启用应打 disabled 标记");
        Assert.assertFalse(stats.isFailed(), "未启用是正常配置，不是失败");
        Assert.assertFalse(stats.hasChanges());
        Assert.assertEquals(stats.getInserted(), 0);
        Assert.assertEquals(stats.getUpdated(), 0);
        Assert.assertEquals(stats.getDeleted(), 0);
        Assert.assertEquals(stats.getUnchanged(), 0);

        Assert.assertEquals(store.count(), 0, "未启用不得写库");
        Assert.assertTrue(fake.getCapturedEmbedInputs().isEmpty(), "未启用不得调 API");
        Assert.assertNull(service.getStatus().getLastError(), "未启用不得记 lastError");
    }

    /**
     * 回归：{@code disabled} 与 {@code failed} 是一对互斥信号 ——
     * 未启用时 {@code failed=false 且 lastError 为空}，真正失败时
     * {@code disabled=false 且 lastError 非空}。这个配对正是本次修复的要点。
     */
    @Test
    public void disabled与failed互斥_失败时必带非空lastError() {
        // 反例一：未启用 → disabled=true / failed=false / lastError=null
        IndexService off = fixedCorpusService(syntheticBooks(2), new InMemoryVectorStore(),
                new FakeLlmClient());
        off.setRagProperties(disabledProperties());
        IndexStats offStats = off.rebuildAll();
        Assert.assertTrue(offStats.isDisabled());
        Assert.assertFalse(offStats.isFailed());
        Assert.assertNull(off.getStatus().getLastError());

        // 反例二：真正的异常 → disabled=false / failed=true / lastError 非空
        IndexService failing = fixedCorpusService(syntheticBooks(2), new InMemoryVectorStore(),
                new ThrowingLlmClient());
        IndexStats failedStats = failing.rebuildAll();
        Assert.assertFalse(failedStats.isDisabled(), "真正的失败不是'未启用'");
        Assert.assertTrue(failedStats.isFailed());
        String lastError = failing.getStatus().getLastError();
        Assert.assertNotNull(lastError, "failed 必须伴随非空 lastError");
        Assert.assertFalse(lastError.trim().isEmpty(), "failed 必须伴随非空 lastError");
    }

    /**
     * Task 5 会把 {@link IndexStats} 直接转 JSON 返回给管理端，因此
     * {@code disabled} 必须是 Jackson 能识别的属性名（{@code isDisabled()} → {@code "disabled"}），
     * 否则前端拿不到这个状态、又会把它当失败处理。
     */
    @Test
    public void disabled标记可被Jackson序列化供管理端消费() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        String json = mapper.writeValueAsString(IndexStats.disabled());
        Assert.assertTrue(json.contains("\"disabled\":true"), "实际 JSON：" + json);
        Assert.assertTrue(json.contains("\"failed\":false"), "实际 JSON：" + json);
        Assert.assertTrue(json.contains("\"inserted\":0"), "实际 JSON：" + json);

        IndexStats failure = new IndexStats();
        failure.setFailed(true);
        String failedJson = mapper.writeValueAsString(failure);
        Assert.assertTrue(failedJson.contains("\"disabled\":false"), "实际 JSON：" + failedJson);
    }

    // ---------------- 状态 ----------------

    @Test
    public void getStatus反映文档数与最后更新时间() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        IndexService service = fixedCorpusService(syntheticBooks(3), store, new FakeLlmClient());

        IndexStatus before = service.getStatus();
        Assert.assertEquals(before.getDocCount(), 0, "尚未构建时文档数为 0");
        Assert.assertNull(before.getLastUpdated());
        Assert.assertNull(before.getLastError());

        service.rebuildAll();

        IndexStatus after = service.getStatus();
        Assert.assertEquals(after.getDocCount(), 3);
        Assert.assertNotNull(after.getLastUpdated());
        Assert.assertNull(after.getLastError(), "成功构建不应留下错误");
    }

    // ---------------- 异常不得向上抛 ----------------

    @Test
    public void embed抛异常时不向上抛且记录lastError() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        IndexService service = fixedCorpusService(syntheticBooks(2), store, new ThrowingLlmClient());

        IndexStats stats = service.rebuildAll();

        Assert.assertFalse(stats.hasChanges(), "失败的构建不应报告成功");
        Assert.assertEquals(store.count(), 0, "失败时不得写入半成品");
        IndexStatus status = service.getStatus();
        Assert.assertNotNull(status.getLastError(), "失败必须记录到 lastError");
        Assert.assertTrue(status.getLastError().contains("重建"), "实际：" + status.getLastError());

        Assert.assertNull(service.rebuildIfNeeded(), "启动路径同样不得抛出异常");
        Assert.assertNotNull(service.getStatus().getLastError());
    }

    @Test
    public void lastError长度受控不会撑爆页面() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        StringBuilder huge = new StringBuilder("boom");
        for (int i = 0; i < 5000; i++) {
            huge.append("x");
        }
        IndexService service = fixedCorpusService(syntheticBooks(1), store,
                new ThrowingLlmClient(huge.toString()));

        service.rebuildAll();

        String error = service.getStatus().getLastError();
        Assert.assertNotNull(error);
        Assert.assertTrue(error.length() <= 500, "lastError 应被截断，实际长度 " + error.length());
    }

    @Test
    public void embed返回条数与入参不符时记录错误而不是错位写入() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        IndexService service = fixedCorpusService(syntheticBooks(3), store, new ShortLlmClient());

        service.rebuildAll();

        Assert.assertEquals(store.count(), 0, "条数不符时必须整体失败，绝不能按位置错配");
        Assert.assertNotNull(service.getStatus().getLastError());
    }

    // ---------------- 真实 MySQL 写入 ----------------

    /**
     * 唯一写真实 MySQL 的用例：证明 {@link IndexService} 的切块结果能被真实
     * {@link JdbcVectorStore} 正确落库、读回，且第二遍走增量路径。
     *
     * <p><b>整个用例跑在一个最终回滚的事务里</b>，因此不会有任何行被提交。
     * 这样做有两个好处：其一，测试数据天然零残留，不需要事后 DELETE；
     * 其二，{@code JdbcVectorStoreTest} 里那个未加范围的 {@code count()} 断言
     * （Task 2 评审已记录的风险）看不到本次写入 —— 否则两类并行时它必然间歇性失败。
     * 事务内 JdbcTemplate 与 JdbcVectorStore 共用同一连接，因此往返读到的正是自己刚写的行。
     */
    @Test
    public void 真实MySQL写入与读取往返一致() {
        String prefix = "t3-" + System.nanoTime() + "-";
        FakeLlmClient fake = new FakeLlmClient();
        List<RagDocument> corpus = withPrefix(syntheticBooks(3), prefix);
        IndexService service = fixedCorpusService(corpus, jdbcStore, fake);

        PlatformTransactionManager txManager =
                new DataSourceTransactionManager((DataSource) context.getBean("dataSource"));
        TransactionStatus tx = txManager.getTransaction(new DefaultTransactionDefinition());
        try {
            IndexStats stats = service.rebuildAll();

            Assert.assertEquals(stats.getInserted(), 3);
            for (RagDocument doc : corpus) {
                RagDocument row = jdbcStore.findByDocId(doc.getDocId());
                Assert.assertNotNull(row, doc.getDocId() + " 应已写入 MySQL");
                Assert.assertEquals(row.getContent(), doc.getContent(), "中文必须原样往返");
                Assert.assertEquals(row.getPayload(), doc.getPayload());
                Assert.assertEquals(row.getContentHash(), doc.getContentHash());
                Assert.assertEquals(row.getDim(), 1024);
                Assert.assertEquals(row.getEmbedding().length, 1024);
                Assert.assertEquals(row.getModel(), "embedding-3");
                Assert.assertNotNull(row.getUpdatedAt());
            }

            int embedCalls = fake.getCapturedEmbedInputs().size();
            IndexStats second = service.rebuildAll();
            Assert.assertEquals(second.getUnchanged(), 3, "第二次应全部跳过");
            Assert.assertEquals(fake.getCapturedEmbedInputs().size(), embedCalls,
                    "第二次不得再调 embed");
        } finally {
            txManager.rollback(tx);
        }
    }

    // ---------------- 测试替身与工具 ----------------

    /**
     * 用固定语料替换 {@code loadCorpus()} 的 {@link IndexService}，让"改一篇/删一篇"这种
     * 增量场景可被精确构造，且完全不依赖真实库的数据。
     *
     * <p>语料表引用由构造时传入（每个测试方法各自 new 一个），测试方法直接改这个列表来模拟源数据变化。
     */
    private static class FixedCorpusIndexService extends IndexService {

        private final List<RagDocument> corpus;

        FixedCorpusIndexService(List<RagDocument> corpus) {
            this.corpus = corpus;
        }

        @Override
        protected List<RagDocument> loadCorpus() {
            return new ArrayList<RagDocument>(corpus);
        }
    }

    /**
     * 委托 {@link FakeLlmClient} 并计数 embed 调用，用于验证增量重建没有发起无谓调用。
     * 计数只在测试线程内使用，无需同步。
     */
    private static class CountingLlmClient implements LlmClient {

        private final FakeLlmClient delegate = new FakeLlmClient();
        private int batchCount;
        private int textCount;

        @Override
        public List<double[]> embed(List<String> texts) {
            batchCount++;
            if (texts != null) {
                textCount += texts.size();
            }
            return delegate.embed(texts);
        }

        @Override
        public String chat(List<Message> messages) {
            return delegate.chat(messages);
        }

        int batchCount() {
            return batchCount;
        }

        int textCount() {
            return textCount;
        }
    }

    /** embed 一律抛异常的客户端，用于验证降级不阻塞启动。 */
    private static class ThrowingLlmClient implements LlmClient {
        private final String message;

        ThrowingLlmClient() {
            this("模拟智谱不可用");
        }

        ThrowingLlmClient(String message) {
            this.message = message;
        }

        @Override
        public List<double[]> embed(List<String> texts) {
            throw new IllegalStateException(message);
        }

        @Override
        public String chat(List<Message> messages) {
            throw new IllegalStateException(message);
        }
    }

    /** 故意少返回一条向量的客户端，用于验证"1:1 契约被破坏时必须整体失败"。 */
    private static class ShortLlmClient implements LlmClient {
        @Override
        public List<double[]> embed(List<String> texts) {
            List<double[]> vectors = new ArrayList<double[]>();
            for (int i = 0; i < texts.size() - 1; i++) {
                vectors.add(new double[1024]);
            }
            return vectors;
        }

        @Override
        public String chat(List<Message> messages) {
            return "";
        }
    }

    /** 测试用配置：塞一个假 Key 让 {@code isEnabled()} 为 true；绝不进入任何真实请求（LlmClient 是替身）。 */
    private static RagProperties enabledProperties() {
        RagProperties properties = new RagProperties();
        properties.setApiKeyFromEnv("t3-test-key-not-real");
        return properties;
    }

    /** 测试用配置：两个来源都清空 → {@code isEnabled()} 为 false（模拟"没配 Key"的默认状态）。 */
    private static RagProperties disabledProperties() {
        RagProperties properties = new RagProperties();
        properties.setApiKeyFromEnv("");
        properties.setApiKeyFromFile("");
        return properties;
    }

    private static IndexService service(VectorStore store, LlmClient llmClient) {
        IndexService service = new IndexService();
        service.setJdbcTemplate(jdbcTemplate);
        service.setVectorStore(store);
        service.setLlmClient(llmClient);
        service.setRagProperties(enabledProperties());
        return service;
    }

    private static IndexService fixedCorpusService(List<RagDocument> corpus, VectorStore store,
                                                   LlmClient llmClient) {
        FixedCorpusIndexService service = new FixedCorpusIndexService(corpus);
        service.setJdbcTemplate(jdbcTemplate);
        service.setVectorStore(store);
        service.setLlmClient(llmClient);
        service.setRagProperties(enabledProperties());
        return service;
    }

    /** 走真实 DocumentBuilder 生成 n 篇图书语料（docId 为 {@code book:1000..}）。 */
    private static List<RagDocument> syntheticBooks(int count) {
        List<Book> books = new ArrayList<Book>();
        for (int i = 0; i < count; i++) {
            Book book = new Book();
            book.setBookId(1000L + i);
            book.setName("测试图书" + i);
            book.setAuthor("作者" + i);
            book.setPublish("测试出版社");
            book.setIsbn("9780000000" + String.format("%03d", i));
            book.setLanguage("中文");
            book.setClassId(9);
            book.setPressmark(i);
            book.setState(1);
            book.setIntroduction("这是第 " + i + " 本书的简介");
            books.add(book);
        }
        return new DocumentBuilder().buildBooks(books);
    }

    /** 单篇图书文档；简介可变，用于构造"同一 docId、内容变了"的增量场景。 */
    private static RagDocument book(String introduction) {
        Book book = new Book();
        book.setBookId(1000L);
        book.setName("测试图书0");
        book.setAuthor("作者0");
        book.setPublish("测试出版社");
        book.setIsbn("9780000000000");
        book.setLanguage("中文");
        book.setClassId(9);
        book.setPressmark(0);
        book.setState(1);
        book.setIntroduction(introduction);
        return new DocumentBuilder().buildBooks(Collections.singletonList(book)).get(0);
    }

    private static List<RagDocument> withPrefix(List<RagDocument> docs, String prefix) {
        for (RagDocument doc : docs) {
            doc.setDocId(prefix + doc.getDocId());
        }
        return docs;
    }

    private static int countOf(String sql) {
        Integer count = jdbcTemplate.queryForObject(sql, Integer.class);
        return count == null ? 0 : count.intValue();
    }
}
