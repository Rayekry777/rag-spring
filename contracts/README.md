# 共用 Web 前端接入约束

Java 与 Python 各自独立部署。后续只维护一个 `rag-web` 工程、一份由 [OpenAPI](web-v1.json) 生成的 TypeScript 客户端和同一个静态构建产物。开发目录为同级 `rag-web`。

## 部署与身份

- 每个站点通过同源反向代理把 `/api/web/v1` 指向固定实例。部署配置选择后端，组件里禁止按 Java 或 Python 分支。禁止浏览器向用户输入的任意 URL 携带凭证。
- 除 `POST /auth/login` 外均带 `Authorization: Bearer <token>`。凭证放内存，切换站点、实例或账户时取消流、清空凭证、会话、附件和查询缓存，重新登录。不要跨系统传递令牌或数据库 ID。
- 登录后读取 `GET /capabilities` 的 `contract_version` 与 `features`。只接受兼容的主版本，未知能力默认隐藏。当前公布 chat、chat_stream、citations、documents、versions、grants、models、office、ocr、multimodal、retrieval、evaluations、graph、agentic。能力只决定界面展示，授权始终由服务端检查。
- `GET /kb` 返回可读库的字符串 ID 与名称。新建对话不传 `session_id`，续聊复用原 UUID 和知识库集合。所有资源 ID 保持字符串，禁止转成 JS Number。界面每个会话同时只提交一轮。
- `POST /auth/logout` 返回 204。其他请求遇到 401 清理状态，403 停止展示无权数据，409 提示重新加载，429 提示稍后再试。错误至少含 `message`。写请求不自动重发。

## 问答与流式处理

`POST /chat` 与 `POST /chat/stream` 共用 [请求样例](web-example.json)。流使用 fetch POST、JSON 请求体和 AbortController，Accept 可包含 text/event-stream 与 application/json。按 UTF-8 增量解码，兼容 CRLF、LF、字段冒号后可选空格及跨网络包事件。网关关闭响应缓冲，禁用共享缓存。不要通过 URL 传问题或令牌。

| 事件 | 前端动作 |
| --- | --- |
| status | 显示 RETRIEVING 或 GENERATING。第一条携带 session_id |
| token | 只把 text 追加到临时草稿，按不可信文本渲染 |
| done | 用完整 Answer 覆盖草稿，按 reference 关联引用，检查 not_found，保存 message_id。禁止再拼接 |
| error 或断线未收到 done | 丢弃草稿并提示失败。若连接在提交后断开，先核对历史，避免重复提交 |

score_type 区分排序融合与精排分数。禁止将 RRF 转为置信百分比。消息 Markdown 需清洗 HTML 和 URL。图片仅通过独立接口提交。结论按知识库证据、用户图片观察、一般建议分别展示。不能把图片观察伪装成制度依据。

## 版本与验收

1. 两仓各自带可独立构建的同版快照。变更先修改 OpenAPI 和示例，再实现双端适配。前端工程从契约快照生成 TypeScript 类型。三仓锁定同一版本。兼容新增走次版本，删除、改名、改类型或改语义另开主版本。
2. 从任一仓库运行 `python contracts/check.py`。双仓发布前在 Java 根目录运行 `python contracts/check.py ../rag-py`，校验契约和样例一致。检查失败暂停发布。此脚本是开发检查，不是 Java 的运行依赖。
3. 两端分别运行提供方测试。同一套浏览器测试分别指向两套独立环境，覆盖登录、选库、追问、流式拒答、引用、断流、撤权、登出和切换实例。通过之前不声明已完成浏览器联调。
4. 会话历史、反馈、图文问答和评测管理按批扩展。每批先补协议、错误场景和测试，再加入能力清单。

## 1.1.0 文档与授权

- GET /kb 每项返回当前有效权限。创建者及系统管理员有 ADMIN，用户和部门授权按最高权限计算。READ 可读已发布原件、版本和任务。WRITE 还可以上传、替换、重建、恢复和删除。ADMIN 还可按用户 ID 或部门编号增加、修改和撤销授权。创建者权限不能撤销。
- POST /kb 创建私有库。GET、PUT /kb/{kb}/grants 及 DELETE /kb/{kb}/grants/{id} 管理显式授权。禁止把授权状态当成身份凭证。
- GET /kb/{kb}/documents 返回文档。POST 在同一路径使用 multipart 的 file 字段上传。PUT .../{id}/file 替换，POST .../{id}/reindex 重建当前版本。支持 PDF、DOCX、XLSX、PPTX、MD 或 TXT，最多 50 MiB。开启 OCR 后还可上传 PNG、JPG 或 JPEG，最多 5 MiB。后台任务返回 202 和 Task，任务 ID 按不透明字符串处理。
- GET /tasks/{task_id} 查询任务。GET .../{id}/versions 按目标版本倒序列出任务。POST .../{id}/versions/{version}/restore 只允许已成功的版本，基于其原件新建任务。新写入取消上一个尚未完成的请求。GET .../{id}/download 始终返回当前已发布版本，无发布版本返回 409。DELETE .../{id} 软删除，取消待处理任务，删除检索块。
- 文档状态 PENDING、PROCESSING、DONE、FAILED 与任务状态 PENDING、RUNNING、DONE、FAILED、CANCELLED 分开显示。active_version=0 表示尚无可下载版本。desired_version 可跳号，失败不切换现有版本。版本历史保存原件及摘要，恢复时按当前解析与模型配置重新索引。

## 1.2.0 模型、解析与图片

- GET `/models` 返回 active、can_switch 和两个 profiles。configured 表示已配置必要参数，实际连通性取决于模型服务。ocr_engine 可为 off、rapidocr 或 vision。能力位表示接口可用，图片入口还要求当前配置有可用的视觉模型。浏览器无需接触端点和密钥。
- PUT `/models` 仅系统管理员可调用，正文 `{"profile":"local"}` 或 `{"profile":"cloud"}`。缺少配置返回 409。每套后端独立切换。已发布文档的 needs_reindex 为真时，当前模型无法召回该文档，需要对原件重新索引。旧版不自动发送到新提供方。
- POST `/chat/image` 同步接收 `{"chat":{"question":"表单缺少什么？","kb_ids":["1"]},"profile":"local","image_base64":"…"}`。chat 可以携带 session_id。浏览器传入所选 profile，若与处理请求时配置不同则返回 409。图片使用不带前缀的标准 Base64，最大 5 MiB 和 1600 万像素。原文字问答和 SSE 协议保持不变。
- 响应 observation 为视觉观察，result 为原 Answer，advice 为通用建议。只展示 result.sources 作为库内证据。result.not_found 表示缺少有效的库内依据，即使有图片观察也可能为真。图片问题不写回答缓存。对话记录会保存文字、观察、建议和引用，不保存原图。作为文档上传的图片按版本保留原件。
- XLSX 的 page 为工作表序号，section 含工作表名与行范围。PPTX 的 page 为幻灯片序号。PDF 的 page 为原页码，OCR 识别页带 OCR 标记。

## 1.3.0 检索与对比评测

三种问答入口 `/chat`、`/chat/stream` 和 `/chat/image` 的 chat 对象都接受可选的 `mode`。不传时沿用部署默认配置。显式指定策略的 Python 对话绕过回答缓存。普通文字、图片和流式回答沿用原来的引用格式。检索测试不创建会话，也不把检索到的内容当作模型引用。

| mode | 检索动作 |
|---|---|
| vector | 向量检索，通过余弦相似度门槛后保留原分数 |
| hybrid | 中文二元词、英文和编号全文检索与向量检索进行倒数排名融合 |
| rerank | 混合检索后精排，服务不可用或使用本地预设时保留混合排序并标记降级 |
| hyde | 生成短假设答案用于附加向量召回，再融合和精排。假设文本不作为证据 |
| graph | 沿已命中片段中的明确实体关系扩展，最多两跳，无关联时沿用混合结果 |
| agentic | 依据问题及最多三段各 240 字的片段选择结束、查关系或补查一次。无效指令保留混合结果 |

### 检索测试

读权限可请求 `POST /api/web/v1/kb/{kb}/retrieval`。

```json
{"question":"北辰项目的主管是谁","mode":"graph"}
```

返回 hits、steps、edges、mode 和 latency_ms。hits 按实际排序给出最多五个片段。edges 的 chunk_id 与 document_id 关联命中原文，hop 指明跳数。steps 仅返回固定的步骤代号，无模型内部推理。vector、rrf、rerank 分属不同评分体系，不能跨类型比较绝对值。编号在索引和查询时去除点、短杠和下划线。含编号时词法通道优先搜索该编号。RRF 的平滑项为 60，编号命中通道与图谱扩展通道各计两份排名权重。向量服务故障但词法有结果时保留词法证据。

### 评测

写权限可请求 `POST /api/web/v1/kb/{kb}/evaluations`。同步返回每种策略的指标与逐题明细。一次请求的题数乘策略数不得超过 12，每题至多 20 个本库已发布文档编号。期望集合为空表示无答案题。以下示例的文档编号需替换为实际编号。

```json
{
  "modes": ["vector", "hybrid", "graph", "agentic"],
  "cases": [
    {"question": "北辰项目的主管是谁", "expected_document_ids": ["11", "12"]},
    {"question": "外星探测", "expected_document_ids": []}
  ]
}
```

前五个证据位置中的同文档只保留第一次出现，按去重后的顺序计算命中率、期望文档召回率、首个正确文档的倒数排名 MRR 与二元相关性 nDCG。无答案题单独统计 empty_correct，即完全没有返回片段的比例。没有合适分母时为 null。失败次数单列，P95 取成功请求的延迟。rows.evidence 按返回顺序保留文档 ID、版本、分块 ID、评分与类型。评测首尾核对已发布文档版本，发现变化返回 409，请在版本稳定后重跑。

该接口不生成最终答案。无答案空检率不能替代最终拒答正确率。使用 HyDE、精排或智能补查可能触发额外模型调用。对比报告由浏览器导出，不写入原有独立评测报告表。

## 原文核验（1.4.0）

能力 citation_text 启用时，按当前知识库、来源文档、版本和分块请求 GET /kb/{kb}/documents/{id}/versions/{version}/chunks/{chunk}。返回该段完整解析文本及文件名、页码、章节。页码按 PDF 物理页从 1 开始。原文仅限当前可读且仍在发布的版本。下载原文件时传 GET /kb/{kb}/documents/{id}/download?version={version}。旧客户端省略 version 时下载当前版本。版本已变返回 409，分块不属于此文档或已删除返回 404。不可将新版文件展示为历史回答的依据。响应禁止缓存。
