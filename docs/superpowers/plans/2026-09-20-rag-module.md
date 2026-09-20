# RAG 智能问答模块 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为现有图书管理系统新增独立的大模型 RAG 模块，提供检索、查阅、问答能力，管理端与读者端双端独立。

**Architecture:** 新建 `com.book.rag` 包，单向分层 `web → qa → {index, vector, llm} → config`。语料（14 图书 + 22 分类 = 36 篇）经智谱 `embedding-3` 向量化后存入新增的 MySQL 表 `rag_document`，检索用余弦相似度取 TopK=4，交 `glm-4-flash` 生成答案。`LlmClient` 与 `VectorStore` 两个接口是可测试接缝；`ContextBuilder` 是双端差异的唯一收敛点。

**Tech Stack:** Spring 4.2.2 (XML 配置) + Spring MVC + JdbcTemplate + JSP + Bootstrap 3 + TestNG 6.8.7 + Jackson 2.8.8 + 智谱 GLM API。**零新增 Maven 依赖**（复用 `RestTemplate` + `jackson-databind`）。

**Spec:** `docs/superpowers/specs/2026-09-20-rag-module-design.md`

## Global Constraints

- **Java 8 字节码**（`maven.compiler.source/target = 1.8`）——即使 JDK 是 21，代码不得使用 Java 9+ 语法（无 `var`、无 `List.of`、无 text block）
- **零新增 Maven 依赖** —— 只用 `RestTemplate`（spring-web 4.2.2）+ `jackson-databind 2.8.8`（已在 pom）
- **本地 Maven 仓库路径为 `D:/Repository`**（不是 `~/.m2/repository`）
- **API Key 绝不入库** —— 环境变量 `ZHIPU_API_KEY` 优先，`rag.properties` 兜底，后者加入 `.gitignore`
- **日志禁止打印 API Key**（脱敏为前 4 位 + `****`）
- **RAG 故障不得影响主系统** —— 所有异常在 RAG 边界内捕获；索引构建异步且不阻塞启动
- **双端隔离在服务端强制** —— 过滤发生在送 LLM 之前，不是输出后过滤
- 智谱 API Base：`https://open.bigmodel.cn/api/paas/v4`
- Embedding 维度 **1024**，模型 `embedding-3`；对话模型 `glm-4-flash`
- `book_info.name` 列是 **utf8mb3**，库默认 utf8mb4 —— 建新表用 utf8mb4 即可，跨表无 join

### 关键环境事实（已实测验证）

| 事实 | 值 | 验证方式 |
|---|---|---|
| MySQL 客户端路径 | `D:/MySQL/MySQL Server 8.0/bin/mysql.exe`（不在 PATH） | `ls` 确认 |
| 数据库连接 | `-uroot -p123456`，库 `library`，需 `--default-character-set=utf8mb4` | 实测查询成功 |
| 应用地址 | `http://localhost:9000`（context path `/`，非 `/book`） | 实测 HTTP 200 |
| 测试账号 | 管理员 `20170001`／读者 `1501014101`，密码均 `111111` | `library.sql` 种子 |
| `src/test` 目录 | **不存在，需创建**；无任何现有测试 | `ls` 确认 |
| 资源编译路径 | `src/main/resources` → `target/classes` → classpath | `target/classes/book-context.xml` 确认 |
| RAG Controller 归属 | 加进 `book-servlet.xml` 的 `com.book.web` 扫描（`/` 映射）；仅 `/api/**` 归 `rest-servlet.xml` | 实测 `/api/loginCheck` vs `/admin_main.html` |
| 本地依赖完整性 | jackson 2.8.8 / spring-web 4.2.2 / spring-test 4.2.2 / testng 6.8.7 均在 `D:/Repository` | 逐个 `ls` 确认 |

### 中文接口测试警告

本机 Git Bash 会把中文字面量参数转成 **GBK** 再发出，导致**假失败**。测试中文接口必须用显式 UTF-8 百分号编码：

```bash
# 错误（会被转成 GBK，服务端匹配不到）
curl -X POST --data-urlencode "question=有哪些书" http://localhost:9000/api/rag/ask

# 正确
curl -X POST --data-urlencode "question=%E6%9C%89%E5%93%AA%E4%BA%9B%E4%B9%A6" http://localhost:9000/api/rag/ask
```

判断是测试问题还是服务端问题：同样内容换 ASCII 若能成功，则问题在编码层。

---

## File Structure

**新建文件**

| 文件 | 职责 |
|---|---|
| `src/main/resources/rag.properties` | 配置（**加入 .gitignore**） |
| `src/main/resources/rag.properties.example` | 配置模板（入库） |
| `src/main/java/com/book/rag/config/RagProperties.java` | 配置读取，环境变量优先 |
| `src/main/java/com/book/rag/llm/LlmClient.java` | 接口（接缝①） |
| `src/main/java/com/book/rag/llm/ZhipuLlmClient.java` | 智谱 HTTP 调用，唯一外部耦合点 |
| `src/main/java/com/book/rag/vector/VectorStore.java` | 接口（接缝②） |
| `src/main/java/com/book/rag/vector/JdbcVectorStore.java` | MySQL 向量存取 |
| `src/main/java/com/book/rag/vector/CosineSimilarity.java` | 余弦相似度 |
| `src/main/java/com/book/rag/model/RagDocument.java` | 文档实体 |
| `src/main/java/com/book/rag/model/RetrievedDoc.java` | 检索结果（含 score） |
| `src/main/java/com/book/rag/model/RagAnswer.java` | 问答结果（answer + references） |
| `src/main/java/com/book/rag/model/Reference.java` | 引用来源 |
| `src/main/java/com/book/rag/index/DocumentBuilder.java` | 语料切块，content/payload 分离 |
| `src/main/java/com/book/rag/index/IndexService.java` | 建索引 / 增量重建 |
| `src/main/java/com/book/rag/index/IndexStats.java` | 单次重建的统计结果 |
| `src/main/java/com/book/rag/index/IndexStatus.java` | 知识库当前状态（供页面展示） |
| `src/main/java/com/book/rag/qa/ContextBuilder.java` | 接口，双端差异收敛点 |
| `src/main/java/com/book/rag/qa/AdminContextBuilder.java` | 管理端视角 |
| `src/main/java/com/book/rag/qa/ReaderContextBuilder.java` | 读者端视角 |
| `src/main/java/com/book/rag/qa/RagAnswerService.java` | 编排：检索 → 拼 prompt → 生成 |
| `src/main/java/com/book/rag/web/AdminRagController.java` | 管理端接口 + 权限校验 |
| `src/main/java/com/book/rag/web/ReaderRagController.java` | 读者端接口 + 权限校验 |
| `src/main/webapp/WEB-INF/jsp/admin_rag.jsp` | 管理端问答页 |
| `src/main/webapp/WEB-INF/jsp/reader_rag.jsp` | 读者端问答页 |
| `src/main/webapp/WEB-INF/jspf/navbar.jspf` | 共享导航片段 |
| `src/test/java/com/book/rag/...` | 测试（结构镜像主代码） |

**修改文件**

| 文件 | 改动 |
|---|---|
| `src/main/resources/book-context.xml` | 新增 `com.book.rag` 组件扫描（排除 `com.book.rag.web`） |
| `src/main/webapp/WEB-INF/book-servlet.xml` | 扫描 `com.book.rag.web` |
| `.gitignore` | 追加 `rag.properties` |
| 18 个 JSP | 导航栏改 include（Task 9） |

---

## Task 1: 配置基础设施 + LlmClient 接口 + 智谱鉴权实测

**这是最高风险的一步** —— 智谱鉴权方式（Bearer 原 key vs JWT）未确定，必须最先验证。

**Files:**
- Create: `src/main/resources/rag.properties`, `src/main/resources/rag.properties.example`
- Create: `src/main/java/com/book/rag/config/RagProperties.java`
- Create: `src/main/java/com/book/rag/llm/LlmClient.java`
- Create: `src/main/java/com/book/rag/llm/ZhipuLlmClient.java`
- Create: `src/test/java/com/book/rag/llm/FakeLlmClient.java`
- Create: `src/test/java/com/book/rag/llm/ZhipuSmokeTest.java`
- Modify: `.gitignore`

**Interfaces:**
- Consumes: 无（首个任务）
- Produces:
  - `RagProperties`：`isEnabled()`, `getApiKey()`, `getApiBase()`, `getEmbeddingModel()`, `getEmbeddingDim()`, `getChatModel()`, `getChatTimeoutMs()`, `getTopK()`, `getHistoryMax()`
  - `LlmClient`：`List<double[]> embed(List<String> texts)`, `String chat(List<Message> messages)`
  - `FakeLlmClient`：构造接收固定向量/回复，记录调用，供后续任务测试用

- [ ] **Step 1: 写配置文件**

`src/main/resources/rag.properties`：
```properties
rag.enabled=true
rag.api.key=
rag.api.base=https://open.bigmodel.cn/api/paas/v4
rag.embedding.model=embedding-3
rag.embedding.dim=1024
rag.chat.model=glm-4-flash
rag.chat.timeout.ms=8000
rag.retrieval.topk=4
rag.chat.history.max=10
```

`src/main/resources/rag.properties.example`（同样内容，但 `rag.api.key=` 留空并加注释说明用环境变量）

- [ ] **Step 2: 把 rag.properties 加入 .gitignore**

`.gitignore` 当前内容为：
```
.idea
target
```
追加一行 `rag.properties`（注意不要加 `rag.properties.example`）。

- [ ] **Step 3: 写配置读取类的失败测试**

`src/test/java/com/book/rag/config/RagPropertiesTest.java`：
```java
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
```

- [ ] **Step 4: 运行测试确认失败**

Run: `mvn -o test -Dtest=RagPropertiesTest`
Expected: 编译失败，`RagProperties` 类不存在

- [ ] **Step 5: 实现 RagProperties**

`src/main/java/com/book/rag/config/RagProperties.java` —— 注意 Java 8 语法，无 `var`。

要点：
- 构造时用 `RagProperties.class.getClassLoader().getResourceAsStream("rag.properties")` 加载，`Properties.load()` 读取
- `getApiKey()` 优先返回环境变量（构造时读 `System.getenv("ZHIPU_API_KEY")`），为空则返回文件值
- `isEnabled()`：`rag.enabled` 为 true **且** `getApiKey()` 非空，两者都满足才 true
- `maskedApiKey()`：取前 4 字符 + `"****"`，长度不足 4 时返回 `"****"`
- 提供 `setApiKeyFromEnv` / `setApiKeyFromFile` 供测试注入
- 各 getter 从 `Properties` 读取对应键，数值型用 `Integer.parseInt` 并给默认值

- [ ] **Step 6: 运行测试确认通过**

Run: `mvn -o test -Dtest=RagPropertiesTest`
Expected: 4 个测试 PASS

- [ ] **Step 7: 定义 LlmClient 接口与 Message**

`src/main/java/com/book/rag/llm/Message.java`：
```java
package com.book.rag.llm;

public class Message {
    private final String role;      // system | user | assistant
    private final String content;

    public Message(String role, String content) {
        this.role = role;
        this.content = content;
    }
    public String getRole() { return role; }
    public String getContent() { return content; }
}
```

`src/main/java/com/book/rag/llm/LlmClient.java`：
```java
package com.book.rag.llm;

import java.util.List;

public interface LlmClient {
    /** 批量向量化，返回顺序与输入一致 */
    List<double[]> embed(List<String> texts);

    /** 单轮对话生成，messages 首条应为 system */
    String chat(List<Message> messages);
}
```

- [ ] **Step 8: 实现 ZhipuLlmClient（先按 Bearer 原 key）**

`src/main/java/com/book/rag/llm/ZhipuLlmClient.java`：

要点：
- 构造接收 `RagProperties`，内部创建 `RestTemplate` 并设置超时（用 `SimpleClientHttpRequestFactory` 的 `setConnectTimeout` / `setReadTimeout`，值取 `getChatTimeoutMs()`）
- `embed`：POST `{base}/embeddings`，body 用 Jackson `ObjectMapper` 构造 `{"model":..,"input":texts,"dimensions":1024}`。
  **注意：绝不能传 `encoding_format` 参数**（智谱会返回 400）。过滤空字符串，若全部为空直接返回空列表。
  响应解析 `data[]` 数组，按 `index` 排序后取 `embedding` 转 `double[]`。
- `chat`：POST `{base}/chat/completions`，body `{"model":..,"messages":[...]}`。
  响应取 `choices[0].message.content`。
- 请求头：`Authorization: Bearer <apiKey>`，`Content-Type: application/json`
- **日志只打印 `properties.maskedApiKey()`**

- [ ] **Step 9: 写鉴权方式实测（smoke test）**

`src/test/java/com/book/rag/llm/ZhipuSmokeTest.java`：

```java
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
```

- [ ] **Step 10: 实测鉴权（需要 API Key）**

**这一步需要你提供 API Key。** 在 Git Bash 中执行：

```bash
export ZHIPU_API_KEY="你的key"
cd "D:/Myprogram/基于大模型RAG 的智能图书管理问答系统/Books-Management-System"
mvn -o test -Dtest=ZhipuSmokeTest
```

三种可能结果：

| 结果 | 含义 | 下一步 |
|---|---|---|
| PASS，返回 1024 维 | Bearer 原 key 可用 | 无需改动 |
| FAIL，HTTP 401 | v4 接口族要求 JWT | 执行 Step 11 |
| SkipException | Key 未生效 | 检查环境变量是否传进 Maven 进程 |

- [ ] **Step 11: （仅当 Step 10 返回 401）改走 JWT 鉴权**

智谱 key 格式为 `<id>.<secret>`。实现 JWT：
- header：`{"alg":"HS256","sign_type":"SIGN"}` → Base64URL
- payload：`{"api_key":"<id>","exp":<当前毫秒+3600000>,"timestamp":<当前毫秒>}` → Base64URL
- 用 `<secret>` 作 HMAC-SHA256 密钥签名（JDK 自带 `javax.crypto.Mac`，**无需新增依赖**）
- 拼接 `header.payload.signature`，作为 `Authorization: Bearer <jwt>`
- 加缓存：exp 未到期则复用，避免每次调用都签

改完重跑 Step 10，确认 PASS。

- [ ] **Step 12: 写 FakeLlmClient 供后续任务测试**

`src/test/java/com/book/rag/llm/FakeLlmClient.java`：
- 实现 `LlmClient`
- `embed`：返回确定性伪向量（如全部 0.1，或按文本 hash 生成），**不访问网络**
- `chat`：返回构造时传入的固定回复，并记录收到的 messages 到 `List<List<Message>> capturedCalls` 供断言
- 提供 `setChatResponse(String)` 供测试切换回复，`setChatThrows(Exception)` 供测试降级路径

- [ ] **Step 13: 提交**

```bash
git add src/main/resources/rag.properties.example src/main/java/com/book/rag src/test/java/com/book/rag .gitignore
git commit -m "feat(rag): 配置基础设施、LlmClient 接口与智谱客户端"
```

**注意**：`git add` 时**不要**加 `src/main/resources/rag.properties`（已在 .gitignore，但确认一下 `git status` 里没有它）。

---

## Task 2: 向量模型 + 余弦相似度 + 向量存储

**Files:**
- Create: `src/main/java/com/book/rag/model/RagDocument.java`
- Create: `src/main/java/com/book/rag/model/RetrievedDoc.java`
- Create: `src/main/java/com/book/rag/vector/CosineSimilarity.java`
- Create: `src/main/java/com/book/rag/vector/VectorStore.java`
- Create: `src/main/java/com/book/rag/vector/JdbcVectorStore.java`
- Create: `src/main/resources/rag-schema.sql`
- Test: `src/test/java/com/book/rag/vector/CosineSimilarityTest.java`
- Test: `src/test/java/com/book/rag/vector/InMemoryVectorStore.java`

**Interfaces:**
- Consumes: 无
- Produces:
  - `RagDocument`：字段 `docId, docType, sourceId, title, content, payload, embedding, dim, model, contentHash, updatedAt` + getter/setter
  - `RetrievedDoc`：字段 `RagDocument doc` + `double score`
  - `CosineSimilarity.cosine(double[] a, double[] b)` → `double`
  - `VectorStore`：`void upsert(RagDocument d)`, `void delete(String docId)`, `List<RagDocument> loadAll()`, `RagDocument findByDocId(String docId)`, `int count()`, `void deleteAll()`
  - `InMemoryVectorStore`：测试替身

- [ ] **Step 1: 写余弦相似度的失败测试**

`src/test/java/com/book/rag/vector/CosineSimilarityTest.java`：
```java
package com.book.rag.vector;

import org.testng.Assert;
import org.testng.annotations.Test;

public class CosineSimilarityTest {

    @Test
    public void 相同向量相似度为1() {
        double[] a = {1.0, 2.0, 3.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, a), 1.0, 1e-9);
    }

    @Test
    public void 正交向量相似度为0() {
        double[] a = {1.0, 0.0};
        double[] b = {0.0, 1.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), 0.0, 1e-9);
    }

    @Test
    public void 相反向量相似度为负1() {
        double[] a = {1.0, 2.0};
        double[] b = {-1.0, -2.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), -1.0, 1e-9);
    }

    @Test
    public void 零向量返回0而不是NaN() {
        double[] a = {0.0, 0.0};
        double[] b = {1.0, 2.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), 0.0, 1e-9);
    }

    @Test
    public void 都是零向量也返回0() {
        double[] a = {0.0, 0.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, a), 0.0, 1e-9);
    }

    @Test
    public void 维度不等时抛异常() {
        try {
            CosineSimilarity.cosine(new double[]{1.0}, new double[]{1.0, 2.0});
            Assert.fail("应当抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // 符合预期
        }
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `mvn -o test -Dtest=CosineSimilarityTest`
Expected: 编译失败，`CosineSimilarity` 不存在

- [ ] **Step 3: 实现 CosineSimilarity**

`src/main/java/com/book/rag/vector/CosineSimilarity.java`：
```java
package com.book.rag.vector;

public final class CosineSimilarity {

    private CosineSimilarity() {
    }

    public static double cosine(double[] a, double[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException(
                    "向量维度不一致: " + a.length + " vs " + b.length);
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;     // 零向量无方向，返回 0 而非 NaN
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
```

- [ ] **Step 4: 运行确认通过**

Run: `mvn -o test -Dtest=CosineSimilarityTest`
Expected: 6 个测试 PASS

- [ ] **Step 5: 写建表 SQL**

`src/main/resources/rag-schema.sql`：内容取 spec §4.1 的建表语句（`rag_document` 表，utf8mb4，`KEY idx_type`）。

同时在文件顶部加注释说明手动执行方式。

- [ ] **Step 6: 在数据库中建表**

```bash
"D:/MySQL/MySQL Server 8.0/bin/mysql.exe" -uroot -p123456 --default-character-set=utf8mb4 library < "src/main/resources/rag-schema.sql"
```

验证：
```bash
"D:/MySQL/MySQL Server 8.0/bin/mysql.exe" -uroot -p123456 -e "USE library; DESC rag_document;"
```
Expected: 输出 11 个字段定义

- [ ] **Step 7: 写模型类**

`RagDocument.java` / `RetrievedDoc.java` 按 Interfaces 中的字段定义，提供 getter/setter 与全参构造。注意 Java 8 语法。

- [ ] **Step 8: 定义 VectorStore 接口**

```java
package com.book.rag.vector;

import com.book.rag.model.RagDocument;
import java.util.List;

public interface VectorStore {
    void upsert(RagDocument doc);
    void delete(String docId);
    RagDocument findByDocId(String docId);
    List<RagDocument> loadAll();
    int count();
    void deleteAll();
}
```

- [ ] **Step 9: 写 JdbcVectorStore 的集成测试**

`src/test/java/com/book/rag/vector/JdbcVectorStoreTest.java`：
- 用 TestNG + `@SpringBootTest` 不适用（非 Boot），改用直接 `new JdbcTemplate(dataSource)` 构造
- 从 `ClassPathXmlApplicationContext("book-context.xml")` 取 dataSource，或直接 `new org.apache.commons.dbcp.BasicDataSource()` 手动配置
- 测试：`upsert` 后 `findByDocId` 往返一致；`count()` 正确；`loadAll()` 返回全部；`delete` 生效
- **每个测试用独立 docId 前缀，结束时清理**，避免污染真实数据

- [ ] **Step 10: 实现 JdbcVectorStore**

要点：
- `embedding` 列存 JSON 数组字符串，用 Jackson `ObjectMapper` 序列化 `double[]`
- `upsert` 用 MySQL 的 `INSERT ... ON DUPLICATE KEY UPDATE`（主键 `doc_id`）
- `loadAll` 只 `SELECT *`，反序列化 embedding
- 所有 SQL 用 `?` 占位符，不拼字符串

- [ ] **Step 11: 写 InMemoryVectorStore 测试替身**

`src/test/java/com/book/rag/vector/InMemoryVectorStore.java`：用 `HashMap<String, RagDocument>` 实现同一接口，供 Task 4 测试 `RagAnswerService` 用，**不连数据库**。

- [ ] **Step 12: 运行全部测试**

Run: `mvn -o test`
Expected: 全部 PASS

- [ ] **Step 13: 提交**

```bash
git add src/main/java/com/book/rag/model src/main/java/com/book/rag/vector src/main/resources/rag-schema.sql src/test/java/com/book/rag/vector
git commit -m "feat(rag): 向量模型、余弦相似度与 MySQL 向量存储"
```

---

## Task 3: 语料切块与索引构建

**Files:**
- Create: `src/main/java/com/book/rag/index/DocumentBuilder.java`
- Create: `src/main/java/com/book/rag/index/IndexService.java`
- Test: `src/test/java/com/book/rag/index/DocumentBuilderTest.java`

**Interfaces:**
- Consumes: `RagDocument`（Task 2）、`VectorStore`（Task 2）、`LlmClient`（Task 1）
- Produces:
  - `DocumentBuilder.buildBooks(List<Book>)` → `List<RagDocument>`（无 embedding，待填充）
  - `DocumentBuilder.buildClasses(List<ClassInfo>)` → `List<RagDocument>`
  - `IndexStats`：字段 `int inserted, updated, deleted, unchanged` + `boolean hasChanges()` + getter
  - `IndexStatus`：字段 `int docCount`、`String lastUpdated`、`String lastError` + getter/setter
  - `IndexService.rebuildAll()` → `IndexStats`
  - `IndexService.rebuildIfNeeded()` → `IndexStats` 或 null（无变化时）
  - `IndexService.getStatus()` → `IndexStatus`

- [ ] **Step 1: 写 DocumentBuilder 的失败测试**

`src/test/java/com/book/rag/index/DocumentBuilderTest.java`：

关键断言（**这是 content/payload 分离的核心验证**）：
```java
@Test
public void 图书content包含语义检索所需文本() {
    Book book = new Book();
    book.setBookId(10000006L);
    book.setName("人类简史");
    book.setAuthor("[以色列] 尤瓦尔·赫拉利");
    book.setPublish("中信出版社");
    book.setIsbn("9787508647357");
    book.setClassId(11);
    book.setIntroduction("十万年前，地球上至少有六种不同的人");

    RagDocument doc = new DocumentBuilder().buildBooks(
            Collections.singletonList(book)).get(0);

    Assert.assertTrue(doc.getContent().contains("人类简史"));
    Assert.assertTrue(doc.getContent().contains("尤瓦尔·赫拉利"));
    Assert.assertTrue(doc.getContent().contains("中信出版社"));
    Assert.assertEquals(doc.getDocType(), "book");
    Assert.assertEquals(doc.getSourceId(), 10000006L);
    Assert.assertEquals(doc.getDocId(), "book:10000006");
}

@Test
public void payload是合法JSON且含state字段() {
    // payload 须含 state（供管理端 ContextBuilder 使用）
}

@Test
public void contentHash在内容不变时稳定_内容变化时改变() {
    // 同一本书构建两次，hash 相同
    // 改 introduction 后，hash 不同
}

@Test
public void 分类文档使用class前缀() {
    // docId 形如 "class:9"
}
```

- [ ] **Step 2: 运行确认失败**

Run: `mvn -o test -Dtest=DocumentBuilderTest`
Expected: 编译失败

- [ ] **Step 3: 实现 DocumentBuilder**

要点：
- `content` 格式：`《书名》 作者：X 出版社：Y ISBN：Z 分类：C 简介：I`，**不含 state**（state 不进语义检索）
- `payload`：Jackson 序列化的 JSON，字段取 spec §4.3 全集，**含 `state`**
- `contentHash`：`MD5(content + payload)`，用 `java.security.MessageDigest`（JDK 自带），转 32 位小写 hex
- `docId`：`"book:" + bookId` / `"class:" + classId`
- `title`：书名 / 分类名
- **不设置 embedding**（由 IndexService 填充）
- 空值防护：`null` 字段用空字符串替代，避免 `"null"` 字面量进 content

- [ ] **Step 4: 运行确认通过**

Run: `mvn -o test -Dtest=DocumentBuilderTest`
Expected: PASS

- [ ] **Step 5: 实现 IndexService**

要点：
- 依赖：`JdbcTemplate`（读 `book_info`、`class_info`）、`VectorStore`、`LlmClient`、`RagProperties`
- `rebuildAll()` 流程：
  1. 读全部图书与分类 → `DocumentBuilder` 切块
  2. 载入现有索引 `vectorStore.loadAll()`，建 `docId → contentHash` 映射
  3. 比对：hash 相同 → unchanged（跳过，**不调 API**）；新增或 hash 不同 → 需 embedding
  4. 对需 embedding 的文档**分批**调 `llmClient.embed`（每批 ≤ 64 条，智谱上限）
  5. 逐条 `vectorStore.upsert`
  6. 删除源已不存在的 docId
  7. 返回 `IndexStats`
- `rebuildIfNeeded()`：无变化时返回 null，避免启动时无谓写库
- 异常处理：捕获后记录到 `IndexStatus.lastError`，**不向上抛**（保证不阻塞启动）
- **日志禁止打印 API Key**

- [ ] **Step 6: 建真实索引并验证 36 篇**

需要 API Key。配置环境变量后：

```bash
export ZHIPU_API_KEY="你的key"
mvn -o test -Dtest=IndexServiceSmokeTest
```

或写一个临时的 main 方法跑一次。验证：

```bash
"D:/MySQL/MySQL Server 8.0/bin/mysql.exe" -uroot -p123456 --default-character-set=utf8mb4 \
  -e "USE library; SELECT doc_type, COUNT(*) FROM rag_document GROUP BY doc_type;"
```
Expected: `book` 14 行，`class` 22 行，合计 36

- [ ] **Step 7: 验证增量重建不重复调 API**

再跑一次 `rebuildAll()`，`IndexStats` 应显示 `unchanged=36`、`inserted=0`、`updated=0`。

- [ ] **Step 8: 提交**

```bash
git add src/main/java/com/book/rag/index src/test/java/com/book/rag/index
git commit -m "feat(rag): 语料切块与索引增量构建"
```

---

## Task 4: 双端 ContextBuilder 与问答编排

**Files:**
- Create: `src/main/java/com/book/rag/model/RagAnswer.java`
- Create: `src/main/java/com/book/rag/model/Reference.java`
- Create: `src/main/java/com/book/rag/qa/ContextBuilder.java`
- Create: `src/main/java/com/book/rag/qa/AdminContextBuilder.java`
- Create: `src/main/java/com/book/rag/qa/ReaderContextBuilder.java`
- Create: `src/main/java/com/book/rag/qa/RagAnswerService.java`
- Test: `src/test/java/com/book/rag/qa/AdminContextBuilderTest.java`
- Test: `src/test/java/com/book/rag/qa/ReaderContextBuilderTest.java`
- Test: `src/test/java/com/book/rag/qa/RagAnswerServiceTest.java`

**Interfaces:**
- Consumes: `LlmClient`、`FakeLlmClient`（Task 1）、`VectorStore`、`InMemoryVectorStore`、`RetrievedDoc`（Task 2）
- Produces:
  - `Reference`：`title`, `docType`, `sourceId`, `score`
  - `RagAnswer`：`answer`, `List<Reference> references`, `boolean degraded`
  - `ContextBuilder`：`String systemPrompt()`, `String buildContext(List<RetrievedDoc>)`, `List<Reference> buildReferences(List<RetrievedDoc>)`
  - `RagAnswerService.answer(String question, List<Message> history, ContextBuilder builder)` → `RagAnswer`

- [ ] **Step 1: 写双端权限隔离的失败测试（本任务核心断言）**

`src/test/java/com/book/rag/qa/ReaderContextBuilderTest.java`：
```java
@Test
public void 读者上下文不包含馆藏状态字段() {
    // 构造一个 payload 含 "state":1 的 RetrievedDoc
    // ReaderContextBuilder.buildContext(docs) 的结果中
    // 断言：不包含 "state"、"在馆"、"已借出" 等字样
}

@Test
public void 读者上下文保留书名作者等可公开字段() {
    // 断言包含 书名、作者、出版社
}

@Test
public void 读者系统提示词声明馆藏状态不可用() {
    // 断言 systemPrompt 中含"不可用"或"仅管理员"的说明
}
```

`src/test/java/com/book/rag/qa/AdminContextBuilderTest.java`：
```java
@Test
public void 管理端上下文包含馆藏状态() {
    // 断言含 state 信息
}

@Test
public void 管理端系统提示词为管理员视角() {
    // 断言含"管理员"
}
```

- [ ] **Step 2: 运行确认失败**

Run: `mvn -o test -Dtest=ReaderContextBuilderTest,AdminContextBuilderTest`
Expected: 编译失败

- [ ] **Step 3: 实现双端 ContextBuilder**

`ContextBuilder` 接口：
```java
public interface ContextBuilder {
    String systemPrompt();
    String buildContext(List<RetrievedDoc> docs);
    List<Reference> buildReferences(List<RetrievedDoc> docs);
}
```

`AdminContextBuilder`：
- `systemPrompt()`：`"你是一名图书馆管理员助手，负责协助馆藏管理、采购分析与读者服务。回答需基于给定的检索片段，不得编造。若片段中没有相关信息，明确说明。"`
- `buildContext()`：保留 payload 全部字段（含 `state`），逐条格式化为 `[序号] 书名 / 作者 / 出版社 / 分类 / 馆藏状态 / 简介`
- `buildReferences()`：映射为 `Reference`

`ReaderContextBuilder`：
- `systemPrompt()`：`"你是一名图书馆读者服务助手，帮助读者找书、了解图书内容与获取推荐。回答需基于给定的检索片段，不得编造。**馆藏状态（在馆/已借出）你无法获知，若读者询问请说明该信息仅管理员可见。**"`
- `buildContext()`：**从 JSON 中剔除 `state` 键后再格式化**，不输出任何馆藏状态
- `buildReferences()`：同管理端

实现要点：剔除 state 用 Jackson 的 `ObjectNode.remove("state")`，不靠字符串替换（避免误伤简介里出现的 "state" 字样）。

- [ ] **Step 4: 运行确认通过**

Run: `mvn -o test -Dtest=ReaderContextBuilderTest,AdminContextBuilderTest`
Expected: PASS

- [ ] **Step 5: 写 RagAnswerService 的失败测试**

`src/test/java/com/book/rag/qa/RagAnswerServiceTest.java`：

用 `FakeLlmClient` + `InMemoryVectorStore`，**不打真实 API、不连数据库**：
```java
@Test
public void 正常路径返回答案与引用() {
    // 预置 2 个文档 → 提问 → 断言 answer 非空且 references 有 2 项
}

@Test
public void 生成失败时降级返回检索结果() {
    // FakeLlmClient.setChatThrows(new RuntimeException("模拟失败"))
    // 断言：degraded == true，且 references 仍非空
}

@Test
public void 知识库为空时返回明确提示() {
    // 空 store → 断言提示"知识库未构建"
}

@Test
public void 历史超过上限时截断到最近10轮() {
    // 传 15 轮历史 → 断言送往 LLM 的 messages 中历史不超过 10 轮
}

@Test
public void 检索按相似度降序取TopK() {
    // 预置 6 个文档，topk=4 → 断言只返回 4 项且按 score 降序
}
```

- [ ] **Step 6: 运行确认失败**

Run: `mvn -o test -Dtest=RagAnswerServiceTest`
Expected: 编译失败

- [ ] **Step 7: 实现 RagAnswerService**

流程（对应 spec §5.2）：
1. `vectorStore.loadAll()`，空则返回"知识库未构建，请联系管理员"（`degraded=false`，references 空）
2. `llmClient.embed(单元素列表[question])` 得 query 向量
3. 遍历全部文档算 `CosineSimilarity.cosine` → 按 score 降序 → 取 `topK`
4. `builder.buildContext(topDocs)` 拼 system + context + 历史（截断至 `historyMax` 轮）+ 当前问题
5. `llmClient.chat(messages)`
6. 成功 → `RagAnswer(answer, references, false)`
7. `chat` 抛异常 → **降级**：`RagAnswer("生成失败，以下是检索到的相关结果：", references, true)`
8. `embed` 抛异常 → `RagAnswer("检索服务暂不可用，请稍后重试", 空列表, true)`

**`degraded` 语义统一定义**：`degraded == true` 表示 **答案不是由大模型生成的**（无论是生成失败还是检索失败）。前端据此显示"降级"提示样式。
- 正常生成 → `false`
- 生成失败降级 → `true`
- 检索失败 → `true`
- 知识库为空 → `false`（这是正常状态提示，非故障）


- [ ] **Step 8: 运行确认通过**

Run: `mvn -o test -Dtest=RagAnswerServiceTest`
Expected: 全部 PASS，含降级路径

- [ ] **Step 9: 提交**

```bash
git add src/main/java/com/book/rag/model/RagAnswer.java src/main/java/com/book/rag/model/Reference.java src/main/java/com/book/rag/qa src/test/java/com/book/rag/qa
git commit -m "feat(rag): 双端上下文构建与问答编排（含降级）"
```

---

## Task 5: Spring 装配 + 双端 Controller（含权限校验）

**Files:**
- Create: `src/main/java/com/book/rag/web/AdminRagController.java`
- Create: `src/main/java/com/book/rag/web/ReaderRagController.java`
- Modify: `src/main/resources/book-context.xml`
- Modify: `src/main/webapp/WEB-INF/book-servlet.xml`

**Interfaces:**
- Consumes: `RagAnswerService`、`AdminContextBuilder`、`ReaderContextBuilder`、`IndexService`、`RagProperties`
- Produces: HTTP 接口
  - `POST /api/rag/admin/ask` — 参数 `question`
  - `GET /api/rag/admin/references` — 返回最近引用的 JSON
  - `POST /api/rag/admin/rebuild` — 重建知识库
  - `GET /api/rag/admin/status` — 知识库状态
  - `POST /api/rag/reader/ask` — 参数 `question`
  - `GET /api/rag/reader/status`

- [ ] **Step 1: 在 book-context.xml 注册扫描**

在现有两个 `<context:component-scan>` 后追加：
```xml
<!-- RAG 模块：Service 层组件。排除 web 包，Controller 由 DispatcherServlet 扫描 -->
<context:component-scan base-package="com.book.rag">
    <context:exclude-filter type="regex" expression="com\.book\.rag\.web\..*"/>
</context:component-scan>
```

- [ ] **Step 2: 在 rest-servlet.xml 注册 Controller 扫描**

在 `src/main/webapp/WEB-INF/rest-servlet.xml` 现有 `com.book.web` 扫描块后追加：
```xml
<context:component-scan base-package="com.book.rag.web"/>
```

**不修改 `book-servlet.xml`**（RAG 的 Controller 不属于它）。

**为什么是 rest 而不是 book**（已实测验证，非推测）：

| 实测 | 结果 | 结论 |
|---|---|---|
| `GET /api/zzz_nonexistent` | 返回 **Tomcat 错误页**，不是应用的 `404.jsp` | 由 `rest` servlet 处理 —— 它**没有配置视图解析器** |
| `GET /api/css/bootstrap.min.css` | 404 | `rest` 无 `mvc:resources` |
| `GET /css/bootstrap.min.css` | 200 | 由 `book` servlet 处理 |

`/api/` 在 Tomcat 中按**前缀路径映射**生效，匹配 `/api/*`。

**由此推出两条硬约束**（务必遵守，否则接口会 500）：
1. RAG 的 Controller **必须**放在 `com.book.rag.web`，由 `rest-servlet.xml` 扫描
2. `rest` servlet **没有视图解析器**，所以 RAG 的**所有**方法必须标注 `@ResponseBody` **返回 JSON**，绝不能返回视图名（如 `new ModelAndView("admin_rag")`）—— 那样会因找不到解析器而报错。页面跳转由前端 `window.location` 完成。

- [ ] **Step 3: 实现 AdminRagController**

要点：
- `@Controller` + `@RequestMapping("/api/rag/admin")`
- **权限校验**：每个方法开头取 `request.getSession().getAttribute("admin")`，为 null 则返回 `{"stateCode":"403","msg":"请先登录"}`（用 `@ResponseBody` 返回 JSON）
- `ask`：读 `question` 参数 → 取 session 中的历史（key 如 `rag_history_admin`）→ 调 `RagAnswerService` → 追加本轮问答到 session 历史 → 返回 JSON
- `rebuild`：调 `IndexService.rebuildAll()`，返回统计
- `status`：调 `IndexService.getStatus()`
- **若 `ragProperties.isEnabled()` 为 false，所有方法返回 `{"stateCode":"503","msg":"智能问答未启用"}`**
- 全部返回 `@ResponseBody` JSON（`Map<String,Object>` 或专用 DTO，Jackson 自动序列化）

- [ ] **Step 4: 实现 ReaderRagController**

同构，但：
- `@RequestMapping("/api/rag/reader")`
- 校验 `session.readercard`（**不是 admin**）
- 历史 key 用 `rag_history_reader`
- **使用 `ReaderContextBuilder`**
- **无 `rebuild` 接口**（读者不能重建知识库）

- [ ] **Step 5: 重启应用验证装配成功**

```bash
# 停掉旧进程后
mvn tomcat7:run
```
Expected: 启动日志无 Bean 创建异常，`HttpSession` 正常

- [ ] **Step 6: curl 验证权限隔离（核心验收）**

```bash
# 未登录访问管理端 RAG → 应被拒绝
curl -s -X POST --data "question=test" http://localhost:9000/api/rag/admin/ask
# Expected: {"stateCode":"403",...}

# 读者身份访问管理端 RAG → 应被拒绝（关键！）
curl -s -c ck.txt -X POST -d "id=1501014101&passwd=111111" http://localhost:9000/api/loginCheck
curl -s -b ck.txt -X POST --data "question=test" http://localhost:9000/api/rag/admin/ask
# Expected: {"stateCode":"403",...}

# 读者身份访问读者端 RAG → 应成功
curl -s -b ck.txt -X POST --data "question=test" http://localhost:9000/api/rag/reader/ask
# Expected: 正常 JSON 响应
```

- [ ] **Step 7: 提交**

```bash
git add src/main/java/com/book/rag/web src/main/webapp/WEB-INF/book-context.xml src/main/webapp/WEB-INF/rest-servlet.xml
git commit -m "feat(rag): 双端 REST 接口与 session 权限校验"
```

---

## Task 6: 双端问答页面

**Files:**
- Create: `src/main/webapp/WEB-INF/jsp/admin_rag.jsp`
- Create: `src/main/webapp/WEB-INF/jsp/reader_rag.jsp`

**Interfaces:**
- Consumes: Task 5 的 HTTP 接口
- Produces: 两个可访问的页面

- [ ] **Step 1: 实现 admin_rag.jsp**

结构参照 spec §7.1。要点：
- 复用现有页面的 Bootstrap/jQuery 引用方式（`css/bootstrap.min.css`、`js/jquery-3.2.1.js`、`js/bootstrap.min.js`）
- 左侧对话区（消息列表 + 输入框 + 提问按钮），右侧引用区
- AJAX 调 `/api/rag/admin/ask`，`contentType: 'application/x-www-form-urlencoded; charset=UTF-8'`，data 用 `encodeURIComponent` 处理中文
- 请求中禁用按钮 + 显示 loading
- 引用项渲染为 `<a href="bookdetail.html?bookId=...">`，**管理端跳 `bookdetail.html`**
- 管理端独有：底部"重建知识库"按钮 + 状态行（调 `/api/rag/admin/status` 与 `/api/rag/admin/rebuild`）
- 临时导航栏（Task 9 会统一为 include，这里先内联复制现有导航 + 新增"智能问答"项）

- [ ] **Step 2: 实现 reader_rag.jsp**

同构，但：
- 调 `/api/rag/reader/ask`
- 引用跳 **`readerbookdetail.html`**
- 无重建按钮

- [ ] **Step 3: 浏览器验证双端页面**

打开 `http://localhost:9000/admin_rag.html` 与 `http://localhost:9000/reader_rag.html`（需先登录）。

Expected: 页面正常渲染，提问后返回答案与引用

- [ ] **Step 4: 提交**

```bash
git add src/main/webapp/WEB-INF/jsp/admin_rag.jsp src/main/webapp/WEB-INF/jsp/reader_rag.jsp
git commit -m "feat(rag): 管理端与读者端问答页面"
```

---

## Task 7: 导航栏抽取 + 18 页接入（高风险，需逐页回归）

**Files:**
- Create: `src/main/webapp/WEB-INF/jspf/navbar.jspf`
- Modify: 11 个 `admin_*.jsp` + 7 个 `reader_*.jsp`

**Interfaces:**
- Consumes: 无
- Produces: 统一导航片段，入口"智能问答"位于"密码修改"**前面**

- [ ] **Step 1: 备份并确认基线**

先记录当前 18 页的渲染基线，便于回归比对：
```bash
cd "D:/Myprogram/基于大模型RAG 的智能图书管理问答系统/Books-Management-System"
mkdir -p /tmp/nav_baseline
for p in admin_main allbooks allreaders lendlist admin_repasswd reader_main reader_info mylend reader_repasswd reader_querybook; do
  curl -s -b /tmp/ck_admin.txt -o "/tmp/nav_baseline/$p.html" -w "$p %{http_code}\n" "http://localhost:9000/$p.html"
done
```

- [ ] **Step 2: 创建 navbar.jspf**

`WEB-INF/jspf/navbar.jspf`，用 `navSide`（`admin`/`reader`）与 `activeMenu` 两个变量驱动。

要点：
- 管理端：图书管理▼ / 读者管理▼ / 借还管理▼ / **智能问答** / 密码修改 / 右侧用户信息
- 读者端：图书查询 / 个人信息 / 我的借还 / **智能问答** / 密码修改 / 右侧用户信息
- `<li class="${activeMenu == 'xxx' ? 'active' : ''}">` 控制高亮
- 品牌跳转与右侧链接按端不同（`admin_main.html` vs `reader_main.html`，`${admin.adminId}` vs `${readercard.name}`）

**来源**：管理端片段直接取现有 11 个文件中**字节一致**的导航块（基线 hash `4082c2de`）改造；读者端取现有 7 个文件的导航块（差异仅在 active）。

- [ ] **Step 3: 逐个改造 11 个管理端 JSP**

每个文件：
1. 删除内联 `<nav>...</nav>` 块
2. 替换为：
```jsp
<c:set var="navSide" value="admin"/>
<c:set var="activeMenu" value="<该页对应值>"/>
<%@ include file="/WEB-INF/jspf/navbar.jspf" %>
```
3. 确认文件顶部已有 `<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>`（若无则加）

`activeMenu` 取值映射：`admin_main`→`main`、`allbooks`/`bookdetail`→`books`、`allreaders`→`readers`、`lendlist`→`lend`、`admin_repasswd`→`repasswd`

- [ ] **Step 4: 逐个改造 7 个读者端 JSP**

同理，`navSide` 为 `reader`。映射：`reader_main`/`reader_querybook`/`reader_book_detail`→`querybook`、`reader_info`→`info`、`reader_lend_list`→`lend`、`reader_repasswd`→`repasswd`

- [ ] **Step 5: 逐页回归验证（不可省略）**

重新构建重启后，逐页请求并比对：
```bash
for p in admin_main allbooks allreaders lendlist admin_repasswd admin_book_add reader_main reader_info mylend reader_repasswd reader_querybook; do
  curl -s -b /tmp/ck_admin.txt -o "/tmp/nav_after_$p.html" -w "$p %{http_code}\n" "http://localhost:9000/$p.html"
done
```
Expected: **全部 200**，且页面中导航含"智能问答"、不含重复的 `<nav>` 块。

若出现 500，检查 JSP 编译错误（通常为 taglib 缺失或变量未定义）。

- [ ] **Step 6: 提交**

```bash
git add src/main/webapp/WEB-INF/jspf src/main/webapp/WEB-INF/jsp
git commit -m "refactor(ui): 导航栏抽取为共享片段，接入智能问答入口"
```

---

## Task 8: 端到端验证与降级演练

**Files:**
- 无新文件（纯验证任务）

- [ ] **Step 1: 确认服务运行且索引已建**

```bash
curl -s -b /tmp/ck_admin.txt http://localhost:9000/api/rag/admin/status
```
Expected: 显示 36 篇文档

- [ ] **Step 2: 管理端中文问答（注意 GBK 陷阱）**

```bash
curl -s -b /tmp/ck_admin.txt -X POST \
  --data-raw "question=%E6%9C%89%E5%93%AA%E4%BA%9B%E4%B8%9C%E9%87%8E%E5%9C%AD%E5%90%BE%E7%9A%84%E4%B9%A6" \
  http://localhost:9000/api/rag/admin/ask
```
Expected: 返回 JSON，answer 提到《大雪中的山庄》《造彩虹的人》

- [ ] **Step 3: 读者端馆藏状态隔离验证（核心验收）**

读者端问"这本书在馆吗"：
```bash
curl -s -b /tmp/ck_reader.txt -X POST \
  --data-raw "question=%E8%BF%99%E6%9C%AC%E4%B9%A6%E5%9C%A8%E9%A6%86%E5%90%97" \
  http://localhost:9000/api/rag/reader/ask
```
Expected: 回答说明馆藏状态不可知 / 仅管理员可见，**不出现"在馆"/"已借出"**

管理端问同样问题 → 应能回答馆藏状态。

- [ ] **Step 4: 越权验证**

读者 cookie 调管理端接口 → `403`；反之亦然。

- [ ] **Step 5: 降级演练**

临时把 `rag.properties` 的 `rag.api.key` 改成无效值并重启，验证：
- 应用**正常启动**（RAG 故障不影响主系统）
- `/allbooks.html` 等原有功能**完全正常**
- RAG 页面给出友好提示，非异常栈

- [ ] **Step 6: 主系统回归**

验证原有功能未受影响：
```bash
curl -s -o /dev/null -w "首页 %{http_code}\n" http://localhost:9000/
curl -s -X POST -d "id=20170001&passwd=111111" http://localhost:9000/api/loginCheck
curl -s -b /tmp/ck_admin.txt -o /dev/null -w "图书列表 %{http_code}\n" http://localhost:9000/allbooks.html
```

- [ ] **Step 7: 最终提交**

```bash
git add -A
git commit -m "test(rag): 端到端验证与降级演练通过"
```

---

## 验收对照（spec §13）

| # | 验收标准 | 覆盖任务 |
|---|---|---|
| 1 | 管理端入口在"密码修改"旁 | Task 7 |
| 2 | 双端页面完全独立 | Task 6, 7 |
| 3 | 检索 → 带引用答案 → 点击跳转 | Task 6 |
| 4 | 多轮指代追问 | Task 4, 5 |
| 5 | 读者端馆藏状态不可见 | Task 4, 8 |
| 6 | 跨端访问被拦截 | Task 5, 8 |
| 7 | API 故障不影响主系统 | Task 3, 8 |
| 8 | 生成失败仍返回检索结果 | Task 4, 8 |
| 9 | 新增图书 → 重建 → 可检索 | Task 3 |
| 10 | 重启自动检查索引 | Task 3 |
| 11 | 18 页无导航回归 | Task 7 |
| 12 | Key 不入库 | Task 1 |
