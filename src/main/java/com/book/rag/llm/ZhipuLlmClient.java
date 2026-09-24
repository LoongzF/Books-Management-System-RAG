package com.book.rag.llm;

import com.book.rag.config.RagProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 智谱开放平台（GLM）的 {@link LlmClient} 实现。
 *
 * <p>鉴权使用 Bearer 原 Key；若 v4 接口族要求 JWT，改 {@link #buildAuthorization()} 即可。
 * 日志只输出脱敏后的 Key。
 */
@Component
public class ZhipuLlmClient implements LlmClient {

    private static final Log log = LogFactory.getLog(ZhipuLlmClient.class);

    private static final String PATH_EMBEDDINGS = "/embeddings";
    private static final String PATH_CHAT = "/chat/completions";

    private final RagProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public ZhipuLlmClient(RagProperties properties) {
        this.properties = properties;
        this.restTemplate = createRestTemplate(properties.getChatTimeoutMs());
        log.info("智谱客户端已初始化，apiBase=" + properties.getApiBase()
                + "，apiKey=" + properties.maskedApiKey()
                + "，chatModel=" + properties.getChatModel()
                + "，embeddingModel=" + properties.getEmbeddingModel());
    }

    /**
     * 构造带 UTF-8 请求体编码的 {@link RestTemplate}。包级可见，便于测试直接验证编码。
     *
     * <p><b>为什么必须显式加 UTF-8 转换器</b>：Spring 的 {@link StringHttpMessageConverter}
     * 默认字符集是 <b>ISO-8859-1</b>，而本项目所有请求体都是中文（图书简介、分类名、
     * 用户提问）。用默认值发送时，中文会被编成一串 {@code '?'}，而 U+00B7「·」
     * （见于「尤瓦尔·赫拉利」这类作者名）会被编成裸字节 {@code 0xB7} —— 后者不是合法的
     * UTF-8 起始字节，智谱按 UTF-8 解析请求体时直接返回
     * {@code 400 Invalid UTF-8 start byte 0xb7}，整个索引重建失败。
     *
     * <p>更阴险的是：不含「·」的文本<b>不会报错</b>，智谱照收并返回 1024 维向量 ——
     * 但那是「????????」的向量。语义已损坏却一路绿灯，比 400 危险得多。
     */
    static RestTemplate createRestTemplate(int timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        RestTemplate restTemplate = new RestTemplate(factory);
        // 插到首位：默认的 ISO-8859-1 转换器仍在列表里，必须让这个优先命中
        restTemplate.getMessageConverters()
                .add(0, new StringHttpMessageConverter(StandardCharsets.UTF_8));
        return restTemplate;
    }

    // ---------------- embed ----------------

    /**
     * 批量向量化，**严格 1:1**：返回列表长度恒等于 {@code texts.size()}，第 i 个向量对应第 i 个输入。
     *
     * <p>只有非空白文本会发给智谱（空白 input 会返回 400），返回的向量再按原位置装回；
     * 空白与 {@code null} 位置填零向量。零向量与任何向量的余弦相似度都是 0，
     * 因此空白文档永远不会被检索到（无害），同时保证调用方按位置 zip 时不会错位。
     */
    @Override
    public List<double[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return new ArrayList<double[]>();
        }

        List<String> validTexts = nonBlankTexts(texts);
        if (validTexts.isEmpty()) {
            // 全部为空白：不发请求，但仍返回与入参等长的零向量列表
            return zeroVectors(texts.size(), properties.getEmbeddingDim());
        }

        String url = properties.getApiBase() + PATH_EMBEDDINGS;
        JsonNode root = post(url, buildEmbedBody(validTexts));
        return reassemble(texts, parseEmbeddings(root, validTexts.size()), properties.getEmbeddingDim());
    }

    // ---------------- embed 的纯函数部分（包级可见，便于测试直接验证，不触网） ----------------

    /** 空白判定：{@code null}、空串、纯空白都算空白。 */
    static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    /** 过滤出可以发给智谱的非空白文本，顺序不变。 */
    static List<String> nonBlankTexts(List<String> texts) {
        List<String> valid = new ArrayList<String>();
        for (String text : texts) {
            if (!isBlank(text)) {
                valid.add(text);
            }
        }
        return valid;
    }

    /** 生成 {@code count} 个维度为 {@code dim} 的零向量；每个位置独立分配，避免调用方改到共享数组。 */
    static List<double[]> zeroVectors(int count, int dim) {
        List<double[]> zeros = new ArrayList<double[]>(count);
        for (int i = 0; i < count; i++) {
            zeros.add(new double[dim]);
        }
        return zeros;
    }

    /**
     * 把「只含非空白文本的向量」按 {@code texts} 的空白分布装回与入参等长的列表：
     * 非空白位置依次取 {@code nonBlankVectors}，空白（含 {@code null}）位置填零向量。
     *
     * <p>零向量与任何向量的余弦相似度都是 0，因此空白文档永远不会被检索到（无害），
     * 而位置对齐对调用方始终成立。纯函数，测试可直接验证。
     */
    static List<double[]> reassemble(List<String> texts, List<double[]> nonBlankVectors, int dim) {
        List<double[]> result = new ArrayList<double[]>(texts.size());
        int cursor = 0;
        for (String text : texts) {
            if (isBlank(text)) {
                result.add(new double[dim]);
            } else {
                if (cursor >= nonBlankVectors.size()) {
                    throw new IllegalStateException("非空白向量条数 " + nonBlankVectors.size()
                            + " 少于非空白文本条数，无法对齐");
                }
                result.add(nonBlankVectors.get(cursor));
                cursor++;
            }
        }
        if (cursor != nonBlankVectors.size()) {
            throw new IllegalStateException("非空白向量条数 " + nonBlankVectors.size()
                    + " 多于非空白文本条数 " + cursor + "，无法对齐");
        }
        return result;
    }

    /**
     * 构造 embeddings 请求体。**绝不能加 {@code encoding_format} 参数**，智谱会返回 400。
     * 包级可见，便于测试直接断言请求体内容。
     */
    ObjectNode buildEmbedBody(List<String> texts) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", properties.getEmbeddingModel());
        ArrayNode input = body.putArray("input");
        for (String text : texts) {
            input.add(text);
        }
        body.put("dimensions", properties.getEmbeddingDim());
        return body;
    }

    private List<double[]> parseEmbeddings(JsonNode root, int expectedSize) {
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            throw new IllegalStateException("embedding 响应缺少 data 数组：" + abbreviate(root));
        }

        List<JsonNode> items = new ArrayList<JsonNode>();
        for (JsonNode item : data) {
            items.add(item);
        }
        if (items.size() != expectedSize) {
            throw new IllegalStateException("embedding 响应条数 " + items.size()
                    + " 与请求条数 " + expectedSize + " 不一致：" + abbreviate(root));
        }

        // 按 index 排序，保证返回顺序与输入一致
        Collections.sort(items, new Comparator<JsonNode>() {
            @Override
            public int compare(JsonNode a, JsonNode b) {
                return a.path("index").asInt(0) - b.path("index").asInt(0);
            }
        });

        List<double[]> result = new ArrayList<double[]>(expectedSize);
        for (JsonNode item : items) {
            JsonNode embedding = item.path("embedding");
            if (!embedding.isArray()) {
                throw new IllegalStateException("embedding 响应项缺少 embedding 数组：" + abbreviate(item));
            }
            double[] vector = new double[embedding.size()];
            for (int j = 0; j < embedding.size(); j++) {
                vector[j] = embedding.get(j).asDouble();
            }
            result.add(vector);
        }
        return result;
    }

    // ---------------- chat ----------------

    @Override
    public String chat(List<Message> messages) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", properties.getChatModel());
        ArrayNode array = body.putArray("messages");
        if (messages != null) {
            for (Message message : messages) {
                ObjectNode node = array.addObject();
                node.put("role", message.getRole());
                node.put("content", message.getContent());
            }
        }

        String url = properties.getApiBase() + PATH_CHAT;
        JsonNode root = post(url, body);

        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.size() == 0) {
            throw new IllegalStateException("chat 响应缺少 choices：" + abbreviate(root));
        }
        JsonNode content = choices.get(0).path("message").path("content");
        if (content.isMissingNode() || content.isNull()) {
            throw new IllegalStateException("chat 响应缺少 message.content：" + abbreviate(root));
        }
        return content.asText();
    }

    // ---------------- HTTP ----------------

    private JsonNode post(String url, ObjectNode body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", buildAuthorization());

        HttpEntity<String> request = new HttpEntity<String>(body.toString(), headers);
        ResponseEntity<String> response;
        try {
            response = restTemplate.exchange(url, HttpMethod.POST, request, String.class);
        } catch (HttpStatusCodeException e) {
            // 智谱的 4xx/5xx 正文里带具体原因（哪个字段不合法），丢掉它就只剩一句无用的
            // "400 Bad Request"。这里把它带出来，否则线上排障无从下手。
            throw new IllegalStateException("智谱接口返回 " + e.getStatusCode().value()
                    + "，响应体：" + abbreviateText(e.getResponseBodyAsString()), e);
        }

        try {
            return objectMapper.readTree(response.getBody());
        } catch (Exception e) {
            throw new IllegalStateException("解析智谱响应失败：" + e.getMessage(), e);
        }
    }

    /** Bearer 原 Key。若实测返回 401，则改为 JWT。 */
    private String buildAuthorization() {
        return "Bearer " + properties.getApiKey();
    }

    private static String abbreviate(JsonNode node) {
        return abbreviateText(node == null ? "null" : node.toString());
    }

    private static String abbreviateText(String text) {
        if (text == null) {
            return "null";
        }
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }
}
