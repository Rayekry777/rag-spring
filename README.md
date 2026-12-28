# 知页 · Java 企业知识库问答系统

**Java 21 · Spring Boot 3.5.11 · Spring AI 1.1.2 · PostgreSQL / pgvector**

把分散在 PDF、Office 文档和扫描件中的资料整理成可检索的部门知识库。用户可以追问、上传图片，也可以从回答中的引用回到具体文档的版本、页码和章节。Java 后端独立完成授权、索引调度、检索和问答，前端通过 [Web 1.4.0 协议](contracts/web-v1.json) 接入。

[从空库部署](https://github.com/Rayekry777/rag-deploy#readme) · [共用前端](https://github.com/Rayekry777/rag-web#readme) · [Python 实现](https://github.com/Rayekry777/rag-py#readme) · [快速验证](#快速验证) · [IDEA 独立开发](#idea-独立开发)

## 项目演示

> 北辰项目归哪个部门管理，部门负责人是谁？

立项书写明项目归属，负责人名册记录部门负责人。下图中两处结论各自带有引用，读者可以分别核对原文。截图来自共用 Web 的浏览器测试，人物、文档和指标均为演示数据。

![智能补查给出两段带引用的回答，分别指向立项书第 3 页和负责人名册第 8 页](docs/screenshots/chat.png)

| 查看引用对应的完整分块 | 追踪跨文档的两跳关系 |
| --- | --- |
| [![引用原文对话框显示立项书 v2、第 3 页和项目归属章节](docs/screenshots/source.png)](docs/screenshots/source.png) | [![图谱检索沿北辰项目、技术中心、林青展开两跳](docs/screenshots/graph.png)](docs/screenshots/graph.png) |

## 后端设计亮点

### 文档更新期间，读者能查到哪个版本？

假设员工手册 v2 已发布，编辑上传了 v3。系统先记录目标版本和原件，检索继续读取 v2。后台完成 v3 的解析和向量化后，在同一事务中写入分块、关系边并切换生效版本。若任务失败，v2 仍可检索。恢复历史原件也会生成新版本。

- [任务领取](src/main/java/com/ray/rag/repository/IndexTaskRepository.java) 使用 PostgreSQL `FOR UPDATE SKIP LOCKED`，多个实例可以跳过已被锁定的任务。
- [索引执行](src/main/java/com/ray/rag/service/IndexService.java) 在事务外访问对象存储和模型，分批向量化并续租。发布前复核任务代次、租约、目标版本和写权限，阻止超时任务覆盖新结果。
- [文档事务](src/main/java/com/ray/rag/service/DocumentTxService.java) 统一处理上传、替换、重建与恢复。分块和检索都保留版本信息，便于定位答案出处。

<details>
<summary>查看历史版本与恢复入口</summary>

![立项书当前生效版本为 v2，用户可选择 v1 的原件重新发布](docs/screenshots/versions.png)

</details>

### 如何从两份文档找齐证据？

[检索引擎](src/main/java/com/ray/rag/service/RetrievalEngine.java) 供问答、检索测试和策略评测复用。开发者可以先检查命中片段，再判断问题出在召回、排序还是生成阶段。

| 策略 | 实现和使用场景 |
| --- | --- |
| 向量 `vector` | 用 pgvector 余弦相似度检索，适合问题与原文措辞不同的场景。 |
| 混合 `hybrid` | 融合 PostgreSQL 全文检索与向量排名。对型号、版本号等标识符增加匹配权重，使用 RRF 合并候选。 |
| 精排 `rerank` | 对混合候选进行交叉编码器精排。精排服务不可用时保留融合结果并记录降级步骤。 |
| 假设答案 `hyde` | 生成短文本扩展向量召回，最终引用只来自知识库原文。 |
| 图谱检索 `graph` | 从明确句式提取关系，沿可见分块最多扩展两跳。示例路径为「北辰项目 → 技术中心 → 林青」。 |
| 智能补查 `agentic` | 模型在结束、查关系和补查一次之间选择。服务端固定授权范围与只读动作，计划无效则保留原候选。 |

图谱和智能补查属于实验功能。同名实体、隐含关系和复杂指代仍需结合原文复核。详见 [混合召回](src/main/java/com/ray/rag/service/HybridRetrieverService.java) 和 [关系抽取与扩展](src/main/java/com/ray/rag/service/EvidenceGraph.java)。

### 模型切换后如何避免混用新旧索引？

[模型配置](src/main/java/com/ray/rag/service/ModelProfiles.java) 为单次请求固定预设，并根据预设名、向量端点、模型名和维度生成向量空间标识。切换后只检索匹配的分块。即使两个模型都输出 1024 维向量，也需要对受影响的文档重建索引。

### 权限和引用如何贯穿问答？

1. [权限服务](src/main/java/com/ray/rag/service/PermissionService.java) 按用户和部门判断 READ、WRITE、ADMIN 权限。检索 SQL 限定授权库、已发布版本和当前向量空间。
2. [流式问答](src/main/java/com/ray/rag/service/StreamingRagService.java) 根据会话历史改写追问，通过 POST SSE 返回进度、文本片段和最终结果。生成过程中复核会话权限，无有效证据时拒答。
3. 打开引用时，服务端按文档、版本和分块重新校验。原文已更新时提示重新提问，避免把新版内容当作旧回答的依据。

## 技术栈

| 层次 | 组件与职责 |
| --- | --- |
| 应用与认证 | Java 21、Spring Boot、Spring MVC、Sa-Token、BCrypt，Redis 管理登录状态和向量缓存 |
| 解析与分块 | PDFBox、Apache POI、RapidOCR，支持 PDF、DOCX、XLSX、PPTX、Markdown、TXT 和图片。有标题时按结构分块，无标题时使用滑动窗口 |
| 存储与检索 | MinIO 保存原件，Spring Data JPA 管理业务记录，PostgreSQL 存储索引任务、关系边和 1024 维向量 |
| 模型与问答 | Spring AI ChatClient、SSE，部署示例使用 ONNX Runtime 运行 BGE-M3 和 BGE-Reranker-v2-M3。图文回答区分图片观察、知识库证据和通用建议 |
| 验证与观测 | JUnit、MockMvc、Actuator、Micrometer。[构建依赖](pom.xml) 和 [模型配置](MODELS.md) 可独立查看 |

## 复现跨文档检索

在已配置向量服务的知识库中，分别上传两个 UTF-8 文本文件，等两份文档都发布后再提问。

| 文件 | 内容 |
| --- | --- |
| `project.txt` | 北辰项目属于技术中心。 |
| `owners.txt` | 技术中心负责人是林青。 |

在「检索 → 检索测试」选择「图谱检索」，输入「北辰项目的主管是谁」。检查两条关系及其来源。再进入「对比评测」，把两份文件都选为期望文档，对比向量、混合和图谱策略。模板内容、模型和分块会影响实际排序。

<details>
<summary>查看评测示例和指标含义</summary>

![同一道跨文档问题的向量、混合与图谱检索评测表示例](docs/screenshots/evaluation.png)

示例中混合检索只找到两份期望文档中的一份，因此 Hit@5 为 100%，Recall@5 为 50%。这是单题演示，不能据此推算整体提升。页面还提供 MRR、nDCG@5、无答案空检率、P95 和失败数。检索评测不生成最终答案，生成忠实度由[独立评测服务](src/main/java/com/ray/rag/eval/service/EvalService.java)处理。

</details>

## 快速验证

完整系统从[部署仓](https://github.com/Rayekry777/rag-deploy#readme)开始，克隆时将本仓库目录命名为 `rag-java`。运行 Java 测试需要 JDK 21 和 Maven 3.9，首次运行需下载依赖。最后一步使用 Python 3 校验公共协议。

```bash
git clone --branch v1.4.0 https://github.com/Rayekry777/rag-spring.git rag-java
cd rag-java
mvn -version
mvn -B -ntp clean test
python contracts/check.py
```

常规测试使用合成数据和模型替身。已初始化专用开发库时，设置 `RAG_JAVA_VM_TEST=1` 再运行测试以覆盖中间件。请勿连接生产库执行测试。

## IDEA 独立开发

1. 准备可访问的独立 PostgreSQL、Redis 和 MinIO。按 [数据库说明](DATABASE_SCHEMA.md) 对空库 `rag_java_web_dev` 顺序执行 V1 至 V5，允许应用创建文档桶。服务启动时只校验表结构。
2. 将 `.env.example` 复制成 `.env.vm`，替换地址、账号和口令。工作目录为仓库根目录，启用 `vm` Profile，运行 `com.ray.rag.RayRagApplication`，默认端口为 8080。
3. 在 Windows 开发库运行 `./tools/New-VmMember.ps1 your_name TECH -Admin` 交互创建账号。服务器安装由部署脚本创建独立管理员。
4. 前端代理指向该服务。登录后新建知识库，上传 Markdown 或 PDF，等待发布，再验证混合检索、问答、引用页码及原件下载。模型设置见 [MODELS.md](MODELS.md)。云端请求可能产生费用。

## 接口迁移

[公共 OpenAPI](contracts/web-v1.json) 固定为 1.4.0。旧的 `/api/v1/rag/query` 至 `/api/v4/rag/query` 和 `GET /api/v1/chat/stream` 已移除。请按 [请求示例](contracts/web-example.json) 使用 `POST /api/web/v1/chat` 或 `POST /api/web/v1/chat/stream`，后者逐条发送 JSON 事件。旧的演示建表和数据导入已经移除，不依赖本机教材。

[开发契约](BACKEND_DEVELOPMENT.md) · [迁移与恢复](DATABASE_SCHEMA.md) · [权限、检索和评测](contracts/README.md) · [离线评测集](src/test/resources/evaluation)
