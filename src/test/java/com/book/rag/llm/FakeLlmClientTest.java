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
