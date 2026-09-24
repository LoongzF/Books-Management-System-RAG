package com.book.rag.index;

import com.book.rag.config.RagProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 启动索引检查<b>真的被挂到了容器启动路径上</b>（spec §5.1、验收标准 10）。
 *
 * <h3>为什么必须有这个类</h3>
 * {@link IndexService#rebuildIfNeeded()} 曾经是被完整测试、却<b>没有生产调用者</b>的方法：
 * 测试全绿，"重启后自动检查索引"这条验收标准却根本不成立。单元测试拦不住这种缺口 ——
 * 被测方法本身是对的，缺的是"谁在什么时候调它"。
 *
 * <p>因此这里问的是<b>只有真实容器能回答</b>的问题：把 {@link RagStartupIndexCheck} 交给
 * {@code refresh()}，索引检查会不会被触发、在哪个线程上被触发、失败会不会把启动带崩。
 * 手工 {@code new} 出来再调 {@code afterPropertiesSet()} 同样测不出后面两点。
 *
 * <h3>四个用例分别锁住什么</h3>
 * <ol>
 *   <li><b>会被触发</b>，且在<b>命名过的守护线程</b>上 —— 守护属性是硬要求：
 *       非守护线程会让 JVM／容器的关闭流程挂住；</li>
 *   <li><b>检查里抛出的异常不会传播到启动</b> —— 这条同时是"异步"的机械判据：
 *       一旦有人把检查改回同步调用，异常就会从 {@code refresh()} 里冒出来；
 *       失败方向安全（RAG 故障不得影响主系统，spec §9.1）；</li>
 *   <li><b>未启用时不派活</b> —— 没配 Key 时连线程都不该起；</li>
 *   <li><b>{@code rag.startup.check.enabled=false} 时也不派活</b>，即使 Key 有效 ——
 *       这是"测试套件不会误调真实 API 并写库"这一安全前提的机械保证。</li>
 * </ol>
 *
 * <h3>为什么"启用"用例要显式打开开关</h3>
 * {@code src/test/resources/rag.properties} 默认把启动检查关掉（保护测试套件）。
 * 因此夹具 {@code enabledProperties()} 必须显式调 {@code setStartupCheckEnabled(true)}，
 * 否则前两条用例会以"没触发"为由失败，而读者会误判成生产代码坏了。
 *
 * <h3>为什么用 {@code registerSingleton} 而不是注册类</h3>
 * 两个协作者都是<b>手工构造的实例</b>：{@link IndexService} 的替身需要一个只在本次用例里
 * 存在的闩锁来记录调用（注册类的话 Spring 会去满足它那一串 {@code @Autowired} 依赖，
 * 于是又要造数据源、向量库、LLM 客户端）；{@link RagProperties} 需要被配置成"启用/未启用"。
 * 手工单例不参与 {@code @Autowired} 处理，注入到 {@link RagStartupIndexCheck} 的
 * 是测试自己准备的那个对象。
 *
 * <p>无共享可变实例字段（surefire {@code parallel = methods} 下 TestNG 复用同一个测试类实例），
 * 全部状态都由方法内局部变量持有：闩锁 + 原子引用传给替身，断言在 {@code await} 返回后读它们
 * （{@code await} 成功返回建立了 happens-before 边）。
 */
public class RagStartupIndexCheckTest {

    /** 触发用例的等待上限：够宽，避免在慢机器上闪断。 */
    private static final long FIRE_TIMEOUT_MS = 5000L;

    /** "不该触发"用例的观察窗口：它只能靠"等了一会儿仍然没有"来证明。 */
    private static final long QUIET_WINDOW_MS = 500L;

    // ==================== 用例 ====================

    /**
     * <b>核心用例</b>：启用时，容器启动必须触发一次索引检查，且触发它的是一条
     * 命名过的<b>守护</b>线程。
     */
    @Test
    public void 启用时容器启动会触发一次索引检查且跑在命名守护线程上() {
        CountDownLatch fired = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> threadName = new AtomicReference<String>();
        AtomicBoolean daemon = new AtomicBoolean();

        AnnotationConfigApplicationContext context = null;
        try {
            context = contextWith(enabledProperties(),
                    new RecordingIndexService(fired, calls, threadName, daemon, null));

            Assert.assertTrue(fired.await(FIRE_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                    "容器启动必须触发索引检查（rebuildIfNeeded）—— 没有触发说明"
                            + "「重启后自动检查索引」这条验收标准又没有调用者了");
            Assert.assertEquals(calls.get(), 1, "启动检查只该触发一次");

            Assert.assertEquals(threadName.get(), RagStartupIndexCheck.THREAD_NAME,
                    "线程必须被命名，否则它在 jstack／线程转储里无法与连接池的线程区分");
            Assert.assertTrue(daemon.get(),
                    "必须是守护线程：非守护线程会把 JVM／容器的关闭流程吊住");
            Assert.assertTrue(context.isActive(), "启动检查不该影响容器自身的可用性");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("等待启动检查被中断", e);
        } finally {
            closeQuietly(context);
        }
    }

    /**
     * 检查内部<b>抛出的异常不得传播到容器启动</b>：WAR 照常起来，上下文照常可用。
     *
     * <p>钉住的是"吞掉"这一半契约。{@code rebuildIfNeeded()} 自己承诺不抛异常，
     * 所以真实故障基本不会走到这里；会走到的是别人改动这个类时引入的错误 ——
     * 把检查内联进 {@code afterPropertiesSet()} 而丢掉了那层 {@code catch}，
     * 于是任何一个坏掉的 IndexService 都会让整个 WAR 起不来，
     * 正是 spec §5.1 点名要避免的"启动单点故障"。
     *
     * <p>判别力已实测（PROBE-C：把线程体内联成不带 {@code catch} 的同步调用）：
     * 本用例报 {@code BeanCreationException: Invocation of init method failed}，
     * 而其余 193 条用例全绿。
     *
     * <p><b>本用例不负责"异步"</b>：把检查改成同步调用、但保留 {@code catch} 时，
     * 它照样通过 —— "必须异步"由
     * {@link #启用时容器启动会触发一次索引检查且跑在命名守护线程上()} 通过线程名断言。
     * 两条用例分工明确，都不空洞。
     */
    @Test
    public void 检查内部抛出的异常不会传播到容器启动且上下文照常可用() {
        CountDownLatch fired = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> threadName = new AtomicReference<String>();
        AtomicBoolean daemon = new AtomicBoolean();
        RuntimeException boom = new IllegalStateException("模拟索引检查内部的意外失败");

        AnnotationConfigApplicationContext context = null;
        try {
            try {
                context = contextWith(enabledProperties(),
                        new RecordingIndexService(fired, calls, threadName, daemon, boom));
            } catch (Throwable t) {
                Assert.fail("索引检查的失败绝不能传播到容器启动（RAG 不得成为启动的单点故障），"
                        + "实际抛出：" + t, t);
            }

            Assert.assertTrue(fired.await(FIRE_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                    "失败路径必须真的被执行过，否则本用例什么都没验证");
            Assert.assertEquals(calls.get(), 1, "启动检查只该触发一次");
            Assert.assertTrue(context.isActive(), "一次失败的索引检查之后，容器必须照常可用");
            Assert.assertNotNull(context.getBean(RagStartupIndexCheck.class),
                    "失败不该影响 bean 本身的可获取性");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("等待启动检查被中断", e);
        } finally {
            closeQuietly(context);
        }
    }

    /**
     * 未启用（{@code rag.enabled=false} 或没配 API Key）时<b>不派活</b>：
     * 连线程都不起，更不会去碰大模型。
     *
     * <p>两个 Key 来源都被显式清空，因此与本机的 {@code rag.properties} 内容无关 ——
     * 该文件在 {@code .gitignore} 里，可能含真实 Key。
     */
    @Test
    public void 未启用时不启动线程也不触发索引检查() {
        CountDownLatch fired = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> threadName = new AtomicReference<String>();
        AtomicBoolean daemon = new AtomicBoolean();

        RagProperties properties = new RagProperties();
        properties.setApiKeyFromEnv("");
        properties.setApiKeyFromFile("");
        Assert.assertFalse(properties.isEnabled(), "夹具前提：两份 Key 都为空时必须判定为未启用");

        AnnotationConfigApplicationContext context = null;
        try {
            context = contextWith(properties,
                    new RecordingIndexService(fired, calls, threadName, daemon, null));

            Assert.assertFalse(fired.await(QUIET_WINDOW_MS, TimeUnit.MILLISECONDS),
                    "未启用时不该起线程 —— 「不调度真实工作」不等于「调度了但立刻返回」");
            Assert.assertEquals(calls.get(), 0, "未启用时 rebuildIfNeeded 不该被调用");
            Assert.assertNull(threadName.get(), "未启用时连线程都不该存在");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("等待启动检查被中断", e);
        } finally {
            closeQuietly(context);
        }
    }

    /**
     * {@code rag.startup.check.enabled=false} 时<b>不派活</b>，但 RAG 本身仍是"已启用"。
     *
     * <p>这条钉的是测试套件的安全前提：测试上下文同样加载 {@code book-context.xml}，
     * 若开关无效，那么任何把真实 Key 配在 {@code rag.properties} 的开发者，
     * 跑一次 {@code mvn test} 就会静默产生真实 API 计费并写脏 {@code rag_document} 表。
     *
     * <p>与 {@link #未启用时不启动线程也不触发索引检查()} 的区别是<b>前提不同</b>：
     * 那条是"没配 Key"，这条是"配了 Key，但主动关掉启动检查"。两条都要求不起线程，
     * 但只有这一条能证明"开关本身有效"，而不是"恰好因为没 Key 所以没跑"。
     */
    @Test
    public void 关闭启动检查时不启动线程即使已配置APIKey() {
        CountDownLatch fired = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> threadName = new AtomicReference<String>();
        AtomicBoolean daemon = new AtomicBoolean();

        RagProperties properties = disabledStartupCheckProperties();
        Assert.assertTrue(properties.isEnabled(),
                "夹具前提：本用例要求 RAG 仍是「已启用」—— 否则它退化成与「未启用」用例同义");
        Assert.assertFalse(properties.isStartupCheckEnabled(),
                "夹具前提：开关必须读到 false");

        AnnotationConfigApplicationContext context = null;
        try {
            context = contextWith(properties,
                    new RecordingIndexService(fired, calls, threadName, daemon, null));

            Assert.assertFalse(fired.await(QUIET_WINDOW_MS, TimeUnit.MILLISECONDS),
                    "开关关闭时不该起线程，否则测试套件会真实调用大模型并写库");
            Assert.assertEquals(calls.get(), 0, "开关关闭时 rebuildIfNeeded 不该被调用");
            Assert.assertNull(threadName.get(), "开关关闭时连线程都不该存在");
            Assert.assertTrue(context.isActive(), "关闭启动检查不该影响容器自身的可用性");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("等待启动检查被中断", e);
        } finally {
            closeQuietly(context);
        }
    }

    // ==================== 夹具 ====================

    /**
     * 一个只注册三个 bean 的容器：{@link RagStartupIndexCheck} 本体，
     * 外加两个手工单例（索引服务的替身、配置）。{@code refresh()} 就是"容器启动"。
     */
    private static AnnotationConfigApplicationContext contextWith(RagProperties properties,
                                                                 IndexService indexService) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().registerSingleton("ragPropertiesForStartupCheck", properties);
        context.getBeanFactory().registerSingleton("indexServiceForStartupCheck", indexService);
        context.register(RagStartupIndexCheck.class);
        context.refresh();
        return context;
    }

    /** 启用的配置：只要 Key 非空且 {@code rag.enabled} 不为 false 即可，不触任何网络。 */
    private static RagProperties enabledProperties() {
        RagProperties properties = new RagProperties();
        properties.setApiKeyFromEnv("startup-check-test-key");
        // 必须显式打开：src/test/resources/rag.properties 默认把启动检查关掉（保护测试套件
        // 不误调真实 API 并写库）。若不在这里打开，"会被触发"那两条用例会变成永假的空断言 ——
        // 它们会以"没触发"为由失败，但读者会误以为是生产代码坏了。
        properties.setStartupCheckEnabled(true);
        return properties;
    }

    /**
     * 关掉开关的配置：Key 仍然有效（{@code rag.enabled} 为真），只关"启动时这一趟检查"。
     * 这正是测试套件整体的形态，用来证明该开关确实生效、且不会把 RAG 判定成"未启用"。
     */
    private static RagProperties disabledStartupCheckProperties() {
        RagProperties properties = new RagProperties();
        properties.setApiKeyFromEnv("startup-check-test-key");
        properties.setStartupCheckEnabled(false);
        return properties;
    }

    private static void closeQuietly(AnnotationConfigApplicationContext context) {
        if (context != null) {
            context.close();
        }
    }

    /**
     * {@link IndexService} 的替身：记录"被调用过 / 被调用几次 / 在什么线程上"，
     * 并可选地抛出一个异常。全部状态由构造参数持有，本类没有可变的静态或实例共享字段。
     */
    private static final class RecordingIndexService extends IndexService {

        private final CountDownLatch fired;
        private final AtomicInteger calls;
        private final AtomicReference<String> threadName;
        private final AtomicBoolean daemon;
        private final RuntimeException failure;

        private RecordingIndexService(CountDownLatch fired, AtomicInteger calls,
                                      AtomicReference<String> threadName, AtomicBoolean daemon,
                                      RuntimeException failure) {
            this.fired = fired;
            this.calls = calls;
            this.threadName = threadName;
            this.daemon = daemon;
            this.failure = failure;
        }

        @Override
        public IndexStats rebuildIfNeeded() {
            try {
                Thread self = Thread.currentThread();
                threadName.set(self.getName());
                daemon.set(self.isDaemon());
                calls.incrementAndGet();
                if (failure != null) {
                    throw failure;
                }
                // 与生产契约一致：无变化（这里是"什么都没做"）时返回 null
                return null;
            } finally {
                // 无论成功还是抛出都要放行等待方，否则失败用例会卡到超时、把失败原因掩盖掉
                fired.countDown();
            }
        }
    }
}
