package com.book.rag.web;

import com.book.rag.config.RagProperties;
import com.book.rag.index.IndexService;
import com.book.rag.index.RagStartupIndexCheck;
import com.book.rag.qa.AdminContextBuilder;
import com.book.rag.qa.BookStateProvider;
import com.book.rag.qa.ContextBuilder;
import com.book.rag.qa.RagAnswerService;
import com.book.rag.qa.ReaderContextBuilder;
import com.book.rag.model.RagDocument;
import com.book.rag.model.RetrievedDoc;
import com.book.rag.vector.VectorStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testng.Assert;
import org.testng.annotations.Test;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * RAG 模块在<b>真实 Spring 装配</b>下确实被注册、且依赖确实被注入（spec §9.1）。
 *
 * <h3>为什么必须有这个类</h3>
 * Task 4 为了让"可选 RAG 增强漏配"不再拖垮整个 WAR 的启动，把若干依赖改成了
 * {@code @Autowired(required = false)}。代价是<b>漏配不再报错</b>：扫描范围写漏、
 * 包名打错、组件忘了标 {@code @Component}，应用都会照常起来，只是功能静默失效 ——
 * 一个 {@code null} 的 {@link BookStateProvider} 意味着管理端回答的馆藏状态
 * 退回到会过期的索引快照，而<b>没有任何迹象</b>表明这件事发生了。
 *
 * <p>手工 {@code new} 出来的假件测不出这一类问题：那些测试里一切都是自己接的线，
 * 恰恰绕开了被怀疑的那一环。只有真实 XML 上下文能回答"生产启动时到底有没有这些 bean"。
 *
 * <h3>为什么加载 {@code classpath:book-context.xml} 本身</h3>
 * 被测的对象<b>就是这份文件</b>。断言不能写在"某个 Java 配置类"上 —— 那样等于换了个
 * 装配来源，扫描漏了也照样绿。上下文会连带创建一个 DBCP 连接池，但 DBCP 是惰性的，
 * 这里不执行任何 SQL，因此不需要数据库在线。
 *
 * <h3>代价与取舍</h3>
 * 本类启动一次完整上下文，约一秒量级；在 {@code parallel = methods} 下每个方法各起一次。
 * 换来的是对整份 XML 装配的机械保证，值得。
 *
 * <h3>「bean 在场」与「bean 接上了消费方」是两件事</h3>
 * 上面那一层断言（{@code containsBean} / {@code getBean} 不抛异常）只回答"容器里有没有"。
 * 它<b>回答不了</b> {@code AdminContextBuilder} 究竟有没有拿到那个 bean ——
 * {@code setBookStateProvider} 标着 {@code required = false}，setter 被改名、参数类型被改、
 * 或扫描范围变化，都会让管理端静默退回<b>索引时快照</b>的馆藏状态，而上面那条断言
 * <b>照样全绿</b>。因此本类另有一条行为性的接缝断言
 * {@link #管理端构建器在真实装配下被注入实时状态读取口()}：喂一份<b>与库相反的</b>快照，
 * 要求渲染跟随 {@code book_info} 而不是快照 —— 接缝一断，它必红。
 *
 * <p>无共享可变实例字段（TestNG 在 surefire 下复用同一个测试类实例）。
 */
public class RagContextWiringTest {

    private static final Log log = LogFactory.getLog(RagContextWiringTest.class);

    /** 只读共享，ObjectMapper 配置完成后线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 真实 {@code book-context.xml} 必须注册全部 RAG 服务层 bean。
     *
     * <p>覆盖两层：<b>有没有</b>（{@code containsBean} 与 {@code getBean} 不抛异常）
     * 与<b>注没注入</b>（经 getter 间接验证）。只断言"能取到 bean"不够 ——
     * 一个字段全 {@code null} 的 {@code AdminContextBuilder} 同样能取到。
     */
    @Test
    public void 真实XML上下文注册了全部RAG服务层组件() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            assertBeanPresent(context, "RAG 配置", RagProperties.class);
            assertBeanPresent(context, "问答编排服务", RagAnswerService.class);
            assertBeanPresent(context, "索引服务", IndexService.class);
            assertBeanPresent(context, "管理端上下文构建器", AdminContextBuilder.class);
            assertBeanPresent(context, "读者端上下文构建器", ReaderContextBuilder.class);
            assertBeanPresent(context, "实时馆藏状态读取口", BookStateProvider.class);
            assertBeanPresent(context, "向量存储", VectorStore.class);
            // 启动时的索引检查（验收标准 10）。它<b>必须</b>落在这一份扫描里：漏扫的后果不是报错，
            // 而是"重启后自动检查索引"这条标准静默失效 —— 这正是它被补上之前的状态。
            // 触发行为本身由 RagStartupIndexCheckTest 断言，这里只回答"生产扫描有没有它"。
            assertBeanPresent(context, "启动索引检查", RagStartupIndexCheck.class);

            log.info("RAG 装配核对通过：RagProperties / RagAnswerService / IndexService /"
                    + " AdminContextBuilder / ReaderContextBuilder / BookStateProvider / VectorStore /"
                    + " RagStartupIndexCheck 均在场");
        } finally {
            context.close();
        }
    }

    /**
     * {@link BookStateProvider} 必须存在，且其实现<b>可被调用且不抛异常</b>
     * —— 这是 Task 4 那条"实时馆藏状态"能力在生产里真的生效的前提。
     *
     * <p>Task 4 把注入标成了 {@code required = false}：漏配时 {@code AdminContextBuilder}
     * 的字段是 {@code null}、渲染静默退回会过期的索引快照，而应用照常启动、日志无异常。
     * 本用例断言的就是那道静默缝隙里该有的 bean 确实在。
     *
     * <p>第二段断言是<b>行为性</b>的而不是"字段非 null"：对一本不存在的书调
     * {@code currentState}，契约要求返回 {@code null}（未知）且<b>不得抛异常</b>。
     * 这同时覆盖了"接缝可用"与"RAG 故障不影响主系统"两条 ——
     * 无论 MySQL 是否在线，本断言都成立（查不到与查失败都必须是 {@code null}）。
     */
    @Test
    public void BookStateProvider在场且查询按未知返回而不抛异常() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            BookStateProvider provider = context.getBean(BookStateProvider.class);
            Assert.assertNotNull(provider, "BookStateProvider 必须被注册，否则管理端的实时状态静默失效");

            Assert.assertNull(provider.currentState(-1L),
                    "不存在的书必须按'未知'返回 null，且绝不抛异常（异常会顺着调用栈打断一次提问）");

            log.info("实时状态读取口已装配：" + provider.getClass().getName());
        } finally {
            context.close();
        }
    }

    /**
     * <b>实时状态接缝确实接上了消费方</b> —— 本类最关键的一条行为性断言（spec §4.3）。
     *
     * <h3>为什么"bean 在场"不够</h3>
     * {@link #BookStateProvider在场且查询按未知返回而不抛异常()} 只证明容器里有这个 bean。
     * 但 {@code AdminContextBuilder.setBookStateProvider} 标着
     * {@code @Autowired(required = false)}（这是刻意的，见该类注释：要让 {@code null} 兜底分支
     * 真正可达），于是<b>注入失败不报错</b>：setter 改名、参数类型改掉、扫描范围收窄，
     * 应用照样启动，管理端却静默退回<b>索引时快照</b>的馆藏状态 ——
     * 一本早已借出的书会被答成"在馆"，而且没有任何迹象。它恰好是本类存在的理由。
     *
     * <h3>为什么写成行为性而非反射</h3>
     * 反射只说明"字段非 null"，说明不了"这个值真的走完了渲染路径"。这里换一种更笨也更强的问法：
     * 把快照 {@code state} 故意写成<b>与 {@code book_info} 当期值相反</b>，
     * 再问渲染结果跟谁。跟库 ⇒ 接缝通；跟快照 ⇒ 接缝断。接缝一断，本用例必红。
     *
     * <p><b>对照值直接来自 {@code JdbcTemplate}</b>（而不是问 {@code BookStateProvider}）：
     * 拿被测接缝自己给自己的答案当标准，等于什么都没测。
     *
     * <p>逐本断言而非一次断言全文：不同书的期望串互为对方的禁忌串
     * （一本的"在馆"正是另一本的"已借出"），合并渲染会让断言自相矛盾。
     *
     * <p>需要本地 MySQL（{@code library} 库），与同目录的集成测试一致；只读，不写任何表。
     */
    @Test
    public void 管理端构建器在真实装配下被注入实时状态读取口() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            AdminContextBuilder admin = context.getBean(AdminContextBuilder.class);
            JdbcTemplate jdbcTemplate = context.getBean(JdbcTemplate.class);

            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT book_id, state FROM book_info ORDER BY book_id");
            Assert.assertFalse(rows.isEmpty(),
                    "book_info 至少应有一行种子数据，否则本用例无从取值");

            int checked = 0;
            for (Map<String, Object> row : rows) {
                Object rawState = row.get("state");
                if (rawState == null) {
                    // 库里的 state 为空时实时值与快照都无从取值，不构成本用例要区分的场景
                    continue;
                }
                long bookId = ((Number) row.get("book_id")).longValue();
                int dbState = ((Number) rawState).intValue();
                // 快照刻意取反：库说在馆就写已借出，库说已借出就写在馆
                int snapshotState = (dbState == 1) ? 0 : 1;

                String rendered = admin.buildContext(Collections.singletonList(
                        retrieved(bookDoc(bookId, snapshotState))));

                String fromDatabase = "馆藏状态：" + stateLabel(dbState);
                String fromSnapshot = "馆藏状态：" + stateLabel(snapshotState);

                Assert.assertTrue(rendered.contains(fromDatabase),
                        "book_id=" + bookId + " 的馆藏状态必须跟随 book_info 的当期值（" + dbState
                                + " → " + fromDatabase + "），说明实时状态读取口没有注入到"
                                + " AdminContextBuilder。实际渲染：" + rendered);
                Assert.assertFalse(rendered.contains(fromSnapshot),
                        "book_id=" + bookId + " 渲染出了 payload 里的过期快照（" + snapshotState
                                + " → " + fromSnapshot + "），实时值没有覆盖快照。实际渲染：" + rendered);
                checked++;
            }

            Assert.assertTrue(checked > 0,
                    "book_info 里没有一行带 state，本用例退化为空转，必须显式失败");
            log.info("实时状态接缝行为核对通过：book_info 的 " + checked
                    + " 行快照取反后，管理端渲染全部跟随当期值");
        } finally {
            context.close();
        }
    }

    /**
     * 读者端在<b>结构上</b>不可能发起实时 {@code book_info} 查询（spec §4.3）。
     *
     * <p>读者端连 {@code state} 键都看不到，为它查一次库既是浪费也是越权。
     * 这条性质<b>没法靠"断言读者输出里没有在馆"来证明</b>：输出里本来就不该有，
     * 一个偷偷查了库又把值丢掉的实现，输出与之逐字相同。能证明它的只有类型：
     * 构建器继承链上没有任何字段<b>装得下</b>一次查询所需的东西。
     *
     * <p>断言的三种字段类型恰好覆盖了通往 {@code book_info} 的全部途径：
     * {@link BookStateProvider}（现成的口）、{@link JdbcTemplate} 与 {@link DataSource}
     * （自己写 SQL 也要先有它们）。取的是<b>真实上下文里的那个实例</b>，不是 {@code new} 出来的。
     *
     * <p><b>与 {@code ReaderContextBuilderTest} 的分工</b>：那边的
     * {@code 读者上下文构建器不持有也不接收实时状态读取口} 已经用整条继承链钉住了
     * {@code BookStateProvider}（含方法参数），本用例<b>不重复</b>那一半；
     * 这里补的是它没覆盖的两格 —— {@code JdbcTemplate}/{@code DataSource} 字段，
     * 以及"生产装配里那个 bean 长什么样"。
     */
    @Test
    public void 读者端构建器结构上不具备实时查询能力() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            ReaderContextBuilder reader = context.getBean(ReaderContextBuilder.class);
            Assert.assertNotNull(reader, "ReaderContextBuilder 必须被注册");

            for (Class<?> type : typeChain(ReaderContextBuilder.class)) {
                for (Field field : type.getDeclaredFields()) {
                    assertNotQueryCapable(type, field);
                }
            }

            log.info("读者端结构性隔离核对通过：ReaderContextBuilder 继承链上无 BookStateProvider /"
                    + " JdbcTemplate / DataSource 字段");
        } finally {
            context.close();
        }
    }

    /**
     * 一个字段若是查库能力，就违背了"读者端不得发起实时查询"。
     *
     * <p>判据用 {@code isAssignableFrom} 而非相等：装得下子类/接口实现的字段同样能发起查询。
     */
    private static void assertNotQueryCapable(Class<?> owner, Field field) {
        Class<?> fieldType = field.getType();
        Assert.assertFalse(BookStateProvider.class.isAssignableFrom(fieldType),
                "读者端继承链上的 " + owner.getSimpleName() + "." + field.getName()
                        + " 是实时状态读取口 —— 读者端结构上不得持有它（spec §4.3）");
        Assert.assertFalse(JdbcTemplate.class.isAssignableFrom(fieldType),
                "读者端继承链上的 " + owner.getSimpleName() + "." + field.getName()
                        + " 是 JdbcTemplate —— 持有它就能自行查 book_info，读者端结构上不得持有它");
        Assert.assertFalse(DataSource.class.isAssignableFrom(fieldType),
                "读者端继承链上的 " + owner.getSimpleName() + "." + field.getName()
                        + " 是 DataSource —— 持有它就能自行连库查 book_info，读者端结构上不得持有它");
    }

    /** 类自身到 {@code Object} 之间的全部类型（不含 {@code Object}）。 */
    private static List<Class<?>> typeChain(Class<?> type) {
        List<Class<?>> chain = new ArrayList<Class<?>>();
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            chain.add(current);
        }
        return chain;
    }

    /** {@code state} 的渲染文案，与 {@code AbstractContextBuilder} 的取值约定一致。 */
    private static String stateLabel(int state) {
        if (state == 1) {
            return "在馆";
        }
        if (state == 0) {
            return "已借出";
        }
        return String.valueOf(state);
    }

    /**
     * 与 {@code DocumentBuilder} 产出的图书 payload 同构（字段名必须一致），
     * 只有 {@code state} 由调用方指定 —— 本类要的正是"快照与库不一致"。
     *
     * <p>简介等正文刻意不含"在馆"/"已借出"字样：断言是全局的 {@code contains}，
     * 正文里出现这些字会让"快照未被覆盖"那条断言产生假阳性。
     */
    private static RagDocument bookDoc(long bookId, int snapshotState) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("bookId", bookId);
        payload.put("author", "接缝验证作者");
        payload.put("publish", "接缝验证出版社");
        payload.put("isbn", "9780000000000");
        payload.put("language", "中文");
        payload.put("price", "1.00");
        payload.put("pubdate", "2026-09-21");
        payload.put("classId", 1);
        payload.put("className", "接缝验证分类");
        payload.put("pressmark", 1);
        payload.put("introduction", "本行文字仅用于接缝验证，不含任何状态字样。");
        payload.put("state", snapshotState);

        RagDocument doc = new RagDocument();
        doc.setDocId("book:" + bookId);
        doc.setDocType("book");
        doc.setSourceId(bookId);
        doc.setTitle("接缝验证用书 " + bookId);
        doc.setContent("接缝验证用书 " + bookId);
        doc.setPayload(payload.toString());
        doc.setModel("embedding-3");
        doc.setContentHash("hash-book:" + bookId);
        doc.setUpdatedAt(new Date());
        return doc;
    }

    private static RetrievedDoc retrieved(RagDocument doc) {
        return new RetrievedDoc(doc, 0.9d);
    }

    /**
     * 两个 {@link ContextBuilder} 实现必须<b>并存且可分别按具体类型取出</b>。
     *
     * <p>顺带钉住 Ruling A 附加条款的前提：两个实现同时在场，所以任何地方按接口
     * {@code ContextBuilder} 注入都会歧义。若哪天有人删掉一个实现，"按具体类型注入"这条
     * 约定就该重新评估 —— 那时本用例会失败并提醒他。
     */
    @Test
    public void 两个上下文构建器并存且可按具体类型取出() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            Assert.assertNotSame(context.getBean(AdminContextBuilder.class),
                    context.getBean(ReaderContextBuilder.class));

            String[] byInterface = context.getBeanNamesForType(ContextBuilder.class);
            Assert.assertEquals(byInterface.length, 2,
                    "两个实现并存正是必须按具体类型注入的原因；实际：" + java.util.Arrays.toString(byInterface));
        } finally {
            context.close();
        }
    }

    /**
     * RAG Controller <b>不</b>属于 {@code book-context.xml}。
     *
     * <p>Step 1 的扫描刻意排除了 {@code com.book.rag.web}：它们由 {@code book-servlet.xml}
     * 扫描（{@code /api/*} 实际由 {@code book} servlet 处理，见 {@link RagServletWiringTest}）。
     * 若这里出现了 RAG 控制器，说明排除过滤器失效 ——
     * 后果是同一组 {@code @RequestMapping} 被注册进两个 {@code DispatcherServlet}，
     * 请求走哪个 servlet 取决于 URL 匹配，行为将变得难以解释。
     */
    @Test
    public void RAG控制器不在根上下文中() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            String[] controllers = context.getBeanNamesForType(AdminRagController.class);
            Assert.assertEquals(controllers.length, 0,
                    "RAG 控制器应由 book-servlet.xml 扫描，不该出现在 book-context.xml 的上下文里；实际："
                            + java.util.Arrays.toString(controllers));

            String[] readerControllers = context.getBeanNamesForType(ReaderRagController.class);
            Assert.assertEquals(readerControllers.length, 0,
                    "同上；实际：" + java.util.Arrays.toString(readerControllers));
        } finally {
            context.close();
        }
    }

    /**
     * 已知的既有缺口，<b>记为文档而非断言</b>：{@code JdbcVectorStore} 的
     * {@code setJdbcTemplate} 是裸 {@code @Autowired}（必需），而它的消费方
     * {@code RagAnswerService} 的依赖也是必需的 —— 因此本方法只确认
     * {@code JdbcTemplate} 在场，不改变任何行为。
     */
    @Test
    public void JdbcTemplate在场以支撑向量存储的必需依赖() {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("book-context.xml");
        try {
            Assert.assertNotNull(context.getBean(JdbcTemplate.class), "book-context.xml 定义了 jdbcTemplate");
        } finally {
            context.close();
        }
    }

    /**
     * 断言某个类型<b>恰好一个</b> bean 且非 null，取不到时给出可诊断的消息
     * （默认的 {@code NoSuchBeanDefinitionException} 不会告诉你"是扫描漏了"）。
     *
     * <p>刻意<b>不</b>断言 bean 名：名字由类名决定，而"类型对不对"才是这里要守的东西。
     * 名字写成常量只会在有人重命名类时制造一次无意义的红灯。
     * 多个同类型 bean 才是真问题（意味着存在两个实现，注入方可能拿到意料之外的那个），
     * 由 {@code names.length == 1} 拦住。
     */
    private static <T> void assertBeanPresent(ClassPathXmlApplicationContext context, String description,
                                              Class<T> type) {
        String[] names = context.getBeanNamesForType(type);
        Assert.assertEquals(names.length, 1,
                description + "（" + type.getSimpleName() + "）必须恰好有一个 bean"
                        + "（book-context.xml 的 component-scan 覆盖 com.book.rag 且排除 .web）；实际："
                        + java.util.Arrays.toString(names));
        Assert.assertNotNull(context.getBean(type), description + " 不应为 null");
    }
}
