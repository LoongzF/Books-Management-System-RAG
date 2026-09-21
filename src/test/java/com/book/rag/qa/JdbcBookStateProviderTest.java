package com.book.rag.qa;

import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Map;

/**
 * {@link JdbcBookStateProvider} 对真实 MySQL 的集成测试。
 *
 * <p>与 {@code JdbcVectorStoreTest} 同构：数据源取自应用真实的 Spring 上下文
 * {@code book-context.xml}，不用 mock —— 顺带验证 Task 5 用 {@code @Autowired}
 * 注入 {@code jdbcTemplate} 是可行的。
 *
 * <p><b>只读</b>：用例只用"真实存在的 book_id"与"一定不存在的 book_id"两种输入，
 * 不插入、不删除任何行，因此<b>不写库、不留残留数据、也不需要 {@code @AfterMethod} 清理</b>。
 * 这正是这个读取口该有的性质：它是纯读的，不该因为测试而让 {@code book_info} 抖动一下 ——
 * 管理端随时可能在用同一张表。
 *
 * <p>类级 {@code singleThreaded = true}：与同目录的 {@code JdbcVectorStoreTest} 读法一致，
 * 避免方法级并行下与其它集成测试争抢 Spring 上下文。
 */
@Test(singleThreaded = true)
public class JdbcBookStateProviderTest {

    /** 一定不存在的 book_id：种子数据是自增主键，不可能到这个量级。 */
    private static final long ABSENT_BOOK_ID = Long.MIN_VALUE;

    private static ClassPathXmlApplicationContext context;
    private static JdbcTemplate jdbcTemplate;

    @BeforeClass
    public static void setUpClass() {
        context = new ClassPathXmlApplicationContext("book-context.xml");
        jdbcTemplate = (JdbcTemplate) context.getBean("jdbcTemplate");
    }

    @AfterClass(alwaysRun = true)
    public static void tearDownClass() {
        if (context != null) {
            context.close();
        }
    }

    /**
     * 真库往返：取到的值必须与直接查 {@code book_info} 的结果完全一致 ——
     * 断言的是"这个口子给我的就是库里的当期值"，而不是某个具体数字
     * （{@code state} 随借还变化，写死数字会让用例在某次借书后莫名其妙地红）。
     */
    @Test
    public void 实时状态与book_info中的当期值一致() {
        Long bookId = firstBookId();
        Integer fromDatabase = stateOf(bookId);

        Integer fromProvider = provider().currentState(bookId.longValue());

        Assert.assertEquals(fromProvider, fromDatabase,
                "book_id=" + bookId + " 的实时状态必须等于 book_info 中的当期值");
    }

    /** 真实存在的图书必须有值可给 —— 否则管理端会永远退回快照，"实时"就成了空话。 */
    @Test
    public void 真实存在的图书返回非空状态() {
        Long bookId = firstBookId();

        Integer state = provider().currentState(bookId.longValue());

        Assert.assertNotNull(state, "book_id=" + bookId + " 存在，实时状态不应为 null");
    }

    /**
     * 查不到的行返回 {@code null} 而<b>不抛异常</b>：书的 id 传错、书被删了，都只是
     * "这次拿不到实时值"（退回快照），不该让一次提问失败（spec §9.1）。
     */
    @Test
    public void 查不到的图书返回空而不抛异常() {
        Integer state = provider().currentState(ABSENT_BOOK_ID);

        Assert.assertNull(state, "不存在的 book_id 必须按'未知'返回 null");
    }

    /** 未装配 {@code JdbcTemplate}（手工 new 出来）时按"未知"处理，绝不 NPE。 */
    @Test
    public void 未装配JdbcTemplate时返回空而不抛异常() {
        Assert.assertNull(new JdbcBookStateProvider().currentState(1L));
    }

    // ---------------- 夹具 ----------------

    private static JdbcBookStateProvider provider() {
        JdbcBookStateProvider provider = new JdbcBookStateProvider();
        provider.setJdbcTemplate(jdbcTemplate);
        return provider;
    }

    /** 取一个确实存在的 book_id，不写死具体数字（种子数据可能被调整）。 */
    private static Long firstBookId() {
        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList("SELECT book_id FROM book_info ORDER BY book_id");
        Assert.assertFalse(rows.isEmpty(),
                "book_info 至少应有一行种子数据，否则本集成测试无从取值");
        return Long.valueOf(((Number) rows.get(0).get("book_id")).longValue());
    }

    /** 直接查库取当期值，作为被测实现的对照。 */
    private static Integer stateOf(Long bookId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT state FROM book_info WHERE book_id = ?", bookId);
        if (rows.isEmpty() || rows.get(0).get("state") == null) {
            return null;
        }
        return Integer.valueOf(((Number) rows.get(0).get("state")).intValue());
    }
}
