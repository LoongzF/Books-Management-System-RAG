package com.book.rag.index;

import com.book.rag.config.RagProperties;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 启动时的索引检查（spec §5.1 / 验收标准 10）：把 {@link IndexService#rebuildIfNeeded()}
 * 挂到容器启动路径上。
 *
 * <h3>为什么需要这个类</h3>
 * {@code rebuildIfNeeded()} 是 spec §5.1"启动时（异步）"那一分支的实现体，本身被单元测试覆盖，
 * 但在此之前它<b>没有任何生产调用者</b>：唯一的索引入口是管理端的"重建知识库"按钮，
 * 走的却是 {@code rebuildAll()}。后果是一个配好 Key、{@code rag_document} 为空的部署，
 * 页面会一直显示"0 篇文档"，直到有人想起来点一下按钮 ——
 * 验收标准 10（"应用重启 → 索引自动检查，无需人工干预"）不成立。
 *
 * <h3>三条硬约束（spec §5.1「关键约束」）</h3>
 * <ol>
 *   <li><b>异步</b>：本类在容器 refresh 期间被回调，绝不能在这里做网络调用 ——
 *       那等于让一次 8 秒起步的 embedding 请求挡住整个 WAR 的启动；</li>
 *   <li><b>异常吞掉仅记日志</b>：{@link IndexService#rebuildIfNeeded()} 自己已承诺不抛异常，
 *       这里再兜一层，任何逃逸的异常都只写日志，绝不冒泡回 Spring 的 refresh。
 *       API Key 未配、大模型服务不可用、网络不通，应用都必须照常启动（spec §9.1）；</li>
 *   <li><b>未启用时不派活</b>：{@code rag.enabled=false} 或没配 API Key 时<b>不启动线程</b>。
 *       "不调度真实工作"与"调度了但立刻返回"不是一回事 —— 后者每次启动都留一条容易被
 *       误读成"已经跑过"的日志，也让"到底跑没跑"要读两个类才能回答。</li>
 * </ol>
 *
 * <h3>为什么是 {@link InitializingBean} 而不是 {@code @PostConstruct}</h3>
 * 本项目<b>没有</b> JSR-250（{@code javax.annotation}）依赖：spring-context 4.2.2 把 jsr250-api
 * 标成 {@code optional}，实测 {@code import javax.annotation.PostConstruct} 在编译期就是
 * "程序包不存在"。{@code InitializingBean} 是 spring-beans 自带的接口，零新增依赖即可拿到
 * 同一个时机，且不必改 {@code book-context.xml} 去给一个被组件扫描的 bean 补 {@code init-method}。
 *
 * <h3>线程</h3>
 * 线程被<b>命名</b>（{@value #THREAD_NAME}）且是 {@code daemon}：命名让它在 jstack／线程转储里
 * 可辨认，daemon 让它<b>不可能</b>把 JVM 吊在退出流程里 —— 一个非守护线程即使容器已经停止
 * 也会让 Tomcat 的 shutdown 挂住。本类刻意<b>不</b>保存 {@code Thread} 引用去做 join / interrupt：
 * 启动检查是一次性的、自带超时的网络调用，为它引入生命周期管理（谁在何时打断它、中断后
 * 已写入的行怎么办）带来的复杂度远大于它解决的问题。
 *
 * <p>本类不读也不打印 {@code rag.api.key} —— 日志里只有索引统计与异常摘要。
 */
@Component
public class RagStartupIndexCheck implements InitializingBean {

    private static final Log log = LogFactory.getLog(RagStartupIndexCheck.class);

    /** 线程名：出现在 jstack／线程转储里，便于认出这是 RAG 的启动检查而不是某个连接池的线程。 */
    static final String THREAD_NAME = "rag-startup-index-check";

    private IndexService indexService;
    private RagProperties ragProperties;

    /** Spring 注入；两个都是必需依赖 —— 缺了它就没有"启动检查"这件事可言。 */
    @Autowired
    public void setIndexService(IndexService indexService) {
        this.indexService = indexService;
    }

    @Autowired
    public void setRagProperties(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    /**
     * 容器启动时被调用。这里<b>只做两件事</b>：判断启用状态、起一个守护线程。
     * 任何真正的索引工作都在那个线程里，因此本方法恒不阻塞、恒不抛异常。
     */
    @Override
    public void afterPropertiesSet() {
        if (!isEnabled()) {
            log.info("RAG 未启用（rag.enabled=false 或未配置 API Key），启动时不检查索引");
            return;
        }
        if (!isStartupCheckEnabled()) {
            log.info("rag.startup.check.enabled=false，启动时不检查索引"
                    + "（管理端「重建知识库」不受影响）");
            return;
        }

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runCheck();
            }
        }, THREAD_NAME);
        // 守护线程：绝不能因为一次索引检查把 JVM 或容器的关闭流程吊住
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 启动检查的全部工作。<b>吞掉一切</b>：启动路径上没有任何异常值得冒泡 ——
     * 冒泡的后果是 WAR 起不来，而 RAG 只是附加模块（spec §5.1、§9.1）。
     *
     * <p>兜的是 {@code Throwable} 而非 {@code Exception}：{@code NoClassDefFoundError} /
     * {@code StackOverflowError} 这类错误同样只该记一条日志。线程里抛出的未捕获异常虽然
     * 也不会传到 Spring，但它会走 {@code Thread.UncaughtExceptionHandler} 打到 stderr，
     * 看起来像主系统崩了 —— 这里把它收成一条普通 warn。
     */
    private void runCheck() {
        try {
            IndexStats stats = indexService.rebuildIfNeeded();
            if (stats == null) {
                // null 有三种来源，都是正常终局：未启用、无变化、失败（原因已记入 IndexStatus）
                log.info("启动时的索引检查完成：无需重建（未启用 / 语料未变 / 已失败，详见索引状态）");
            } else {
                log.info("启动时的索引检查完成，已增量重建：" + stats);
            }
        } catch (Throwable t) {
            log.warn("启动时的索引检查失败（不影响主系统功能）：" + summary(t));
        }
    }

    /** 未启用时连线程都不起 —— 见类注释第 3 条约束。 */
    private boolean isEnabled() {
        return ragProperties != null && ragProperties.isEnabled();
    }

    /**
     * {@code rag.startup.check.enabled}（缺省 true）。只关掉"启动时这一趟自动检查"，
     * 管理端「重建知识库」按钮走的是另一条路径，不受影响。
     *
     * <p>存在的理由是测试套件：测试上下文同样加载 {@code book-context.xml}，
     * 于是每个加载它的测试类都会启动一次真实索引检查。Key 配在 {@code rag.properties} 时
     * 那会真的调大模型并写库，而异步 + 吞异常让它既不失败也无提示。
     * 见 {@code src/test/resources/rag.properties}。
     */
    private boolean isStartupCheckEnabled() {
        return ragProperties == null || ragProperties.isStartupCheckEnabled();
    }

    /** 单行、限长的原因摘要（与 {@link IndexService} 同一取值）。<b>绝不记 API Key</b>。 */
    private static String summary(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        String text = message.replaceAll("\\s+", " ").trim();
        if (text.length() > 300) {
            return text.substring(0, 300) + "...";
        }
        return text;
    }
}
