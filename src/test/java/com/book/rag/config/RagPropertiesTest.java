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
}
