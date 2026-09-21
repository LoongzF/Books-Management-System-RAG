package com.book.rag.qa;

import com.book.domain.Book;
import com.book.rag.index.DocumentBuilder;
import com.book.rag.model.RagDocument;
import com.book.rag.model.Reference;
import com.book.rag.model.RetrievedDoc;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;

/**
 * {@link ReaderContextBuilder} 的测试 —— <b>本模块权限隔离的核心断言（spec §6.3）</b>。
 *
 * <p>隔离的判据是"送 LLM 的上下文里没有馆藏状态"，不是"输出里没有"。因此这里断言的是
 * {@link ReaderContextBuilder#buildContext(List)} 的<b>返回值</b>：
 * 它由 payload 过滤后生成，送进提示词的就是它。
 *
 * <p>所有断言只用方法内局部变量，不引入可变的实例字段 —— surefire 配置了
 * {@code parallel=methods} 且 TestNG 会复用同一个测试类实例，实例字段即共享状态。
 */
public class ReaderContextBuilderTest {

    /** 只读共享，ObjectMapper 配置完成后线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---------------- 核心：不泄露馆藏状态 ----------------

    @Test
    public void 读者上下文不包含馆藏状态字段() {
        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000001", "大雪中的山庄",
                        bookPayload(1, "一个关于雪与山庄的故事。")))));

        Assert.assertFalse(context.contains("state"),
                "读者上下文不得出现 state 键，实际：" + context);
        Assert.assertFalse(context.contains("馆藏状态"),
                "读者上下文不得出现馆藏状态字段，实际：" + context);
        Assert.assertFalse(context.contains("在馆"), "读者上下文不得出现在馆，实际：" + context);
        Assert.assertFalse(context.contains("已借出"), "读者上下文不得出现已借出，实际：" + context);
    }

    @Test
    public void 读者上下文不泄露已借出文档的状态() {
        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000002", "造彩虹的人",
                        bookPayload(0, "关于梦想与成长。")))));

        Assert.assertFalse(context.contains("已借出"), "state=0 的文档同样不得泄露，实际：" + context);
        Assert.assertFalse(context.contains("在馆"), "state=0 的文档同样不得泄露，实际：" + context);
    }

    @Test
    public void 读者上下文对含state字样的简介不做字符串替换() {
        // 若实现用 replace("state", "") 之类的字符串手术，这句简介会被改坏
        String introduction = "本书讨论 state 概念与 state machine 的实现。";
        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000003", "状态机",
                        bookPayload(1, introduction)))));

        Assert.assertTrue(context.contains(introduction),
                "简介里出现的 state 字样必须原样保留（剔除的是 JSON 键，不是字符串），实际：" + context);
        Assert.assertFalse(context.contains("馆藏状态"), "仍不得输出馆藏状态，实际：" + context);
    }

    @Test
    public void 读者上下文不渲染未登记的嵌套或同义状态字段() {
        // 第二道防线：渲染只认 payload 契约里的登记字段（见 AbstractContextBuilder 的 SPECS），
        // 因此"换个键名"或"藏进嵌套对象"都不会被透传出去。
        ObjectNode payload = (ObjectNode) json(bookPayload(1, "普通简介。"));
        payload.put("available", "在馆");
        ObjectNode nested = payload.putObject("extra");
        nested.put("state", 1);
        nested.put("shelfStatus", "已借出");

        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000004", "嵌套测试",
                        payload.toString()))));

        Assert.assertFalse(context.contains("state"), "嵌套 state 也不得出现，实际：" + context);
        Assert.assertFalse(context.contains("在馆"), "同义状态字段不得被透传，实际：" + context);
        Assert.assertFalse(context.contains("已借出"), "同义状态字段不得被透传，实际：" + context);
    }

    /**
     * 差分断言 —— 隔离判据的<b>机械化表述</b>：
     * 把 payload 里所有名为 {@code state} 的键（任意深度）挖掉，读者上下文必须<b>逐字不变</b>。
     *
     * <p>比"断言输出里没有'在馆'"强得多：后者既可能误判（简介正文里本就可以有"在馆"），
     * 也可能漏判（换了个渲染路径把 state 值混进去）。差分只问一件事 ——
     * 送 LLM 的上下文是否依赖于 state —— 这是不可能靠巧合满足的性质，
     * 也无法靠"把实现重述一遍"通过。
     *
     * <p>"两边都什么都没渲染"也会让差分相等，因此另有一个用例
     * {@link #差分断言的前提是公开字段确实被渲染()} 锚定公开字段确实进了上下文。
     */
    @Test
    public void 读者上下文不随state键的存在与取值改变() {
        for (String payload : stateBearingPayloads()) {
            String asIs = contextOf(payload);
            String stripped = contextOf(stripState(payload));

            Assert.assertEquals(asIs, stripped,
                    "读者上下文必须与 state 键无关，但抠掉 state 后变了。payload：" + payload);
            Assert.assertFalse(asIs.contains("state"), "实际：" + asIs);
            Assert.assertFalse(asIs.contains("馆藏状态"), "实际：" + asIs);
        }
    }

    /**
     * 差分断言的防空洞：上面那个用例里"抠掉 state 前后相等"也可能因为**什么都没渲染**而成立。
     * 这里用一份真实形状的 payload 锚定"公开字段确实进了上下文"，差分断言才不是空转。
     */
    @Test
    public void 差分断言的前提是公开字段确实被渲染() {
        String context = contextOf(bookPayload(1, "一个关于雪与山庄的故事。"));

        Assert.assertTrue(context.contains("东野圭吾"), context);
        Assert.assertTrue(context.contains("北京十月文艺出版社"), context);
        Assert.assertTrue(context.contains("9787530216835"), context);
        Assert.assertTrue(context.contains("一个关于雪与山庄的故事。"), context);
        Assert.assertFalse(context.contains("馆藏状态"), context);
    }

    private static String contextOf(String payload) {
        return new ReaderContextBuilder().buildContext(Collections.singletonList(
                retrieved(bookDoc("book:10000010", "差分测试", payload))));
    }

    /** 覆盖 state 键可能出现的各种位置与形态。 */
    private static List<String> stateBearingPayloads() {
        ObjectNode nestedInRegistered = (ObjectNode) json(bookPayload(1, "简介。"));
        nestedInRegistered.putObject("author").put("state", 1);
        nestedInRegistered.putObject("introduction").put("state", 0);

        ObjectNode synonymKey = (ObjectNode) json(bookPayload(1, "简介。"));
        synonymKey.put("available", "在馆");
        synonymKey.put("state_text", "已借出");

        ObjectNode deep = (ObjectNode) json(bookPayload(1, "简介。"));
        deep.putObject("extra").putObject("inner").put("state", 1);

        ObjectNode arrayState = (ObjectNode) json(bookPayload(1, "简介。"));
        arrayState.putArray("copyStates").add(1);

        ObjectNode nullState = (ObjectNode) json(bookPayload(1, "简介。"));
        nullState.putNull("state");

        ObjectNode stringState = (ObjectNode) json(bookPayload(1, "简介。"));
        stringState.put("state", "在馆");

        ObjectNode boolState = (ObjectNode) json(bookPayload(1, "简介。"));
        boolState.put("state", true);

        return Arrays.asList(
                bookPayload(1, "简介。"),          // state 在常规位置，取值 1
                bookPayload(0, "简介。"),          // 取值 0
                nestedInRegistered.toString(),      // 藏进已登记字段的容器里
                synonymKey.toString(),              // 换个键名
                deep.toString(),                    // 藏进未登记键的深层
                arrayState.toString(),              // 数组里的 state
                nullState.toString(),               // state 为 null
                stringState.toString(),             // state 是字符串
                boolState.toString(),               // state 是布尔
                MAPPER.createObjectNode().toString(),   // 完全没有 state 的 payload
                "{}",
                "{这不是合法 JSON",                 // 非法 payload
                "");                                // 空 payload
    }

    /**
     * 递归抠掉所有名为 {@code state} 的键，返回新 JSON。
     * 非法 JSON 原样返回（本来就解析不出 state）。
     */
    private static String stripState(String payload) {
        try {
            ObjectNode root = (ObjectNode) MAPPER.readTree(payload);
            removeStateRecursively(root);
            return root.toString();
        } catch (Exception e) {
            return payload;
        }
    }

    private static void removeStateRecursively(ObjectNode node) {
        node.remove("state");
        List<String> names = new ArrayList<String>();
        Iterator<String> it = node.fieldNames();
        while (it.hasNext()) {
            names.add(it.next());
        }
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child instanceof ObjectNode) {
                removeStateRecursively((ObjectNode) child);
            } else if (child != null && child.isArray()) {
                for (JsonNode item : child) {
                    if (item instanceof ObjectNode) {
                        removeStateRecursively((ObjectNode) item);
                    }
                }
            }
        }
    }

    @Test
    public void 读者上下文不透传嵌套在已登记字段里的状态对象() {
        // 最刁钻的一种：state 不是藏在无人认识的键下（那已被字段白名单挡住），
        // 而是藏在 author / introduction 这类**登记字段**的值里。
        // 若实现把对象值 toString 成 JSON 字面量，整个 {"state":1,...} 就会被拼进提示词。
        ObjectNode payload = (ObjectNode) json(bookPayload(1, "普通简介。"));
        ObjectNode author = payload.putObject("author");
        author.put("name", "东野圭吾");
        author.put("state", 1);
        payload.putObject("introduction").put("state", 0);

        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000008", "嵌套在登记字段里的状态",
                        payload.toString()))));

        Assert.assertFalse(context.contains("state"), "登记字段下的嵌套 state 同样不得出现，实际：" + context);
        Assert.assertFalse(context.contains("馆藏状态"), "实际：" + context);
        Assert.assertFalse(context.contains("在馆"), "实际：" + context);
        Assert.assertFalse(context.contains("已借出"), "实际：" + context);
        // 同一条 payload 里的标量字段照常呈现 —— 丢的只是不受契约约束的容器值
        Assert.assertTrue(context.contains("北京十月文艺出版社"), "标量字段不应受牵连，实际：" + context);
        Assert.assertTrue(context.contains("9787530216835"), "实际：" + context);
    }

    @Test
    public void 读者上下文保留简介里出现的在馆字样但不输出馆藏状态字段() {
        // 隔离的判据是"payload 的 state 字段没进提示词"，不是"字面上没有'在馆'二字"。
        // 简介里的"在馆"是读者端详情页本就公开的正文（spec §6.1），把它抹掉才是错的 ——
        // 与"不得用字符串替换剔除 state"是同一条道理。
        String introduction = "馆藏说明：本书可在馆内阅览，若已借出请到服务台预约。";
        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000009", "阅览须知",
                        bookPayload(1, introduction)))));

        Assert.assertTrue(context.contains(introduction),
                "简介正文必须原样保留，实际：" + context);
        Assert.assertFalse(context.contains("馆藏状态"),
                "保留的是正文，不是馆藏状态**字段**，实际：" + context);
        Assert.assertFalse(context.contains("state"), "实际：" + context);
    }

    @Test
    public void 读者上下文对缺少state的文档与非法payload都不出错() {
        List<RetrievedDoc> docs = new ArrayList<RetrievedDoc>();
        // 简介刻意不含 "state" 字样：本用例断言的是"上下文里没有 state 子串"，
        // 而"简介里的 state 字样必须原样保留"由另一个用例负责 —— 两者不可混在一处。
        ObjectNode noState = MAPPER.createObjectNode();
        noState.put("author", "某作者");
        noState.put("introduction", "这篇 payload 只有作者与简介两个字段。");
        docs.add(retrieved(bookDoc("book:10000005", "缺字段的书", noState.toString())));
        docs.add(retrieved(bookDoc("book:10000006", "坏 JSON 的书", "{这不是合法 JSON")));
        docs.add(retrieved(bookDoc("book:10000007", "空 payload 的书", null)));

        ReaderContextBuilder builder = new ReaderContextBuilder();
        String context = builder.buildContext(docs);

        Assert.assertTrue(context.contains("某作者"), "缺 state 时其余字段照常呈现，实际：" + context);
        Assert.assertTrue(context.contains("坏 JSON 的书"), "非法 payload 时回退到标题，实际：" + context);
        Assert.assertTrue(context.contains("空 payload 的书"), "payload 为空时回退到标题，实际：" + context);
        Assert.assertFalse(context.contains("state"), "实际：" + context);
        Assert.assertFalse(context.contains("null"), "不得把 null 字面量写进上下文，实际：" + context);
    }

    // ---------------- 实时状态：读者端结构性不参与（spec §4.3） ----------------

    /**
     * <b>本任务最强的一条隔离断言。</b>
     *
     * <p>spec §4.3 要求管理端实时查 {@code book_info} 取当期 {@code state} —— 那读者端呢？
     * 既然 {@code state} 对读者根本不可见，它就不该为这个字段查一次库。
     * 这条性质<b>没法靠"断言读者输出里没有在馆"来证明</b>：输出里本来就不该有，
     * 一个偷偷查了库、发现读者端用不上又把值丢掉的实现，输出与之逐字相同。
     *
     * <p>因此这里断言的是<b>类型层面做不到</b>：读者构建器的整条继承链上
     * 既没有可存放 {@link BookStateProvider} 的字段，也没有能接收它的方法。
     * 查询必须有一个 provider 实例才发得出去，而读者端连放它的地方都没有 ——
     * 于是"读者端不会发起实时查询"从一句承诺变成一条编译期与运行期都成立的结构事实。
     *
     * <p>遍历<b>整条继承链</b>（含 {@link AbstractContextBuilder}）而不是只看
     * {@code ReaderContextBuilder}：若将来有人图省事把 provider 挪进基类，读者端就会
     * 连人带权一起继承过来，正是这条断言要拦住的回归。
     */
    @Test
    public void 读者上下文构建器不持有也不接收实时状态读取口() {
        for (Class<?> type : typeChain(ReaderContextBuilder.class)) {
            for (Field field : type.getDeclaredFields()) {
                Assert.assertFalse(BookStateProvider.class.isAssignableFrom(field.getType()),
                        "读者端继承链上的 " + type.getSimpleName() + "." + field.getName()
                                + " 是实时状态读取口，读者端结构上不得持有它");
            }
            for (Method method : type.getDeclaredMethods()) {
                for (Class<?> parameter : method.getParameterTypes()) {
                    Assert.assertFalse(BookStateProvider.class.isAssignableFrom(parameter),
                            "读者端继承链上的 " + type.getSimpleName() + "." + method.getName()
                                    + " 能接收实时状态读取口，读者端结构上不得接收它");
                }
            }
        }

        // 钩子本身是基类的默认实现（恒返回 null），读者端没有覆写它 —— 覆写与否是
        // "读者端要不要查库"的唯一开关，这里把开关的位置也钉死。
        boolean overridden = false;
        for (Method method : ReaderContextBuilder.class.getDeclaredMethods()) {
            if ("currentState".equals(method.getName())) {
                overridden = true;
            }
        }
        Assert.assertFalse(overridden, "读者端不得覆写 currentState —— 它是实时查询的唯一入口");

        RetrievedDoc doc = retrieved(bookDoc("book:10000011", "大雪中的山庄", bookPayload(1, "普通简介。")));
        Assert.assertNull(new ReaderContextBuilder().currentState(doc.getDoc()),
                "未覆写的钩子必须返回 null（= 未知），调用方据此退回快照，不会去查任何库");
    }

    /**
     * 上一条断言的<b>行为侧对照</b>：同一批文档、同一个"当期值"，
     * 管理端会被实时值改写，读者端<b>逐字不变</b>，且读者端的执行不给
     * provider 增加任何一次调用。
     *
     * <p>先跑管理端把计数抬起来，是为了让"读者端零贡献"这句话有参照 ——
     * 若 provider 从来没被调用过，那个 0 说明不了任何事。
     */
    @Test
    public void 读者上下文对实时状态读取口零调用零影响() {
        List<RetrievedDoc> docs = Collections.singletonList(
                retrieved(bookDoc("book:10000012", "造彩虹的人", bookPayload(1, "一本关于梦想的小说。"))));

        ReaderContextBuilder reader = new ReaderContextBuilder();
        String readerBefore = reader.buildContext(docs);

        CountingBookStateProvider provider = new CountingBookStateProvider(0);
        AdminContextBuilder admin = new AdminContextBuilder();
        admin.setBookStateProvider(provider);
        String adminContext = admin.buildContext(docs);

        int callsAfterAdmin = provider.callCount();
        String readerAfter = reader.buildContext(docs);

        Assert.assertTrue(callsAfterAdmin > 0,
                "管理端确实发起了实时查询，否则本用例的对照无意义");
        Assert.assertTrue(adminContext.contains("已借出"),
                "管理端应被实时值（当期 0 = 已借出）改写，实际：" + adminContext);
        Assert.assertEquals(readerAfter, readerBefore,
                "读者上下文必须与实时状态读取口完全无关，实际发生了变化");
        Assert.assertEquals(provider.callCount(), callsAfterAdmin,
                "读者路径不得增加任何一次实时查询");
        Assert.assertFalse(readerAfter.contains("在馆"), "实际：" + readerAfter);
        Assert.assertFalse(readerAfter.contains("已借出"), "实际：" + readerAfter);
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

    /** 每次调用计数、固定返回同一个"当期值"的替身；只为测量"谁发起了查询"。 */
    private static final class CountingBookStateProvider implements BookStateProvider {

        private final Integer liveState;
        private final List<Long> calls = new ArrayList<Long>();

        private CountingBookStateProvider(Integer liveState) {
            this.liveState = liveState;
        }

        @Override
        public Integer currentState(long bookId) {
            calls.add(Long.valueOf(bookId));
            return liveState;
        }

        private int callCount() {
            return calls.size();
        }
    }

    // ---------------- 公开字段保留 ----------------

    @Test
    public void 读者上下文保留书名作者等可公开字段() {
        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(bookDoc("book:10000001", "大雪中的山庄",
                        bookPayload(1, "一个关于雪与山庄的故事。")))));

        Assert.assertTrue(context.contains("大雪中的山庄"), context);
        Assert.assertTrue(context.contains("东野圭吾"), context);
        Assert.assertTrue(context.contains("北京十月文艺出版社"), context);
        Assert.assertTrue(context.contains("一个关于雪与山庄的故事。"), context);
        Assert.assertTrue(context.contains("[1]"), "应带有序号，便于与引用列表对应，实际：" + context);
    }

    @Test
    public void 真实切块的payload经读者端过滤后仍保留公开字段且无馆藏状态() {
        Book book = new Book();
        book.setBookId(10000001L);
        book.setName("大雪中的山庄");
        book.setAuthor("东野圭吾");
        book.setPublish("北京十月文艺出版社");
        book.setIsbn("9787530216835");
        book.setClassId(9);
        book.setIntroduction("一个关于雪与山庄的故事。");
        book.setState(1);

        RagDocument doc = new DocumentBuilder().buildBooks(Collections.singletonList(book)).get(0);

        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(new RetrievedDoc(doc, 0.9d)));

        Assert.assertTrue(context.contains("东野圭吾"), context);
        Assert.assertTrue(context.contains("北京十月文艺出版社"), context);
        Assert.assertFalse(context.contains("state"), context);
        Assert.assertFalse(context.contains("在馆"), context);
        Assert.assertFalse(context.contains("已借出"), context);
    }

    @Test
    public void 分类文档以分类名呈现() {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("classId", 9);
        payload.put("className", "文学");

        String context = new ReaderContextBuilder().buildContext(
                Collections.singletonList(retrieved(classDoc("class:9", "文学", payload.toString()))));

        Assert.assertTrue(context.contains("文学"), context);
        Assert.assertFalse(context.contains("state"), context);
    }

    // ---------------- 系统提示词 ----------------

    @Test
    public void 读者系统提示词声明馆藏状态不可用() {
        String prompt = new ReaderContextBuilder().systemPrompt();

        Assert.assertTrue(prompt.contains("仅管理员"), "提示词须声明馆藏状态仅管理员可见，实际：" + prompt);
        Assert.assertTrue(prompt.contains("无法获知"), "提示词须声明读者无法获知馆藏状态，实际：" + prompt);
        Assert.assertTrue(prompt.contains("不得编造"), "提示词须约束不得编造，实际：" + prompt);
    }

    @Test
    public void 读者与管理员系统提示词不同() {
        Assert.assertFalse(new ReaderContextBuilder().systemPrompt()
                        .equals(new AdminContextBuilder().systemPrompt()),
                "两端视角不同，提示词必须不同");
    }

    // ---------------- 引用映射 ----------------

    @Test
    public void 读者引用映射含标题类型来源与得分() {
        RetrievedDoc doc = new RetrievedDoc(
                bookDoc("book:10000001", "大雪中的山庄", bookPayload(1, "简介。")), 0.87d);

        List<Reference> refs = new ReaderContextBuilder().buildReferences(Collections.singletonList(doc));

        Assert.assertEquals(refs.size(), 1);
        Assert.assertEquals(refs.get(0).getTitle(), "大雪中的山庄");
        Assert.assertEquals(refs.get(0).getDocType(), "book");
        Assert.assertEquals(refs.get(0).getSourceId(), 10000001L);
        Assert.assertEquals(refs.get(0).getScore(), 0.87d, 1e-9);
    }

    @Test
    public void 引用映射与上下文序号一一对应且容忍空元素() {
        RetrievedDoc first = new RetrievedDoc(
                bookDoc("book:10000001", "第一本", bookPayload(1, "甲")), 0.9d);
        RetrievedDoc second = new RetrievedDoc(
                bookDoc("book:10000002", "第二本", bookPayload(0, "乙")), 0.8d);

        ReaderContextBuilder builder = new ReaderContextBuilder();
        String context = builder.buildContext(Arrays.asList(first, second));
        List<Reference> refs = builder.buildReferences(Arrays.asList(first, second));

        Assert.assertTrue(context.contains("[1]"), context);
        Assert.assertTrue(context.contains("[2]"), context);
        Assert.assertEquals(refs.size(), 2);
        Assert.assertEquals(refs.get(1).getTitle(), "第二本");
        Assert.assertEquals(builder.buildReferences(null).size(), 0);
        Assert.assertEquals(builder.buildReferences(Collections.<RetrievedDoc>emptyList()).size(), 0);
    }

    @Test
    public void 空文档列表返回空字符串() {
        ReaderContextBuilder builder = new ReaderContextBuilder();

        Assert.assertEquals(builder.buildContext(null), "");
        Assert.assertEquals(builder.buildContext(Collections.<RetrievedDoc>emptyList()), "");
    }

    // ---------------- 测试夹具 ----------------

    private static com.fasterxml.jackson.databind.JsonNode json(String payload) {
        try {
            return MAPPER.readTree(payload);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 与 {@link DocumentBuilder} 产出的图书 payload 同构（字段名必须一致）。 */
    private static String bookPayload(int state, String introduction) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("bookId", 10000001L);
        node.put("author", "东野圭吾");
        node.put("publish", "北京十月文艺出版社");
        node.put("isbn", "9787530216835");
        node.put("introduction", introduction);
        node.put("language", "中文");
        node.put("price", "39.50");
        node.put("pubdate", "2015-01-01");
        node.put("classId", 9);
        node.put("pressmark", 13);
        node.put("state", state);
        return node.toString();
    }

    /**
     * 构造"生产环境会真实存在"的文档：{@code JdbcVectorStore} 对
     * title/content/payload/model/contentHash 均为 NOT NULL，替身不校验，故此处一律填满。
     */
    private static RagDocument bookDoc(String docId, String title, String payload) {
        return doc(docId, "book", sourceId(docId), title, payload);
    }

    private static RagDocument classDoc(String docId, String title, String payload) {
        return doc(docId, "class", sourceId(docId), title, payload);
    }

    private static RagDocument doc(String docId, String docType, long sourceId,
                                   String title, String payload) {
        RagDocument doc = new RagDocument();
        doc.setDocId(docId);
        doc.setDocType(docType);
        doc.setSourceId(sourceId);
        doc.setTitle(title);
        doc.setContent(title);
        doc.setPayload(payload);
        doc.setModel("embedding-3");
        doc.setContentHash("hash-" + docId);
        doc.setUpdatedAt(new Date());
        return doc;
    }

    private static long sourceId(String docId) {
        return Long.parseLong(docId.substring(docId.indexOf(':') + 1));
    }

    private static RetrievedDoc retrieved(RagDocument doc) {
        return new RetrievedDoc(doc, 0.9d);
    }
}
