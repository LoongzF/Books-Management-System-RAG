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
    /**
     * 连接与读取共用同一超时值。<b>取值必须容忍生成式接口的固有延迟</b>：
     * 实测 {@code glm-4-flash} 在本项目的提示词规模下单次约 2.4 秒起步，而连续提问下
     * 稳定升到 8.5–12.1 秒 —— <b>原来的 8 秒会让正常提问间歇性触发
     * {@code Read timed out}</b>，表现为用户看到"生成失败，以下是检索到的相关结果"。
     * 取 30 秒在观测到的最坏值（12.1 秒）之上留约 2.5 倍余量。
     * embedding 侧远快于此（通常 &lt;1 秒），故统一按 chat 的需要取值。
     */
    private static final int DEFAULT_CHAT_TIMEOUT_MS = 30000;
    private static final int DEFAULT_TOPK = 4;
    private static final int DEFAULT_HISTORY_MAX = 10;
    private static final boolean DEFAULT_STARTUP_CHECK_ENABLED = true;

    private final Properties fileProperties = new Properties();

    private String apiKeyFromEnv;
    private String apiKeyFromFile = "";

    /**
     * {@code null} = 尚未被 {@link #setStartupCheckEnabled} 显式覆盖，此时以
     * {@code rag.startup.check.enabled}（缺省 true）为准。三态而非布尔，是为了让
     * setter 能表达"我就是要覆盖文件里的值"，而不是"恰好等于默认值"。
     */
    private Boolean startupCheckEnabled;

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

    /**
     * 覆盖"启动时是否检查索引"（{@code rag.startup.check.enabled}）。
     *
     * <p>存在两个理由，都不是风格问题：
     * <ol>
     *   <li><b>测试套件必须能关掉它。</b>测试上下文同样加载 {@code book-context.xml}，
     *       于是 {@link com.book.rag.index.RagStartupIndexCheck} 会在每个加载该 XML 的测试类里
     *       启动一次真实索引检查。Key 配在 {@code rag.properties}（而不是只在环境变量里）时，
     *       它<b>会真的调大模型 API 并写 {@code rag_document} 表</b>，且因为异步 + 吞异常，
     *       既不失败也无提示。{@code src/test/resources/rag.properties} 把该开关置 false 来关掉它。</li>
     *   <li><b>需要覆盖的用例要能显式打开。</b>关掉之后，"启用时会触发检查"那条用例
     *       必须能反过来把开关打开，否则它会被环境配置弄成永真/永假的空断言。</li>
     * </ol>
     *
     * <p>之所以是 setter 而不是环境变量：环境变量无法在同一个 JVM 内按用例切换，
     * 而开关的正确性恰恰要用例来钉。
     */
    public void setStartupCheckEnabled(boolean enabled) {
        this.startupCheckEnabled = enabled;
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

    /**
     * 启动时是否异步检查一次索引（spec §5.1 / 验收标准 10）。
     *
     * <p>与 {@link #isEnabled()} 是<b>正交</b>的两个开关：{@code isEnabled()} 管"这个模块能不能用"，
     * 本开关只关掉"启动时那一趟自动检查"这一条路径 —— 管理端的"重建知识库"按钮不受它影响。
     * 因此测试套件可以整体关掉它，而不必清空 Key、也不必让 RAG 处于未启用状态。
     *
     * <p>显式 {@link #setStartupCheckEnabled} 优先于配置文件。
     */
    public boolean isStartupCheckEnabled() {
        if (startupCheckEnabled != null) {
            return startupCheckEnabled.booleanValue();
        }
        return Boolean.parseBoolean(getProperty("rag.startup.check.enabled",
                String.valueOf(DEFAULT_STARTUP_CHECK_ENABLED)));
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
