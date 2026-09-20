package com.book.rag.llm;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.List;

/** 验证 FakeLlmClient 自身的确定性行为，后续任务的测试都依赖这些保证。 */
public class FakeLlmClientTest {

    @Test
    public void embed返回与输入等长的确定性伪向量() {
        FakeLlmClient client = new FakeLlmClient();
        List<double[]> vecs = client.embed(Arrays.asList("甲", "乙", "丙"));

        Assert.assertEquals(vecs.size(), 3);
        Assert.assertEquals(vecs.get(0).length, FakeLlmClient.DIM);
        // 同一文本重复调用结果一致
        Assert.assertEquals(client.embed(Arrays.asList("甲")).get(0)[0], vecs.get(0)[0]);
        // 不同文本得到不同向量，可用于断言顺序
        Assert.assertNotEquals(vecs.get(0)[0], vecs.get(1)[0]);
    }

    @Test
    public void embed空输入返回空列表() {
        FakeLlmClient client = new FakeLlmClient();
        Assert.assertTrue(client.embed(Arrays.asList()).isEmpty());
        Assert.assertTrue(client.embed(null).isEmpty());
    }

    /**
     * 与 {@link ZhipuLlmClient} 共享的严格 1:1 契约。
     * Task 3 会把返回的向量按位置 zip 回文档，所以两个实现的这一行为必须一致。
     */
    @Test
    public void embed空白与null混排时仍与输入等长且空白为零向量() {
        FakeLlmClient client = new FakeLlmClient();
        List<String> texts = Arrays.asList("甲", "", "乙", null, "   ", "丙");
        List<double[]> vecs = client.embed(texts);

        Assert.assertEquals(vecs.size(), texts.size(), "必须与输入等长，否则位置 zip 会错位");

        // 非空白位置：与单独调用同一文本得到的向量一致（真实、非退化）
        int[] nonBlank = {0, 2, 5};
        for (int index : nonBlank) {
            double[] vector = vecs.get(index);
            Assert.assertEquals(vector.length, FakeLlmClient.DIM);
            Assert.assertEquals(vector, client.embed(Arrays.asList(texts.get(index))).get(0),
                    "第 " + index + " 个向量应与单独 embed 该文本一致");
            Assert.assertFalse(isAllZero(vector), "非空白位置不应是零向量");
        }

        // 空白/null 位置：零向量
        int[] blank = {1, 3, 4};
        for (int index : blank) {
            Assert.assertEquals(vecs.get(index).length, FakeLlmClient.DIM);
            Assert.assertTrue(isAllZero(vecs.get(index)), "第 " + index + " 个应为零向量");
        }
    }

    private static boolean isAllZero(double[] vector) {
        for (int i = 0; i < vector.length; i++) {
            if (vector[i] != 0d) {
                return false;
            }
        }
        return true;
    }

    @Test
    public void chat返回设定回复并记录收到的messages() {
        FakeLlmClient client = new FakeLlmClient("初始回复");
        List<Message> messages = Arrays.asList(
                new Message("system", "你是助手"), new Message("user", "你好"));

        Assert.assertEquals(client.chat(messages), "初始回复");
        Assert.assertEquals(client.getCapturedCalls().size(), 1);
        Assert.assertEquals(client.lastChatMessages().size(), 2);
        Assert.assertEquals(client.lastChatMessages().get(0).getRole(), "system");
        Assert.assertEquals(client.lastChatMessages().get(1).getContent(), "你好");
    }

    @Test
    public void setChatResponse可切换回复() {
        FakeLlmClient client = new FakeLlmClient("旧");
        client.setChatResponse("新");
        Assert.assertEquals(client.chat(Arrays.asList(new Message("user", "q"))), "新");
    }

    @Test
    public void setChatThrows让chat抛异常以测试降级路径() {
        FakeLlmClient client = new FakeLlmClient();
        client.setChatThrows(new IllegalStateException("模拟失败"));
        try {
            client.chat(Arrays.asList(new Message("user", "q")));
            Assert.fail("应当抛出异常");
        } catch (IllegalStateException expected) {
            Assert.assertEquals(expected.getMessage(), "模拟失败");
        }
        // 异常调用也要被记录，便于断言降级时确实调用过 LLM
        Assert.assertEquals(client.getCapturedCalls().size(), 1);
    }

    @Test
    public void reset清空记录() {
        FakeLlmClient client = new FakeLlmClient();
        client.embed(Arrays.asList("甲"));
        client.chat(Arrays.asList(new Message("user", "q")));

        client.reset();

        Assert.assertTrue(client.getCapturedCalls().isEmpty());
        Assert.assertTrue(client.getCapturedEmbedInputs().isEmpty());
        Assert.assertTrue(client.lastChatMessages().isEmpty());
    }
}
