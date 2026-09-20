package com.book.rag.config;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.Properties;

/**
 * RAG 模块配置。默认从 classpath 下的 {@code rag.properties} 读取，
 * API Key 优先取环境变量 {@code ZHIPU_API_KEY}，未设置时回退到配置文件。
 *
 * <p>无参构造可安全用于单元测试；{@link #setApiKeyFromEnv} / {@link #setApiKeyFromFile}
 * 用于在测试中注入 Key，注入值覆盖构造时读到的值。
 */
@Component
public class RagProperties {

    private static final Log log = LogFactory.getLog(RagProperties.class);

    private static final String KEY_FILE = "rag.properties";
    private static final String ENV_API_KEY = "ZHIPU_API_KEY";

    private static final String DEFAULT_API_BASE = "https://open.bigmodel.cn/api/paas/v4";
    private static final String DEFAULT_EMBEDDING_MODEL = "embedding-3";
    private static final int DEFAULT_EMBEDDING_DIM = 1024;
    private static final String DEFAULT_CHAT_MODEL = "glm-4-flash";
    private static final int DEFAULT_CHAT_TIMEOUT_MS = 8000;
    private static final int DEFAULT_TOPK = 4;
    private static final int DEFAULT_HISTORY_MAX = 10;

    private final Properties fileProperties = new Properties();

    private String apiKeyFromEnv;
    private String apiKeyFromFile = "";

    public RagProperties() {
        loadFileProperties();
        this.apiKeyFromFile = orEmpty(fileProperties.getProperty("rag.api.key"));
        this.apiKeyFromEnv = orEmpty(System.getenv(ENV_API_KEY));
        log.debug("RAG 配置加载完成，apiKey=" + maskedApiKey() + "，enabled=" + isEnabled());
    }

    private void loadFileProperties() {
        InputStream in = null;
        try {
            in = RagProperties.class.getClassLoader().getResourceAsStream(KEY_FILE);
            if (in == null) {
                log.warn("classpath 下未找到 " + KEY_FILE + "，全部使用默认配置");
                return;
            }
            fileProperties.load(in);
        } catch (Exception e) {
            log.warn("读取 " + KEY_FILE + " 失败，全部使用默认配置：" + e.getMessage());
        } finally {
            closeQuietly(in);
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Exception ignored) {
                // 关闭失败无需处理
            }
        }
    }

    // ---------------- 测试/外部注入入口 ----------------

    public void setApiKeyFromEnv(String apiKey) {
        this.apiKeyFromEnv = orEmpty(apiKey);
    }

    public void setApiKeyFromFile(String apiKey) {
        this.apiKeyFromFile = orEmpty(apiKey);
    }

    // ---------------- 配置项 ----------------

    /** 环境变量优先；为空时回退到配置文件。可能返回空字符串，不会返回 null。 */
    public String getApiKey() {
        if (!apiKeyFromEnv.isEmpty()) {
            return apiKeyFromEnv;
        }
        return apiKeyFromFile;
    }

    /** {@code rag.enabled} 为 true 且 API Key 非空时才视为启用。 */
    public boolean isEnabled() {
        return Boolean.parseBoolean(getProperty("rag.enabled", "true")) && !getApiKey().isEmpty();
    }

    /** 脱敏后的 Key，仅可用于日志；长度不足 4 时全部隐藏。 */
    public String maskedApiKey() {
        String key = getApiKey();
        if (key.length() < 4) {
            return "****";
        }
        return key.substring(0, 4) + "****";
    }

    public String getApiBase() {
        return getProperty("rag.api.base", DEFAULT_API_BASE);
    }

    public String getEmbeddingModel() {
        return getProperty("rag.embedding.model", DEFAULT_EMBEDDING_MODEL);
    }

    public int getEmbeddingDim() {
        return getIntProperty("rag.embedding.dim", DEFAULT_EMBEDDING_DIM);
    }

    public String getChatModel() {
        return getProperty("rag.chat.model", DEFAULT_CHAT_MODEL);
    }

    public int getChatTimeoutMs() {
        return getIntProperty("rag.chat.timeout.ms", DEFAULT_CHAT_TIMEOUT_MS);
    }

    public int getTopK() {
        return getIntProperty("rag.retrieval.topk", DEFAULT_TOPK);
    }

    public int getHistoryMax() {
        return getIntProperty("rag.chat.history.max", DEFAULT_HISTORY_MAX);
    }

    // ---------------- 内部工具 ----------------

    private String getProperty(String key, String defaultValue) {
        String value = fileProperties.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        return value.trim();
    }

    private int getIntProperty(String key, int defaultValue) {
        String value = fileProperties.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            log.warn(KEY_FILE + " 中 " + key + "=" + value + " 不是合法整数，使用默认值 " + defaultValue);
            return defaultValue;
        }
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
