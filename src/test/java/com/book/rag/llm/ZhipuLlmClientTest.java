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
    public void embed全为空白时仍返回等长零向量且不发请求() {
        ZhipuLlmClient client = newClient();
        List<double[]> vecs = client.embed(Arrays.asList("", "   ", null));

        // 严格 1:1：即使全部空白，长度也必须等于输入长度
        Assert.assertEquals(vecs.size(), 3);
        for (int i = 0; i < vecs.size(); i++) {
            Assert.assertEquals(vecs.get(i).length, 1024, "第 " + i + " 个向量维度错误");
            assertZeroVector(vecs.get(i), "第 " + i + " 个应为零向量");
        }
    }

    // ---------- 严格 1:1 契约回归（纯函数路径，不触网） ----------

    @Test
    public void 空白与null混排时reassemble保持位置对齐并填零向量() {
        List<String> texts = Arrays.asList("甲", "", "乙", null, "   ", "丙");
        List<double[]> apiVectors = Arrays.asList(
                new double[]{1d, 1d}, new double[]{2d, 2d}, new double[]{3d, 3d});

        List<double[]> result = ZhipuLlmClient.reassemble(texts, apiVectors, 2);

        // 卡片性：与输入等长
        Assert.assertEquals(result.size(), texts.size());
        // 非空白位置拿到真实向量，且顺序与输入一致
        Assert.assertEquals(result.get(0)[0], 1d);
        Assert.assertEquals(result.get(2)[0], 2d);
        Assert.assertEquals(result.get(5)[0], 3d);
        // 空白/null 位置是零向量
        assertZeroVector(result.get(1), "空串位置");
        assertZeroVector(result.get(3), "null 位置");
        assertZeroVector(result.get(4), "纯空白位置");
    }

    @Test
    public void reassemble全部非空白时等价于原样返回() {
        List<String> texts = Arrays.asList("甲", "乙");
        List<double[]> apiVectors = Arrays.asList(new double[]{1d}, new double[]{2d});

        List<double[]> result = ZhipuLlmClient.reassemble(texts, apiVectors, 1);

        Assert.assertEquals(result.size(), 2);
        Assert.assertEquals(result.get(0)[0], 1d);
        Assert.assertEquals(result.get(1)[0], 2d);
    }

    @Test
    public void reassemble向量条数不匹配时抛异常而不是静默错位() {
        List<String> texts = Arrays.asList("甲", "乙", "丙");
        List<double[]> tooFew = Arrays.asList(new double[]{1d}, new double[]{2d});
        try {
            ZhipuLlmClient.reassemble(texts, tooFew, 1);
            Assert.fail("条数不足时应抛出异常");
        } catch (IllegalStateException expected) {
            // 预期
        }

        List<String> twoTexts = Arrays.asList("甲", "乙");
        List<double[]> tooMany =
                Arrays.asList(new double[]{1d}, new double[]{2d}, new double[]{3d});
        try {
            ZhipuLlmClient.reassemble(twoTexts, tooMany, 1);
            Assert.fail("条数过多时应抛出异常");
        } catch (IllegalStateException expected) {
            // 预期
        }
    }

    @Test
    public void isBlank按契约判定null空串与纯空白() {
        Assert.assertTrue(ZhipuLlmClient.isBlank(null));
        Assert.assertTrue(ZhipuLlmClient.isBlank(""));
        Assert.assertTrue(ZhipuLlmClient.isBlank("   "));
        Assert.assertTrue(ZhipuLlmClient.isBlank("\t\n"));
        Assert.assertFalse(ZhipuLlmClient.isBlank("甲"));
        Assert.assertFalse(ZhipuLlmClient.isBlank(" 甲 "));
    }

    @Test
    public void nonBlankTexts只保留非空白且顺序不变() {
        List<String> valid = ZhipuLlmClient.nonBlankTexts(Arrays.asList("", "甲", null, "乙", "  "));
        Assert.assertEquals(valid.size(), 2);
        Assert.assertEquals(valid.get(0), "甲");
        Assert.assertEquals(valid.get(1), "乙");
    }

    @Test
    public void zeroVectors每个位置独立分配避免共享数组() {
        List<double[]> zeros = ZhipuLlmClient.zeroVectors(2, 3);
        Assert.assertEquals(zeros.size(), 2);
        Assert.assertEquals(zeros.get(0).length, 3);
        Assert.assertNotSame(zeros.get(0), zeros.get(1));

        zeros.get(0)[0] = 9d;
        Assert.assertEquals(zeros.get(1)[0], 0d, "修改一个零向量不应影响另一个");
    }

    private static void assertZeroVector(double[] vector, String message) {
        for (int i = 0; i < vector.length; i++) {
            Assert.assertEquals(vector[i], 0d, message + " 第 " + i + " 维非零：" + vector[i]);
        }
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
