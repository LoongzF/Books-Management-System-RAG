package com.book.rag.config;

import org.testng.Assert;
import org.testng.annotations.Test;

public class RagPropertiesTest {

    @Test
    public void 环境变量优先于配置文件() {
        RagProperties p = new RagProperties();
        p.setApiKeyFromEnv("env-key-for-test");
        p.setApiKeyFromFile("file-key");
        Assert.assertEquals(p.getApiKey(), "env-key-for-test");
    }

    @Test
    public void 环境变量为空时回退到配置文件() {
        RagProperties p = new RagProperties();
        p.setApiKeyFromEnv(null);
        p.setApiKeyFromFile("file-key");
        Assert.assertEquals(p.getApiKey(), "file-key");
    }

    @Test
    public void 两者都为空时判定为未启用() {
        RagProperties p = new RagProperties();
        p.setApiKeyFromEnv("");
        p.setApiKeyFromFile("");
        Assert.assertFalse(p.isEnabled());
    }

    @Test
    public void key脱敏不泄露完整值() {
        RagProperties p = new RagProperties();
        p.setApiKeyFromEnv("abcd1234567890secret");
        Assert.assertEquals(p.maskedApiKey(), "abcd****");
    }

    /**
     * 测试套件的安全前提（见 {@code src/test/resources/rag.properties}）：
     * 测试 classpath 里该开关必须是 false，否则配了真实 Key 的开发者跑 {@code mvn test}
     * 会静默产生真实 API 计费并写脏 {@code rag_document} 表。
     *
     * <p>这是对<b>测试资源文件本身</b>的断言 —— 它丢失或被人改回 true 时，本用例会红，
     * 而不是等到某天有人发现索引表被污染。
     */
    @Test
    public void 测试classpath下启动索引检查默认关闭() {
        RagProperties p = new RagProperties();
        Assert.assertFalse(p.isStartupCheckEnabled(),
                "src/test/resources/rag.properties 必须把 rag.startup.check.enabled 置为 false："
                        + "否则每个加载 book-context.xml 的测试类都会真实调用大模型并写库，"
                        + "而且异步 + 吞异常让它既不失败也无提示");
    }

    /** 显式 setter 优先于配置文件 —— 需要"已启用"前提的用例靠它把开关打开。 */
    @Test
    public void 显式设置的启动检查开关优先于配置文件() {
        RagProperties p = new RagProperties();
        p.setStartupCheckEnabled(true);
        Assert.assertTrue(p.isStartupCheckEnabled(),
                "setter 必须能覆盖配置文件，否则 RagStartupIndexCheckTest 的「会被触发」用例无法成立");
    }
}
