package com.book.rag.llm;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.web.client.RestTemplate;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 回归测试：{@link ZhipuLlmClient} 必须以 <b>UTF-8</b> 编码请求体。
 *
 * <h3>为什么需要这个测试</h3>
 * Spring 的 {@code StringHttpMessageConverter} 默认字符集是 <b>ISO-8859-1</b>。
 * 用默认值发送中文请求体时：
 * <ul>
 *   <li>中文全部编成 {@code '?'}；</li>
 *   <li>U+00B7「·」（如作者「尤瓦尔·赫拉利」）编成裸字节 {@code 0xB7} ——
 *       不是合法 UTF-8 起始字节，智谱返回 {@code 400 Invalid UTF-8 start byte 0xb7}。</li>
 * </ul>
 *
 * <p>这个缺陷曾在真实环境导致整个索引重建失败，而<b>当时的连通性测试是通过的</b>：它只断言
 * "返回 1 条 1024 维向量"，不含「·」的文本被编成 {@code "????????"} 后智谱照收不误 ——
 * 语义已损坏却全程绿灯。所以本测试断言的是<b>请求字节</b>，不是"接口通不通"。
 *
 * <p>不需要网络与 API Key：只驱动消息转换器把请求体写进内存缓冲。
 */
public class ZhipuRequestEncodingTest {

    /** 与真实库中同形的正文：含中文与 U+00B7「·」。 */
    private static final String CHINESE_JSON =
            "{\"input\":[\"《人类简史》 作者：[以色列] 尤瓦尔·赫拉利 出版社：中信出版社\"]}";

    @Test
    public void 请求体必须按UTF8编码而非ISO8859_1() throws IOException {
        byte[] bytes = writeRequestBody(
                ZhipuLlmClient.createRestTemplate(8000), CHINESE_JSON);

        // 按 UTF-8 解回来必须与原文逐字相同。用 ISO-8859-1 编码时中文已变成 '?'，
        // 这里会得到替换字符而非原文，测试失败。
        Assert.assertEquals(new String(bytes, StandardCharsets.UTF_8), CHINESE_JSON,
                "请求体不是 UTF-8 —— 中文会被编成 '?'，U+00B7 会变成非法字节 0xB7");

        // 「·」必须是完整的 C2 B7，而不是被截断的裸 B7
        Assert.assertTrue(indexOf(bytes, new byte[]{(byte) 0xC2, (byte) 0xB7}) >= 0,
                "U+00B7 未编码为合法 UTF-8 序列 C2 B7");
    }

    /** 用客户端实际使用的 {@link RestTemplate} 写出请求体字节，不真的发请求。 */
    private static byte[] writeRequestBody(RestTemplate restTemplate, String json)
            throws IOException {
        for (HttpMessageConverter<?> converter : restTemplate.getMessageConverters()) {
            if (converter instanceof StringHttpMessageConverter
                    && converter.canWrite(String.class, MediaType.APPLICATION_JSON)) {
                Buffer buffer = new Buffer();
                ((StringHttpMessageConverter) converter)
                        .write(json, MediaType.APPLICATION_JSON, buffer);
                return buffer.bytes.toByteArray();
            }
        }
        throw new IllegalStateException(
                "RestTemplate 中找不到可写 APPLICATION_JSON 的 StringHttpMessageConverter");
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** 只收集请求体字节的最小 {@link HttpOutputMessage}。 */
    private static final class Buffer implements HttpOutputMessage {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override
        public OutputStream getBody() throws IOException {
            return bytes;
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }
    }
}
