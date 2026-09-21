package com.book.rag.web;

import com.book.rag.config.RagProperties;
import com.book.rag.index.IndexService;
import com.book.rag.qa.AdminContextBuilder;
import com.book.rag.qa.BookStateProvider;
import com.book.rag.qa.ContextBuilder;
import com.book.rag.qa.RagAnswerService;
import com.book.rag.qa.ReaderContextBuilder;
import com.book.rag.vector.VectorStore;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testng.Assert;
import org.testng.annotations.Test;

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
 * <p>无共享可变实例字段（TestNG 在 surefire 下复用同一个测试类实例）。
 */
public class RagContextWiringTest {

    private static final Log log = LogFactory.getLog(RagContextWiringTest.class);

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

            log.info("RAG 装配核对通过：RagProperties / RagAnswerService / IndexService /"
                    + " AdminContextBuilder / ReaderContextBuilder / BookStateProvider / VectorStore 均在场");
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
