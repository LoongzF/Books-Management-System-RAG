# 图书管理系统 RAG 智能问答模块 — 设计文档

日期：2026-09-20
状态：待实现
范围：在现有 Spring MVC 图书管理系统上新增独立的大模型 RAG 模块，提供检索、查阅、问答能力，管理端与用户端双端独立。

---

## 1. 背景与目标

### 1.1 现有系统

- 技术栈：Spring 4.2.2 + Spring MVC（XML 配置）+ JdbcTemplate + JSP + Bootstrap 3
- 构建：Maven，WAR 包，`tomcat7-maven-plugin` 运行于 `http://localhost:9000`，context path 为 `/`
- 数据库：MySQL 8.0.41，库名 `library`
- 会话：登录后 `session.admin`（管理员）/ `session.readercard`（读者）

### 1.2 现有数据（RAG 语料来源）

| 表 | 行数 | 用途 |
|---|---|---|
| `book_info` | 14 | 书名/作者/出版社/ISBN/简介/语言/价格/出版日期/分类/索书号/馆藏状态 |
| `class_info` | 22 | 中图法分类 |
| `reader_info` | 6 | 读者信息（**不入语料**） |
| `lend_list` | 7 | 借还记录（**不入语料**） |

语料总计 **36 篇文档**（14 图书 + 22 分类）。

### 1.3 目标

1. 图书管理员可在管理端用自然语言检索馆藏、查阅详情、问答
2. 读者可在读者端用自然语言找书、提问、获得推荐，并跳转到详情页
3. 模块**独立**，不侵入现有业务代码，其故障不影响主系统
4. 双端在**服务端**强制隔离，读者端物理上无法取得管理端数据

### 1.4 非目标（YAGNI）

- 不向量化 `reader_info` / `lend_list`（隐私风险 + 实时性问题）
- 不做流式输出（SSE）
- 不做 query 改写 / 多跳检索
- 不引入独立向量数据库（36 篇文档规模不需要）
- 不修复现有 18 个页面的权限缺失（记为已知遗留问题，见 §10）

---

## 2. 技术选型（已确认）

| 决策项 | 选择 | 理由 |
|---|---|---|
| 检索方式 | 向量语义检索 | 语义召回优于关键词 |
| 生成方式 | 大模型 API 生成 | 真 RAG |
| 服务厂商 | 智谱 GLM | 一家包办 embedding + chat，国内直连无需代理 |
| Embedding 模型 | `embedding-3` | 支持自定义维度，单条上限 3072 token |
| 向量维度 | 1024 | 36 条数据，存储与检索开销可忽略 |
| 对话模型 | `glm-4-flash` | 成本低、响应快 |
| 向量存储 | MySQL 新表 `rag_document` | 复用现有数据源，可查表调试，重启不重建 |
| 索引触发 | 启动异步检查 + 管理端手动按钮 | 兼顾开箱即用与可控性 |
| 对话形态 | 多轮（session 存历史） | 支持指代追问 |
| Key 配置 | 环境变量优先，配置文件兜底 | 不入库，部署安全 |
| HTTP 客户端 | Spring `RestTemplate` | **零新增依赖** |
| JSON 处理 | 现有 `jackson-databind 2.8.8` | **零新增依赖** |

### 2.1 智谱 API 契约

**Embedding**
```
POST https://open.bigmodel.cn/api/paas/v4/embeddings
Authorization: Bearer <API_KEY>
Content-Type: application/json

{"model":"embedding-3","input":"文本","dimensions":1024}

→ {"data":[{"embedding":[...],"index":0}],"model":"embedding-3","usage":{...}}
```

约束：
- 单条请求上限 3072 token；数组最多 64 条
- **不接受 `encoding_format` 参数**（传入会返回 400），始终返回浮点数组
- 空字符串需过滤，否则 400

**Chat**
```
POST https://open.bigmodel.cn/api/paas/v4/chat/completions
Authorization: Bearer <API_KEY>
Content-Type: application/json

{"model":"glm-4-flash","messages":[{"role":"system","content":"..."},{"role":"user","content":"..."}]}

→ {"choices":[{"message":{"role":"assistant","content":"..."}}],"usage":{...}}
```

### 2.2 ⚠️ 实现时验证项：鉴权方式

搜索资料对鉴权方式存在**矛盾说法**：
- 多数来源：`Authorization: Bearer <原始 API Key>` 可用
- 部分来源：`/api/paas/v4/*` 族拒绝原始 key（401），要求用 key 的 secret 部分签 **JWT**（HS256，header `{"alg":"HS256","sign_type":"SIGN"}`，payload `{"api_key":"<id>","exp":<ms>,"timestamp":<ms>}`）

**处理**：`ZhipuLlmClient` 先实现 Bearer 原始 key，实现阶段用最小请求实测。若返回 401，改用 JWT。此验证放在交付顺序第 1 步，不推迟到最后。

---

## 3. 架构

### 3.1 包结构

新建 `com.book.rag`，**不修改任何现有包**。

```
com.book.rag
├── config/    RagProperties          配置读取（环境变量优先）
├── llm/       LlmClient              接口 —— 接缝①，可替换为 Fake
│              ZhipuLlmClient         智谱 HTTP 调用：唯一外部耦合点
├── vector/    VectorStore            接口 —— 接缝②，可替换为内存实现
│              JdbcVectorStore        MySQL 向量存取
│              CosineSimilarity       余弦相似度
├── index/     DocumentBuilder        语料切块（content/payload 分离）
│              IndexService           建索引 / 增量重建
├── qa/        RagAnswerService       检索 → 拼 prompt → 生成
│              ContextBuilder         接口 —— 双端差异的唯一收敛点
│              AdminContextBuilder    管理端视角
│              ReaderContextBuilder   读者端视角
└── web/       AdminRagController     管理端（含权限校验）
               ReaderRagController    读者端（含权限校验）
```

**依赖方向单向无环**：`web → qa → {index, vector, llm} → config`

两个接口是刻意设计的接缝，使核心逻辑可在**无 API、无数据库**条件下测试：
- `LlmClient` — 测试时替换为 `FakeLlmClient`
- `VectorStore` — 测试时替换为 `InMemoryVectorStore`

### 3.2 现有代码改动清单

| 文件 | 改动 |
|---|---|
| `book-context.xml` | 新增 `<context:component-scan base-package="com.book.rag"/>` |
| `book-servlet.xml` / `rest-servlet.xml` | 组件扫描包含 `com.book.rag.web`（排除 `RagProperties` 重复加载） |
| `pom.xml` | **无改动**（零新增依赖） |
| 18 个 JSP | 导航栏改为 `<%@ include %>` 引用 `navbar.jspf`（见 §7） |
| 新增 `WEB-INF/jspf/navbar.jspf` | 共享导航片段 |

---

## 4. 数据模型

### 4.1 新增表 `rag_document`（唯一 schema 变更）

```sql
CREATE TABLE `rag_document` (
  `doc_id`       VARCHAR(64)  NOT NULL COMMENT 'book:{id} / class:{id}',
  `doc_type`     VARCHAR(16)  NOT NULL COMMENT 'book | class',
  `source_id`    BIGINT       NOT NULL COMMENT '来源表主键',
  `title`        VARCHAR(128) NOT NULL COMMENT '书名/分类名，用于引用展示',
  `content`      TEXT         NOT NULL COMMENT '送 embedding 的语义正文',
  `payload`      MEDIUMTEXT   NOT NULL COMMENT '结构化字段 JSON',
  `embedding`    MEDIUMTEXT   NOT NULL COMMENT '向量 JSON 数组',
  `dim`          INT          NOT NULL COMMENT '向量维度',
  `model`        VARCHAR(32)  NOT NULL COMMENT 'embedding-3',
  `content_hash` CHAR(32)     NOT NULL COMMENT 'MD5(content+payload)',
  `updated_at`   DATETIME     NOT NULL,
  PRIMARY KEY (`doc_id`),
  KEY `idx_type` (`doc_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

### 4.2 三个设计要点

**① `content` 与 `payload` 分离 —— 整个"共享语料、权限分离"的落点**

- `content` 决定**能检索到什么**（送 embedding 的文本，两端完全共用同一套向量）
- `payload` 决定**回答时能看到什么**（结构化字段 JSON，两端各自的 `ContextBuilder` 过滤后再送 LLM）

含义：种子向量只有一份，权限差异只体现在 `ContextBuilder` 一个类里。改权限不动语料、不重建索引。

**② `content_hash` 支持增量重建**

`MD5(content + payload)`。重建时逐条比对，只对新增/改动的文档重调 Embedding，避免全量重跑浪费 API 费用。

**③ `model` + `dim` 落库**

换模型或改维度时能检测出索引与当前配置不匹配，提示重建；否则会静默返回语义错误的检索结果。

### 4.3 切块策略

**一书一档、一分类一档，不做二次切分。**

依据：最长图书简介约 500 字，远低于 embedding-3 单条 3072 token 上限。

`content` 构造（两端共用）：
```
《书名》 作者：X 出版社：Y ISBN：Z 分类：C 简介：I
```

`payload` 构造（字段全集）：
```json
{"bookId":10000006,"author":"...","publish":"...","isbn":"...",
 "introduction":"...","language":"...","price":"...","pubdate":"...",
 "classId":11,"pressmark":3,"state":1}
```

`state` 语义：`1` = 在馆，`0` = 已借出（依 `LendDao` 中 `state=0` 置借出、`state=1` 置归还）。

**`state` 的实时性问题**：`state` 是**索引时快照**，图书借出/归还后向量表中的 payload 不会自动更新，会短暂滞后。处理方式：

- 检索**只使用 `content` 向量**，与 `state` 无关 —— 因此召回结果不受影响
- 回答中涉及馆藏状态时，由 `ContextBuilder` **实时查询 `book_info` 取当前 `state`**，而非使用 payload 中的快照
- 因此 `ReaderContextBuilder` 的"剔除 state"也自然成立：它不发起这次实时查询
- 管理端点"重建知识库"时刷新 payload 中的快照

---

## 5. 核心流程

### 5.1 索引构建

```
启动时（异步，不阻塞容器启动）
  └→ rag.enabled == false ? → 跳过，记日志
  └→ 向量表为空 ?
        ├→ 是 → 全量构建（36 篇）
        └→ 否 → 逐条比对 content_hash → 有差异 → 增量重建（增/删/改）

管理端点击"重建知识库"
  └→ 全量比对 → 增量重建 → 返回统计（新增 N / 更新 M / 删除 K）
```

**关键约束**：启动时的索引检查必须**异步执行 + 异常吞掉仅记日志**。API Key 未配、大模型服务不可用、网络不通 —— 应用必须照常启动，图书管理功能完全不受影响。RAG 是附加模块，**不得成为启动的单点故障**。

实现方式：`ServletContextListener` 中启动守护线程，或 `@PostConstruct` + 独立线程池。

### 5.2 检索与问答（多轮）

```
用户提交问题 question
  ↓
1. 取 session 中的历史对话（上限 10 轮，超出截断保留最近 10 轮）
  ↓
2. 用【当前问题】调 embedding-3 → 得到 query 向量
  ↓
3. JdbcVectorStore 载入全部向量 → CosineSimilarity 排序 → TopK = 4
  ↓
4. ContextBuilder（按端）组装：
     - 系统提示词（按端不同）
     - 检索片段（payload 按端过滤）
     - 历史对话
     - 当前问题
  ↓
5. 调 glm-4-flash 生成答案
  ↓
6. 返回：{ answer, references: [{title, docType, sourceId, score}] }
  ↓
7. 将本轮 user/assistant 追加到 session 历史
```

**为什么不对 query 做改写**：语料仅 36 条，`TopK=4` 已接近有效覆盖；query 改写带来的召回收益不抵其增加的复杂度与一次额外 API 调用。YAGNI。

### 5.3 检索与生成解耦（降级路径）

这是错误处理的核心设计：**生成失败时，检索结果依然交付**。

用户至少拿到了"检索功能"的可用产出。这直接对应需求中"检索功能"与"问答功能"的分离。

---

## 6. 双端差异

### 6.1 现有行为核查结论

读者端详情页 `reader_book_detail.jsp` 已展示：作者、出版社、ISBN、简介、语言、**价格**、出版日期、分类、索书号 —— 与管理员端几乎一致。

**因此双端差异不在字段隐藏**（那会与现有行为矛盾），而体现在以下三点。

### 6.2 差异表

| 维度 | 管理端 | 读者端 |
|---|---|---|
| **馆藏状态 `state`** | 可见，可问"哪些书已借出""XX 在馆吗" | **不可见**，此类问题回答"该信息仅管理员可见" |
| **问答视角** | 采购分析、分类统计、馆藏结构、读者借阅概况 | 找书、内容答疑、同类推荐、作者作品 |
| **系统提示词** | 你是一名图书馆管理员助手…… | 你是一名图书馆读者服务助手…… |

`ContextBuilder` 是实现这三点的**唯一收敛点**。切换视角只改这一个类，语料与向量完全不动。

### 6.3 隔离实现方式

```java
public interface ContextBuilder {
    String buildSystemPrompt();
    String buildContext(List<RetrievedDoc> docs);   // 内部按端过滤 payload
    List<Reference> buildReferences(List<RetrievedDoc> docs);
}
```

- `AdminContextBuilder` — 保留 `state` 等全部字段
- `ReaderContextBuilder` — 从 payload 中**剔除** `state`，并在系统提示词中声明馆藏状态不可用

**注意**：过滤发生在**上下文的构造阶段**，即送 LLM 之前。不是在输出后过滤 —— 避免模型在推理中接触到受限字段。

---

## 7. 页面与导航

### 7.1 页面结构（两端同构，视角不同）

```
┌─ 智能问答 ────────────────────────────────────────┐
│  ┌ 对话区 ─────────────────────┐  ┌ 引用区 ──────┐ │
│  │  用户: 有哪些东野圭吾的书？  │  │ 大雪中的山庄 │ │
│  │  助手: 馆内共有 2 本… [1][2] │  │   [1]        │ │
│  │                             │  │ 造彩虹的人   │ │
│  │                             │  │   [2]        │ │
│  └─────────────────────────────┘  └──────────────┘ │
│  [ 输入框                       ] [ 提问 ]          │
└────────────────────────────────────────────────────┘
管理端额外一行：[ 重建知识库 ]  知识库状态：36 篇文档 · 最后更新 09-20 15:30
```

### 7.2 交互细节

- **引用来源可点击跳转**：管理端 → `bookdetail.html?bookId=`；读者端 → `readerbookdetail.html?bookId=`。使 RAG 同时充当检索入口，满足"检索功能"需求。
- **同步请求，不做流式**：glm-4-flash 短回答通常 2–5 秒，loading 态 + 按钮禁用足够；SSE 在 Servlet 3.0 + Spring 4.2 老栈上收益不抵复杂度。
- **无 JS 构建**：原生 jQuery AJAX，与现有页面同风格。

### 7.3 新增文件

| 文件 | 说明 |
|---|---|
| `WEB-INF/jsp/admin_rag.jsp` | 管理端问答页 |
| `WEB-INF/jsp/reader_rag.jsp` | 读者端问答页 |
| `WEB-INF/jspf/navbar.jspf` | 共享导航片段（新增） |

### 7.4 导航栏抽取（方案 1，已确认）

**现状核查**（已验证）：

- 管理端 **11 个** JSP 的导航栏块 MD5 **完全一致**（`4082c2de`，51 行）→ 可安全抽取
- 读者端 **7 个** JSP 的导航栏块**仅差** `<li class="active">` 挂在哪个菜单项（35 行）

**方案**：抽取 `WEB-INF/jspf/navbar.jspf`，通过 `<%@ include file="..." %>` 引入，用变量控制高亮与端别。

```jsp
<%-- 调用方在 include 前设置 --%>
<c:set var="navSide" value="admin"/>     <%-- admin | reader --%>
<c:set var="activeMenu" value="rag"/>    <%-- 当前高亮项 --%>
<%@ include file="/WEB-INF/jspf/navbar.jspf" %>
```

**"智能问答"菜单项插入位置**：`密码修改` 的**前面**（即 `密码修改` 旁边）。

**回归风险**：改动 18 个已有文件，必须逐页验证渲染无异常（HTTP 200 + 导航结构正确 + 高亮项正确）。这是本次改动中风险最高的部分，验证不可省略。

---

## 8. 配置

### 8.1 配置文件 `src/main/resources/rag.properties`（新增，加入 `.gitignore`）

```properties
rag.enabled=true
rag.api.key=${ZHIPU_API_KEY:}
rag.api.base=https://open.bigmodel.cn/api/paas/v4
rag.embedding.model=embedding-3
rag.embedding.dim=1024
rag.chat.model=glm-4-flash
rag.chat.timeout.ms=8000
rag.retrieval.topk=4
rag.chat.history.max=10
```

### 8.2 Key 读取优先级

`环境变量 ZHIPU_API_KEY` → `rag.properties` 中的 `rag.api.key` → 空

**Key 为空时 `rag.enabled` 自动降级为 false，应用正常启动**，RAG 页面显示"智能问答未启用"。

### 8.3 安全

- `rag.properties` 加入 `.gitignore`，**绝不入库**
- 提供 `rag.properties.example` 作为模板入库（不含真实 key）
- 日志中**禁止打印 API Key**（脱敏为前 4 位 + `****`）

---

## 9. 错误处理

### 9.1 原则

**RAG 的任何失败都不得拖垮主系统。** 所有异常在 RAG 边界内捕获，转换为用户可读提示。

### 9.2 故障矩阵

| 故障 | 表现 | 处理 |
|---|---|---|
| Key 未配置 | 页面提示"智能问答未启用" | 启动时检测，Controller 前置判断，不抛异常栈 |
| Embedding API 超时/限流 | 提问无响应 | 8s 超时，捕获后提示"检索服务暂不可用，请稍后重试" |
| 生成 API 失败 | 检索到但答不出 | **降级**：返回检索到的图书列表 + 提示"生成失败，以下是相关结果" |
| 向量表为空 | 无检索结果 | 提示"知识库未构建，请联系管理员"（管理端显示重建按钮） |
| 内容超 token 上限 | 400 | 截断历史至最近 5 轮 + 重试一次；仍失败则降级为检索结果列表（不无限重试） |
| 索引构建失败 | 管理端可见状态 | 记录异常，管理端显示"上次构建失败：<原因>" |

---

## 10. 已知遗留问题（本次不修）

**现有 18 个页面无任何服务端权限校验。**

核查结论：项目不存在 `HandlerInterceptor`，无 `preHandle` 校验。双端分离完全是表现层的（两套 JSP）。任何已登录用户手敲管理端 URL（如 `/allreaders.html`）即可访问管理端数据。

- **影响**：既有安全问题，独立于本次改动
- **本次范围**：**只加固 RAG 模块的两个 Controller**，不修现有页面
- **理由**：RAG 会主动暴露服务端数据，性质比页面跳转敏感，故新代码必须正确；修改现有 18 个页面的权限属独立议题，超出本次范围

---

## 11. 测试策略

使用现有 `testng 6.8.7` + `spring-test 4.2.2`，**不新增测试依赖**。

| 层 | 被测对象 | 方式 | 验证点 |
|---|---|---|---|
| 单元 | `CosineSimilarity` | 纯单元，无依赖 | 数学正确性（含零向量、维度不等边界） |
| 单元 | `DocumentBuilder` | 纯单元 | 切块正确、content/payload 分离、hash 稳定 |
| 单元 | `AdminContextBuilder` | 纯单元 | 上下文包含 `state` |
| 单元 | `ReaderContextBuilder` | 纯单元 | **上下文不含 `state`**（权限隔离核心断言） |
| 集成 | `JdbcVectorStore` | 真实 MySQL | 存取往返一致、增量比对正确 |
| 单元 | `ZhipuLlmClient` | `FakeLlmClient` 替代 | 不打真实 API |
| 单元 | `RagAnswerService` | Fake LlmClient + Fake VectorStore | 编排逻辑、**降级路径**、历史截断 |
| 端到端 | 全链路 | 真实启动 + curl | 两端问答、权限拦截、降级、引用跳转 |

---

## 12. 交付顺序

每步可独立验证，前一步通过再进入下一步。

| # | 内容 | 验证方式 |
|---|---|---|
| 1 | 配置 + `LlmClient` 接口 + `FakeLlmClient` + `ZhipuLlmClient` | **实测智谱鉴权方式**（Bearer / JWT），拿到一次真实 embedding |
| 2 | `VectorStore` + `InMemoryVectorStore` + `CosineSimilarity` + 建表 SQL | 单元测试 + 建表成功 |
| 3 | `DocumentBuilder` + `IndexService` | 建出 36 篇索引，向量表可查 |
| 4 | `ContextBuilder` 双端 + `RagAnswerService` | 单元测试含降级路径 |
| 5 | `AdminRagController` + `ReaderRagController` + 权限校验 | curl 验证越权被拦 |
| 6 | `admin_rag.jsp` + `reader_rag.jsp` | 浏览器实际提问走通 |
| 7 | `navbar.jspf` 抽取 + 18 处接入 | **逐页回归**：18 页均 200 + 导航正确 + 高亮正确 |
| 8 | 端到端验证 | 两端真实问答、降级演练、权限演练 |

---

## 13. 验收标准

1. 管理端"智能问答"入口位于导航栏"密码修改"旁，可进入问答页
2. 读者端同上，且两端页面**完全独立**
3. 两端均能：自然语言检索 → 获得带引用来源的答案 → 点击引用跳转详情页
4. 多轮对话：能理解"它多少钱"这类指代追问
5. 读者端问"这本书在馆吗" → 回答馆藏状态不可见；管理端同样问题 → 正常回答
6. 直接访问不属于自己的端的 RAG URL → 被拦截重定向登录页
7. 断开大模型 API（或填错 Key）→ 主系统功能**完全不受影响**，RAG 页面给出友好提示
8. 生成失败时 → 仍返回检索结果列表（降级生效）
9. 新增一本书 → 管理端点"重建知识库" → 该书可被检索到
10. 应用重启 → 索引自动检查，无需人工干预
11. 18 个原有页面全部正常渲染，导航栏无回归
12. API Key 不出现在 git 仓库中
