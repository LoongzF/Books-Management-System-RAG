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
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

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
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getChatTimeoutMs());
        factory.setReadTimeout(properties.getChatTimeoutMs());
        this.restTemplate = new RestTemplate(factory);
        log.info("智谱客户端已初始化，apiBase=" + properties.getApiBase()
                + "，apiKey=" + properties.maskedApiKey()
                + "，chatModel=" + properties.getChatModel()
                + "，embeddingModel=" + properties.getEmbeddingModel());
    }

    // ---------------- embed ----------------

    /**
     * 批量向量化。空白字符串会被过滤（智谱对空 input 返回 400），因此返回列表的长度
     * 等于入参中**非空白**文本的条数，顺序与这些文本一致；入参全为空白时返回空列表。
     */
    @Override
    public List<double[]> embed(List<String> texts) {
        List<double[]> result = new ArrayList<double[]>();
        if (texts == null || texts.isEmpty()) {
            return result;
        }

        // 过滤空白字符串：智谱对空 input 会返回 400
        List<String> validTexts = new ArrayList<String>();
        for (String text : texts) {
            if (text != null && !text.trim().isEmpty()) {
                validTexts.add(text);
            }
        }
        if (validTexts.isEmpty()) {
            return result;
        }

        String url = properties.getApiBase() + PATH_EMBEDDINGS;
        JsonNode root = post(url, buildEmbedBody(validTexts));
        return parseEmbeddings(root, validTexts.size());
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
        ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, request, String.class);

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
        String text = node == null ? "null" : node.toString();
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }
}
