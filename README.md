# 基于大模型 RAG 的智能图书管理问答系统

> ⚠️ **本项目仅供学习与参考（learning / reference only），不用于任何商业用途。**
>
> 底层图书管理系统来自开源项目 **[withstars/Books-Management-System](https://github.com/withstars/Books-Management-System)**，
> 本项目在其基础上**二次开发了独立的 RAG 智能问答模块**（分支 `feature/rag`）。
> 如果你要学习图书管理系统本身，请直接看原仓库；本仓库的价值在于
> **「如何在一个既有 Java Web 项目上，无侵入地加一个大模型 RAG 模块」**这套实践。
>
> 版权归原作者所有。如原作者对本二次开发仓库有异议，请联系我删除。

[![Java](https://img.shields.io/badge/Java-8%20~%2021-green)]()
[![Spring](https://img.shields.io/badge/Spring-4.2.2-6DB33F)]()
[![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1)]()
[![Tests](https://img.shields.io/badge/tests-199%20passing-brightgreen)]()

---

## 这个仓库和原仓库的区别

| | 原仓库 | 本仓库 |
|---|---|---|
| 图书管理功能（增删改查 / 借还 / 挂失 / 超期提醒） | ✅ 原作者实现 | 沿用，未修改 |
| **RAG 智能问答模块** | ❌ 无 | ✅ **本仓库新增** |
| 运行环境修复 | Jetty 6 在 Java 17+ 无法工作 | ✅ 改用 Tomcat7 插件，可在 Java 21 运行 |

**本仓库新增的部分**（`src/main/java/com/book/rag/` 与对应测试，共 27 个生产类 + 24 个测试类）：

- 检索 → 生成全链路：文档切块 → 向量化 → 向量存储 → 余弦相似度检索 → Prompt 组装 → 大模型生成
- 管理端 / 读者端**双端独立问答**，带可点击跳转的引用来源
- 服务端**权限隔离**（读者端看不到馆藏状态，跨端访问被拒）
- 增量索引重建、故障降级、启动异步检查等工程健壮性设计
- **199 个自动化测试**（TestNG），覆盖权限隔离、降级路径与装配接线

---

## 快速开始

### 1. 环境要求

| 工具 | 版本 | 说明 |
|---|---|---|
| JDK | 8 ~ 21 | 已实测 Java 21 可运行 |
| Maven | 3.6+ | |
| MySQL | 8.0 | 库名 `library` |

### 2. 建库导数据

```bash
mysql -uroot -p < library.sql
```

`library.sql` 已包含 `book_info`、`class_info` 等基础表。
RAG 模块的向量表 `rag_document` 会按 `src/main/resources/rag-schema.sql` 创建。

### 3. 配置大模型 API Key

本项目用**智谱 GLM**（embedding + chat 一家包办，国内直连）。

**推荐用环境变量**（优先级高于配置文件，且不会落盘）：

```bash
# Git Bash / Linux / macOS
export ZHIPU_API_KEY="你的key"

# Windows PowerShell
$env:ZHIPU_API_KEY="你的key"
```

也可以复制模板后填写（**该文件已被 `.gitignore` 忽略，不会提交**）：

```bash
cp src/main/resources/rag.properties.example src/main/resources/rag.properties
```

> 🔑 **请勿把真实 Key 写进任何受版本控制的文件。**

### 4. 启动

```bash
mvn clean package
mvn tomcat7:run
```

访问 <http://localhost:9000>

测试账号（密码均为 `111111`）：

| 角色 | 账号 |
|---|---|
| 管理员 | `20170001` |
| 读者 | `1501014101` |

### 5. 构建知识库

登录后进入导航栏 **智能问答**：

- 管理端 <http://localhost:9000/admin_rag.html>
- 读者端 <http://localhost:9000/reader_rag.html>

首次使用需在**管理端**点一次「**重建知识库**」（需要真实 API Key）。
应用启动时也会**异步**检查一次索引，不阻塞启动。

---

## RAG 模块设计要点

### 双端隔离：一套向量，两种视角

语料（图书 + 分类）在两端**完全共用同一套向量**，权限差异收敛在**一个类**里：

```
        ┌─────────────── rag_document ───────────────┐
        │  content  → 决定「能检索到什么」（两端共用） │
        │  payload  → 决定「回答时能看到什么」（按端过滤）│
        └────────────────────────────────────────────┘
                            │
              ┌─────────────┴─────────────┐
              ▼                           ▼
      AdminContextBuilder        ReaderContextBuilder
      （保留 state 全部字段）      （剔除 state，并声明不可知）
```

**关键点**：过滤发生在**上下文构造阶段**，即**送进大模型之前**——
不是生成出来再抹掉。因此模型在推理过程中从未接触受限字段。

读者端问「这本书在馆吗」会回答该信息仅管理员可见；
管理端同样的问题则正常回答馆藏状态（读书籍**实时**状态，非索引快照）。

### 其他工程细节

| 设计 | 解决的问题 |
|---|---|
| `content_hash` 增量重建 | 只对新增/改动的文档重调 Embedding，避免全量重跑浪费 API 费用 |
| `model` + `dim` 落库 | 换模型/改维度时能检测出索引不匹配，而不是静默返回错误结果 |
| 检索与生成解耦 | **生成失败时检索结果依然交付**，用户至少拿到可用产出 |
| 启动检查异步 + 异常吞掉 | RAG 不得成为启动的单点故障；Key 未配置时主系统照常运行 |
| 未配置 Key → `disabled` 信号 | 与「真实故障」区分开，不会向页面报一个没有原因的失败 |

### 为什么用 MySQL 存向量，而不是引入向量数据库

语料规模只有 **36 篇文档**（14 本图书 + 22 个分类）。
在这个量级上，独立向量库带来的部署复杂度远大于收益——
复用现有数据源、可直接 `SELECT` 查表调试、重启无需重建，是更务实的选择。

---

## 测试

```bash
mvn test
```

```
Tests run: 199, Failures: 0, Errors: 0, Skipped: 1
```

**跑测试不会调用大模型、不会写 `rag_document` 表。**
`src/test/resources/rag.properties` 把启动索引检查关掉了，
需要 LLM 的用例一律使用 `FakeLlmClient` 替身（`VectorStore` 用 `InMemoryVectorStore`）。

> 这条曾经是真实风险：启动索引检查由组件扫描发现，不区分生产与测试上下文，
> 于是每个加载 `book-context.xml` 的测试类都会触发一次**真实**调用——
> 而它是异步执行且异常被吞掉，所以既不失败也无提示，只会**静默计费并污染索引表**。

---

## 目录结构

```
Books-Management-System/
├── library.sql                         # 基础表结构与种子数据（原仓库）
├── src/main/java/com/book/
│   ├── dao/ domain/ service/ web/      # 原作者的图书管理业务
│   └── rag/                            # ★ 本仓库新增的 RAG 模块
│       ├── config/   RagProperties               配置读取（环境变量优先）
│       ├── llm/      LlmClient / ZhipuLlmClient  大模型接口 + 智谱实现
│       ├── vector/   VectorStore / JdbcVectorStore / CosineSimilarity
│       ├── index/    DocumentBuilder / IndexService / RagStartupIndexCheck
│       ├── qa/       ContextBuilder 双端实现 / RagAnswerService
│       └── web/      AdminRagController / ReaderRagController
├── src/main/resources/
│   ├── rag-schema.sql                  # 向量表建表语句
│   └── rag.properties.example          # 配置模板（可提交，不含 Key）
├── src/main/webapp/WEB-INF/
│   ├── jsp/admin_rag.jsp / reader_rag.jsp   # 双端问答页
│   └── jspf/navbar.jspf                     # 抽取出的共享导航片段
└── src/test/java/com/book/rag/         # 24 个测试类
```

---

## 已知限制

这些是**如实记录**，不是没做完就忽略：

- **引用角标未实现**：设计文档里画过 `[1][2]` 正文角标，最终只做了引用列表 + 可点击跳转
- **管理端导航高亮缺失**：11 个管理端页面改动前后都没有高亮，属既有行为，本次未「顺手修掉」
- **原 18 个页面无服务端权限校验**：这是原仓库的既有问题，本次只加固了 RAG 的两个 Controller
- **无流式输出**：`glm-4-flash` 短回答约 2–5 秒，同步请求 + loading 态足够；SSE 在这个技术栈上收益不抵复杂度

---

## 致谢与许可

- 基础图书管理系统：[withstars/Books-Management-System](https://github.com/withstars/Books-Management-System)（原作者）
- 本项目**仅供学习与参考**，请勿用于商业用途
- 若你是原作者并希望调整署名方式或删除本仓库，请提 Issue，我会立即处理

---

> 📚 **再次说明**：这是一个**学习性质**的二次开发项目。
> 如果你在准备简历或面试，建议重点看 `rag/` 下的代码与 `src/test/` 下的测试——
> **「给既有系统加 RAG 模块时，权限、降级、装配、测试该怎么写」**才是这个仓库真正想表达的东西。
