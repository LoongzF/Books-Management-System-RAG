package com.book.rag.vector;

import com.book.rag.model.RagDocument;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * {@link JdbcVectorStore} 对真实 MySQL 的集成测试。
 *
 * <p>数据源直接取自应用真实的 Spring 上下文 {@code book-context.xml}，
 * 不用 mock，也不新建连接配置 —— 顺带验证 Task 5 用 {@code @Autowired} 注入
 * {@code jdbcTemplate} 是可行的。
 *
 * <p><b>隔离约定</b>：每个测试方法在 {@code @BeforeMethod} 里生成唯一前缀
 * {@code t2-<纳秒>-}，所有 docId 都带该前缀，{@code @AfterMethod} 按前缀 DELETE 清理。
 * 因此本测试永远不会触碰、也不会删除 Task 3 建出的真实索引数据。
 * 唯一未做在线验证的是 {@link JdbcVectorStore#deleteAll()} —— 它会清空整张表，
 * 在线执行就等于毁掉真实索引；其契约改由 {@code InMemoryVectorStoreTest} 覆盖。
 *
 * <p>类级 {@code singleThreaded = true}：surefire 配置了 {@code parallel=methods}，
 * 若放任方法级并行，各测试的 {@code count()} 断言会互相干扰。
 */
@Test(singleThreaded = true)
public class JdbcVectorStoreTest {

    /** DATETIME 无小数秒，用整秒时间戳避免往返比较时的精度差异。 */
    private static final Date FIXED_TIME = new Date(1700000000000L);

    private static ClassPathXmlApplicationContext context;
    private static JdbcVectorStore store;
    private static JdbcTemplate jdbcTemplate;

    private String prefix;

    @BeforeClass
    public static void setUpClass() {
        context = new ClassPathXmlApplicationContext("book-context.xml");
        DataSource dataSource = (DataSource) context.getBean("dataSource");
        jdbcTemplate = (JdbcTemplate) context.getBean("jdbcTemplate");
        store = new JdbcVectorStore();
        store.setJdbcTemplate(jdbcTemplate);
    }

    @AfterClass(alwaysRun = true)
    public static void tearDownClass() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeMethod
    public void setUp() {
        prefix = "t2-" + System.nanoTime() + "-";
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        jdbcTemplate.update("DELETE FROM rag_document WHERE doc_id LIKE ?", prefix + "%");
    }

    // ---------------- 用例 ----------------

    @Test
    public void upsert后findByDocId完整往返一致() {
        double[] embedding = {1.5, -2.25, 0.0, 3.75};
        RagDocument doc = newDoc("book:10000006", "深入理解计算机系统", "作者：Randal E. Bryant",
                "{\"bookId\":10000006,\"state\":1}", embedding);

        store.upsert(doc);

        RagDocument loaded = store.findByDocId(doc.getDocId());
        Assert.assertNotNull(loaded, "upsert 之后必须能查到");
        Assert.assertEquals(loaded.getDocId(), doc.getDocId());
        Assert.assertEquals(loaded.getDocType(), "book");
        Assert.assertEquals(loaded.getSourceId(), 10000006L);
        Assert.assertEquals(loaded.getTitle(), "深入理解计算机系统");
        Assert.assertEquals(loaded.getContent(), "作者：Randal E. Bryant");
        Assert.assertEquals(loaded.getPayload(), "{\"bookId\":10000006,\"state\":1}");
        Assert.assertEquals(loaded.getDim(), 4);
        Assert.assertEquals(loaded.getModel(), "embedding-3");
        Assert.assertEquals(loaded.getContentHash(), doc.getContentHash());
        Assert.assertNotNull(loaded.getUpdatedAt());
        Assert.assertEquals(loaded.getUpdatedAt().getTime(), FIXED_TIME.getTime(),
                "updated_at 必须按秒精确往返");
        Assert.assertEquals(loaded.getEmbedding(), embedding, "向量必须逐元素往返一致");
    }

    @Test
    public void 中文内容往返不乱码() {
        String title = "算法导论（第三版）";
        String content = "《算法导论》 作者：Thomas H. Cormen 出版社：机械工业出版社 分类：计算机";
        RagDocument doc = newDoc("book:zh", title, content, "{\"作者\":\"Cormen\"}", new double[]{1.0, 0.0});

        store.upsert(doc);
        RagDocument loaded = store.findByDocId(doc.getDocId());

        Assert.assertEquals(loaded.getTitle(), title);
        Assert.assertEquals(loaded.getContent(), content);
        Assert.assertEquals(loaded.getPayload(), "{\"作者\":\"Cormen\"}");
    }

    @Test
    public void 同一docId再次upsert是覆盖而不是新增() {
        String docId = prefix + "book:dup";
        store.upsert(newDoc("book:dup", "旧标题", "旧正文", "{}", new double[]{1.0, 0.0}));
        int afterFirst = store.count();

        store.upsert(newDoc("book:dup", "新标题", "新正文", "{\"v\":2}", new double[]{0.0, 1.0, 0.0}));

        Assert.assertEquals(store.count(), afterFirst, "重复 upsert 不应新增行");
        RagDocument loaded = store.findByDocId(docId);
        Assert.assertEquals(loaded.getTitle(), "新标题");
        Assert.assertEquals(loaded.getContent(), "新正文");
        Assert.assertEquals(loaded.getPayload(), "{\"v\":2}");
        Assert.assertEquals(loaded.getDim(), 3, "dim 必须随新向量一起被覆盖");
        Assert.assertEquals(loaded.getEmbedding(), new double[]{0.0, 1.0, 0.0});
    }

    @Test
    public void count与表内实际行数一致且随插入递增() {
        int before = store.count();
        Assert.assertEquals(before, store.loadAll().size(), "count 应等于 loadAll 的行数");

        store.upsert(newDoc("book:c1", "t", "c", "{}", new double[]{1.0}));
        store.upsert(newDoc("class:c2", "t", "c", "{}", new double[]{1.0}));

        Assert.assertEquals(store.count(), before + 2);
    }

    @Test
    public void loadAll返回全部已写入的文档() {
        store.upsert(newDoc("book:a", "第一本", "正文一", "{\"n\":1}", new double[]{1.0, 0.0}));
        store.upsert(newDoc("class:b", "第一类", "正文二", "{\"n\":2}", new double[]{0.0, 1.0}));

        List<RagDocument> mine = loadMine();

        Assert.assertEquals(mine.size(), 2, "前缀下应恰好 2 篇");
        List<String> ids = new ArrayList<String>();
        for (RagDocument d : mine) {
            ids.add(d.getDocId());
        }
        Assert.assertTrue(ids.contains(prefix + "book:a"), "应包含 book:a，实际 " + ids);
        Assert.assertTrue(ids.contains(prefix + "class:b"), "应包含 class:b，实际 " + ids);
    }

    @Test
    public void loadAll带回的向量可直接参与余弦计算() {
        double[] v = {1.0, 2.0, 3.0};
        store.upsert(newDoc("book:cos", "t", "c", "{}", v));

        RagDocument loaded = loadMine().get(0);

        Assert.assertEquals(loaded.getEmbedding().length, loaded.getDim(), "向量长度必须与 dim 相符");
        Assert.assertEquals(CosineSimilarity.cosine(loaded.getEmbedding(), v), 1.0, 1e-9);
    }

    @Test
    public void delete生效并让findByDocId返回null() {
        RagDocument doc = newDoc("book:del", "待删", "正文", "{}", new double[]{1.0});
        store.upsert(doc);
        int before = store.count();

        store.delete(doc.getDocId());

        Assert.assertNull(store.findByDocId(doc.getDocId()), "删除后必须查不到");
        Assert.assertEquals(store.count(), before - 1);
        Assert.assertTrue(loadMine().isEmpty(), "前缀下不应再有残留");
    }

    @Test
    public void 删除不存在的docId不抛异常() {
        store.delete(prefix + "book:never-existed");
        store.delete(prefix + "book:never-existed");
    }

    @Test
    public void findByDocId对不存在的docId返回null() {
        Assert.assertNull(store.findByDocId(prefix + "book:never-existed"));
    }

    @Test
    public void 不存在的id不会被loadAll返回() {
        store.upsert(newDoc("book:keep", "留着", "正文", "{}", new double[]{1.0}));
        Assert.assertEquals(loadMine().size(), 1);
        Assert.assertNull(store.findByDocId(prefix + "book:absent"));
    }

    // ---------------- 维度校验（写入侧） ----------------

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void dim与向量长度不符时upsert拒绝写入() {
        RagDocument doc = newDoc("book:bad", "t", "c", "{}", new double[]{1.0, 2.0});
        doc.setDim(1024);      // 谎报维度：会导致检索时余弦计算炸掉
        store.upsert(doc);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void embedding为null时upsert拒绝写入() {
        RagDocument doc = newDoc("book:nullvec", "t", "c", "{}", new double[]{1.0});
        doc.setEmbedding(null);
        store.upsert(doc);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void embedding为空数组时upsert拒绝写入() {
        RagDocument doc = newDoc("book:emptyvec", "t", "c", "{}", new double[]{});
        store.upsert(doc);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void docId为空时upsert拒绝写入() {
        RagDocument doc = newDoc("book:noid", "t", "c", "{}", new double[]{1.0});
        doc.setDocId(null);
        store.upsert(doc);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void doc为null时upsert拒绝写入() {
        store.upsert(null);
    }

    @Test
    public void payload为null时由表约束拒绝而不是静默写入空串() {
        RagDocument doc = newDoc("book:nullpayload", "t", "c", null, new double[]{1.0});
        try {
            store.upsert(doc);
            Assert.fail("payload 为 null 应当被数据库 NOT NULL 约束拒绝");
        } catch (DataAccessException expected) {
            Assert.assertNull(store.findByDocId(doc.getDocId()), "拒绝后不应留下半行数据");
        }
    }

    // ---------------- 维度校验（读取侧，防止脏行流入余弦计算） ----------------

    @Test
    public void 库中dim与向量长度不符的脏行在读取时报错而不是静默返回() {
        String docId = prefix + "book:corrupt";
        jdbcTemplate.update("INSERT INTO rag_document (doc_id, doc_type, source_id, title, content,"
                        + " payload, embedding, dim, model, content_hash, updated_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                docId, "book", 1L, "脏行", "正文", "{}", "[1.0,2.0]", 1024, "embedding-3",
                "hash", new java.sql.Timestamp(FIXED_TIME.getTime()));

        try {
            store.findByDocId(docId);
            Assert.fail("dim=1024 但向量只有 2 维，应当报错");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains(docId),
                    "异常信息应带上出错的 docId，实际：" + expected.getMessage());
        }
    }

    // ---------------- 工具 ----------------

    private RagDocument newDoc(String suffix, String title, String content, String payload,
                               double[] embedding) {
        RagDocument doc = new RagDocument();
        doc.setDocId(prefix + suffix);
        doc.setDocType(suffix.startsWith("class") ? "class" : "book");
        doc.setSourceId(10000006L);
        doc.setTitle(title);
        doc.setContent(content);
        doc.setPayload(payload);
        doc.setEmbedding(embedding);
        doc.setDim(embedding == null ? 0 : embedding.length);
        doc.setModel("embedding-3");
        doc.setContentHash("0f343b0931126a20f133d67c2b018a3b");
        doc.setUpdatedAt(FIXED_TIME);
        return doc;
    }

    /** 只取本次测试前缀下的文档，避开可能存在的真实索引数据。 */
    private List<RagDocument> loadMine() {
        List<RagDocument> mine = new ArrayList<RagDocument>();
        for (RagDocument d : store.loadAll()) {
            if (d.getDocId() != null && d.getDocId().startsWith(prefix)) {
                mine.add(d);
            }
        }
        return mine;
    }
}
