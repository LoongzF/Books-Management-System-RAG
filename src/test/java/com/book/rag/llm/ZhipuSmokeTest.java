package com.book.rag.llm;

import com.book.rag.config.RagProperties;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.List;

/**
 * 真实调用智谱 API 的连通性测试。
 * 未配置 ZHIPU_API_KEY 时自动跳过，不阻塞正常构建。
 */
public class ZhipuSmokeTest {

    @Test
    public void 真实embedding调用返回1024维向量() {
        RagProperties props = new RagProperties();
        if (!props.isEnabled()) {
            throw new SkipException("未配置 ZHIPU_API_KEY，跳过真实调用");
        }
        LlmClient client = new ZhipuLlmClient(props);
        List<double[]> vecs = client.embed(Arrays.asList("图书管理系统测试文本"));

        Assert.assertEquals(vecs.size(), 1);
        Assert.assertEquals(vecs.get(0).length, 1024);
    }
}
