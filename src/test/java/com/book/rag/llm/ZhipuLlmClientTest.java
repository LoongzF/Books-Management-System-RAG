package com.book.rag.llm;

import com.book.rag.config.RagProperties;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.List;

/** 不访问网络的边界行为测试；真实连通性由 ZhipuSmokeTest 负责。 */
public class ZhipuLlmClientTest {

    private ZhipuLlmClient newClient() {
        RagProperties props = new RagProperties();
        props.setApiKeyFromEnv("test-key-for-unit-test");
        props.setApiKeyFromFile("");
        return new ZhipuLlmClient(props);
    }

    @Test
    public void embed空列表直接返回空结果不发请求() {
        ZhipuLlmClient client = newClient();
        Assert.assertTrue(client.embed(Arrays.asList()).isEmpty());
        Assert.assertTrue(client.embed(null).isEmpty());
    }

    @Test
    public void embed全为空白字符串时直接返回空结果不发请求() {
        ZhipuLlmClient client = newClient();
        List<double[]> vecs = client.embed(Arrays.asList("", "   ", null));
        Assert.assertTrue(vecs.isEmpty());
    }

    @Test
    public void embed请求体含model与dimensions且绝不含encoding_format() {
        ZhipuLlmClient client = newClient();
        String body = client.buildEmbedBody(Arrays.asList("甲", "乙")).toString();

        Assert.assertTrue(body.contains("\"model\":\"embedding-3\""), "应带 model，实际：" + body);
        Assert.assertTrue(body.contains("\"dimensions\":1024"), "应带 dimensions，实际：" + body);
        Assert.assertTrue(body.contains("\"input\":[\"甲\",\"乙\"]"), "应带 input，实际：" + body);
        // 智谱对 encoding_format 参数返回 400，必须永不出现
        Assert.assertFalse(body.contains("encoding_format"), "绝不能传 encoding_format，实际：" + body);
    }
}
