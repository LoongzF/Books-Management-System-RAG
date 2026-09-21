package com.book.rag.qa;

import com.book.rag.model.RagDocument;
import com.book.rag.model.Reference;
import com.book.rag.model.RetrievedDoc;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 双端 {@link ContextBuilder} 的共用渲染骨架。
 *
 * <h3>为什么要有这个类</h3>
 * 两端渲染逻辑必须逐字一致 —— 否则"读者端看到的比管理端少一点"就无从判断是<b>权限隔离</b>
 * 还是<b>实现分歧</b>。因此渲染循环只写一份，两端唯一的差异收敛到一个钩子
 * {@link #visiblePayload(JsonNode)}：管理端原样返回（含 {@code state}），
 * 读者端剔除 {@code state}。子类无法覆写 {@code buildContext}，差异不可能从别处漏出去。
 *
 * <h3>权限隔离的两道防线</h3>
 * <ol>
 *   <li><b>第一道</b>（spec §6.3 指定）：{@link #visiblePayload(JsonNode)} 在送 LLM 前从
 *       payload 里摘掉 {@code state} 键，读者端的实现见 {@code ReaderContextBuilder}。
 *       两端共用同一份骨架与同一份字段清单，唯一差异就是这个钩子 —— 管理端看得到馆藏状态、
 *       读者端看不到，正是 {@code AdminContextBuilderTest} 与 {@code ReaderContextBuilderTest}
 *       这对镜像用例所锚定的事实。</li>
 *   <li><b>第二道</b>：渲染是<b>白名单</b> —— 只认 {@link #SPECS} 里登记的键
 *       （即 payload 契约的全部键），且只渲染<b>标量值</b>。键名改写（如 {@code available}）、
 *       未登记的键、以及登记键下的容器值（{@code {"author":{"state":1}}}）都不会被透传出去。
 *       容器值一律跳过而非 {@code toString} —— 后者会把嵌套结构原样拼进提示词。</li>
 * </ol>
 *
 * <h3>字段渲染规则</h3>
 * <ul>
 *   <li>首行是标题（图书取 {@code 书名}、分类取 {@code 分类名}），随后一行是结构化字段；</li>
 *   <li>字段按 {@link #SPECS} 的固定顺序渲染，<b>该顺序覆盖 {@code DocumentBuilder} 写进
 *       payload 的全部键</b>；</li>
 *   <li>键在（过滤后的）payload 里<b>不存在</b>时整个字段省略，绝不渲染成
 *       {@code 馆藏状态：} 这样的空值行 —— 没有数据时什么都不写，是"不编造"的第一道防线；</li>
 *   <li>字段值一律压成单行并 trim，防止图书简介里的换行把提示词结构撑坏；</li>
 *   <li>payload 为空或非法 JSON 时只渲染标题，不抛异常（坏数据不该让整个提问失败）。</li>
 * </ul>
 *
 * <h3>白名单只能挡住"字段"，挡不住"正文"</h3>
 * 简介等**公开字段的文本内容**原样透出 —— 文本里出现"在馆"字样是正当的（读者端详情页本就
 * 展示简介，见 spec §6.1）。隔离的判据自始至终是"payload 的 {@code state} 字段没进提示词"，
 * 不是"提示词里没有'在馆'二字"。测试断言必须按这个判据写，否则会把正确实现判成失败。
 *
 * <p>无状态、线程安全。
 */
abstract class AbstractContextBuilder implements ContextBuilder {

    private static final Log log = LogFactory.getLog(AbstractContextBuilder.class);

    /** ObjectMapper 配置完成后线程安全，全类共用一个实例。 */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final String EMPTY = "";
    private static final String LINE_SEPARATOR = "\n";
    private static final String FIELD_SEPARATOR = "  ";
    private static final String LABEL_SEPARATOR = "：";

    /** 馆藏状态在 payload 中的键名，也是读者端唯一需要剔除的键（spec §6.3）。 */
    static final String STATE_KEY = "state";

    private static final String DOC_TYPE_BOOK = "book";
    private static final String DOC_TYPE_CLASS = "class";

    /** payload 中的 state 取值：1 = 在馆，0 = 已借出。 */
    private static final int STATE_ON_SHELF = 1;
    private static final int STATE_LENT_OUT = 0;

    /**
     * 字段渲染顺序：先标识与出版信息，再分类，最后是最长的简介。
     * 键名必须与 {@code DocumentBuilder} 写入 payload 的键名一致。
     */
    private static final List<FieldSpec> SPECS = Collections.unmodifiableList(Arrays.asList(
            new FieldSpec("bookId", "图书编号"),
            new FieldSpec("author", "作者"),
            new FieldSpec("publish", "出版社"),
            new FieldSpec("isbn", "ISBN"),
            new FieldSpec("language", "语言"),
            new FieldSpec("price", "价格"),
            new FieldSpec("pubdate", "出版日期"),
            new FieldSpec("className", "分类"),
            new FieldSpec("classId", "分类号"),
            new FieldSpec("pressmark", "索书号"),
            new FieldSpec(STATE_KEY, "馆藏状态"),
            new FieldSpec("introduction", "简介")));

    /**
     * 逐条渲染前的净化钩子：返回<b>本端可见</b>的 payload 树。
     * 默认原样返回；{@code ReaderContextBuilder} 覆写它剔除 {@link #STATE_KEY}。
     *
     * <p>传入的 {@code payload} 由 {@link #renderDoc} 每次从 JSON 文本重新解析，调用方独占它，
     * 因此实现可以<b>就地修改</b>（{@code ObjectNode.remove}）并返回同一个对象，无需深拷贝。
     *
     * @param payload 已解析的 payload 对象，调用方独占所有权，不会为 {@code null}
     */
    protected JsonNode visiblePayload(JsonNode payload) {
        return payload;
    }

    @Override
    public final String buildContext(List<RetrievedDoc> docs) {
        if (docs == null || docs.isEmpty()) {
            return EMPTY;
        }
        StringBuilder context = new StringBuilder();
        int index = 1;
        for (RetrievedDoc hit : docs) {
            if (hit == null || hit.getDoc() == null) {
                continue;
            }
            if (context.length() > 0) {
                context.append(LINE_SEPARATOR).append(LINE_SEPARATOR);
            }
            context.append(renderDoc(index, hit.getDoc()));
            index++;
        }
        return context.toString();
    }

    @Override
    public final List<Reference> buildReferences(List<RetrievedDoc> docs) {
        List<Reference> references = new ArrayList<Reference>();
        if (docs == null) {
            return references;
        }
        for (RetrievedDoc hit : docs) {
            if (hit == null || hit.getDoc() == null) {
                continue;
            }
            RagDocument doc = hit.getDoc();
            references.add(new Reference(doc.getTitle(), doc.getDocType(),
                    doc.getSourceId(), hit.getScore()));
        }
        return references;
    }

    // ---------------- 单条渲染 ----------------

    private String renderDoc(int index, RagDocument doc) {
        StringBuilder line = new StringBuilder();
        line.append("[").append(index).append("] ")
                .append(titleLabel(doc)).append(LABEL_SEPARATOR).append(oneLine(doc.getTitle()));

        JsonNode payload = parse(doc.getPayload());
        if (payload != null && payload.isObject()) {
            String fields = renderFields(visiblePayload(payload));
            if (!fields.isEmpty()) {
                line.append(LINE_SEPARATOR).append(fields);
            }
        }
        return line.toString();
    }

    /**
     * 只渲染"过滤后仍存在、值是标量且非空"的字段；缺了就整条省略，不写空标签。
     *
     * <p><b>容器值一律跳过，绝不 {@code toString} 成 JSON 字面量</b>：payload 契约里每个键的值
     * 都是标量，出现对象/数组说明它不受契约约束，其内部结构不可知。把
     * {@code {"name":"东野圭吾","state":1}} 原样拼进提示词，等于绕开字段白名单把嵌套的
     * {@code state} 送到模型眼前 —— 这是读者端唯一能绕过 {@code state} 剔除的路径。
     * 宁可少一个字段，也不透传不受约束的结构。
     */
    private static String renderFields(JsonNode visible) {
        StringBuilder fields = new StringBuilder();
        for (FieldSpec spec : SPECS) {
            JsonNode value = visible.get(spec.key);
            if (value == null || value.isNull() || !value.isValueNode()) {
                continue;
            }
            String rendered = STATE_KEY.equals(spec.key) ? stateText(value) : oneLine(value.asText());
            if (rendered.isEmpty()) {
                continue;
            }
            if (fields.length() > 0) {
                fields.append(FIELD_SEPARATOR);
            }
            fields.append(spec.label).append(LABEL_SEPARATOR).append(rendered);
        }
        return fields.toString();
    }

    /**
     * {@code state} 数值 → 中文。取值是索引时写进 payload 的整数，做的是查表而非推断；
     * 出现未知取值时如实呈现数字，<b>不臆造</b>成"在馆"或"已借出"。
     */
    private static String stateText(JsonNode value) {
        if (value.isIntegralNumber()) {
            int state = value.asInt();
            if (state == STATE_ON_SHELF) {
                return "在馆";
            }
            if (state == STATE_LENT_OUT) {
                return "已借出";
            }
        }
        return oneLine(value.asText());
    }

    private static String titleLabel(RagDocument doc) {
        if (DOC_TYPE_BOOK.equals(doc.getDocType())) {
            return "书名";
        }
        if (DOC_TYPE_CLASS.equals(doc.getDocType())) {
            return "分类名";
        }
        return "标题";
    }

    // ---------------- 工具 ----------------

    private static JsonNode parse(String payload) {
        if (payload == null || payload.trim().isEmpty()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readTree(payload);
        } catch (Exception e) {
            // 坏 payload 不该让提问失败：退回只渲染标题，读起来仍是有用的检索结果
            log.debug("payload 不是合法 JSON，仅渲染标题：" + e.getMessage());
            return null;
        }
    }

    private static String oneLine(String raw) {
        if (raw == null) {
            return EMPTY;
        }
        return raw.replaceAll("\\s+", " ").trim();
    }

    /** 一个字段的渲染规格。 */
    private static final class FieldSpec {

        private final String key;
        private final String label;

        private FieldSpec(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }
}
