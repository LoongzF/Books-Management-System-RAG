package com.book.rag.qa;

import com.book.rag.model.RagDocument;
import com.book.rag.model.RetrievedDoc;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Collections;
import java.util.Date;

/**
 * RAG 可选协作者的<b>装配契约</b>测试（spec §9.1：RAG 的任何故障都不得影响主系统）。
 *
 * <h3>为什么需要这个类</h3>
 * "手工 {@code new} 一个不接依赖的构建器，断言它不 NPE"这类单元测试<b>拦不住</b>
 * 真实的故障形态：生产里没有 {@code new}，只有 Spring。如果可选依赖被标成
 * {@code @Autowired}（默认 {@code required = true}），装配缺失时抛异常的地方是
 * <b>上下文启动</b>（{@code NoSuchBeanDefinitionException}），而不是调用点 ——
 * 类注释里承诺的 {@code null} 兜底分支<b>永远走不到</b>，
 * 一个可选 RAG 增强的漏配会把整个 WAR 拖垮在启动阶段。
 *
 * <p>因此这里只断言一件事，且只有 Spring 能回答它：
 * <b>只注册这一个 bean、不给任何可选协作者，上下文必须能 refresh 成功</b>，
 * 并且拿到的 bean 在装配缺失下行为正确（退回快照 / 按"未知"返回）。
 *
 * <p>上下文就地构造、方法内局部变量持有，不引入可变的实例字段
 * （surefire {@code parallel = methods} 下 TestNG 复用同一个测试类实例）。
 * 不连数据库、不打真实 API。
 */
public class RagFailSoftWiringTest {

    /** 只读共享，ObjectMapper 配置完成后线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 缺失 {@link BookStateProvider} 时，管理端构建器必须能装配成功并退回索引快照。
     *
     * <p>断言 {@code refresh()} 不抛异常是这条用例的<b>核心</b>：把 setter 改回
     * {@code @Autowired}（required 默认 true）会让它在 refresh 处就炸掉，
     * 而 {@code buildContext} 那两行根本执行不到。
     */
    @Test
    public void 缺BookStateProvider时Spring仍能装配管理端构建器且退回索引快照() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(AdminContextBuilder.class);
        try {
            context.refresh();

            AdminContextBuilder builder = context.getBean(AdminContextBuilder.class);
            String rendered = builder.buildContext(Collections.singletonList(retrieved(bookDoc(1))));

            Assert.assertTrue(rendered.contains("馆藏状态：在馆"),
                    "未装配实时状态读取口时按索引快照渲染（绝不 NPE），实际：" + rendered);
        } finally {
            context.close();
        }
    }

    /**
     * 缺失 {@code JdbcTemplate} 时，实时状态读取口必须能装配成功、且查询按"未知"返回
     * {@code null}（调用方据此退回快照），而不是把异常抛给提问方。
     */
    @Test
    public void 缺JdbcTemplate时Spring仍能装配实时状态读取口且查询按未知返回() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(JdbcBookStateProvider.class);
        try {
            context.refresh();

            JdbcBookStateProvider provider = context.getBean(JdbcBookStateProvider.class);

            Assert.assertNull(provider.currentState(1L),
                    "没有 JdbcTemplate 时应按'未知'返回 null，而不是抛异常");
        } finally {
            context.close();
        }
    }

    // ---------------- 测试夹具 ----------------

    /** 与 {@code DocumentBuilder} 产出的图书 payload 同构（字段名必须一致）。 */
    private static RagDocument bookDoc(int state) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("bookId", 10000001L);
        payload.put("author", "东野圭吾");
        payload.put("publish", "北京十月文艺出版社");
        payload.put("isbn", "9787530216835");
        payload.put("introduction", "一个关于雪与山庄的故事。");
        payload.put("classId", 9);
        payload.put("state", state);

        RagDocument doc = new RagDocument();
        doc.setDocId("book:10000001");
        doc.setDocType("book");
        doc.setSourceId(10000001L);
        doc.setTitle("大雪中的山庄");
        doc.setContent("大雪中的山庄");
        doc.setPayload(payload.toString());
        doc.setModel("embedding-3");
        doc.setContentHash("hash-book:10000001");
        doc.setUpdatedAt(new Date());
        return doc;
    }

    private static RetrievedDoc retrieved(RagDocument doc) {
        return new RetrievedDoc(doc, 0.9d);
    }
}
