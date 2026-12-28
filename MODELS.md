# 模型与解析配置

Java 和 Python 各自运行，各自读取本节的环境变量。浏览器只需要连接其中一端。先为 API、索引和调度进程配置相同环境，再重启它们。之后可以在网页切换已配置的预设。

| 变量 | 用途 |
|---|---|
| `RAG_MODEL_PROFILE` | 首次选择 cloud 或 local，默认 cloud |
| `RAG_PROFILE_FILE` | 默认当前工作目录下的 .rag-model-profile。文件存在时优先于环境变量，只保存预设名。多实例或不同工作目录必须指向同一可原子替换的持久文件，每套后端单独设置，目录仅服务账号可写 |
| `DASHSCOPE_API_KEY` | 云端凭据。Java 沿用 Spring AI 的对话、向量和精排配置。Python 沿用 CHAT_MODEL、EMBEDDING_MODEL 和 RERANK_MODEL |
| `RAG_VISION_MODEL` | 云端视觉模型名，默认空。只配置文本模型时不显示图片提问 |
| `RAG_LOCAL_BASE_URL` | 本机或内网 OpenAI 兼容服务，例如 `http://127.0.0.1:11434/v1`。使用 localhost、回环或私有 IPv4 地址，禁止在 URL 携带凭据 |
| `RAG_LOCAL_CHAT_MODEL` | 本地对话模型名，需兼容非流式和流式 chat/completions |
| `RAG_LOCAL_EMBEDDING_MODEL` | 本地向量模型名，需通过 embeddings 返回 1024 维向量和批内 index |
| `RAG_LOCAL_API_KEY` | 可选的本地凭据。留空使用 local-only 占位，绝不复用云端密钥 |
| `RAG_LOCAL_VISION_MODEL` | 可选的本地视觉模型名，支持 image_url 中的 JPEG data URI 与 JSON 文本输出 |
| `RAG_OCR_ENABLED` | 默认 false。开启后按下文选用本机 OCR 或当前预设的视觉模型 |
| `RAG_OCR_PORT` | 默认 0。设置为本机 OCR 端口后优先使用独立 OCR 服务，服务不可达时任务失败并按原机制重试，不转发云端 |

## 本地配置示例

模型名称按本地已安装的实际标识填写。示例只说明服务契约，代码不会安装推理服务器或下载对话模型。

```powershell
$env:RAG_MODEL_PROFILE='local'
$env:RAG_LOCAL_BASE_URL='http://127.0.0.1:11434/v1'
$env:RAG_LOCAL_CHAT_MODEL='your-chat-model'
$env:RAG_LOCAL_EMBEDDING_MODEL='your-1024d-embedding'
$env:RAG_LOCAL_VISION_MODEL='your-vision-model'
$env:RAG_OCR_ENABLED='true'
$env:RAG_OCR_PORT='17861'
```

在开发 VM 上，数据库所有者可从交互式 PowerShell 运行 `.\tools\New-VmMember.ps1 -Username your_name -Department TECH -Admin` 新建系统管理员。省略 -Admin 时只创建普通成员。已有账户不会被提权。

系统管理员在网页侧栏打开“模型设置”并确认切换。普通成员和知识库管理员只可查看。切换后重新索引标有“待重建”的文档，核对任务成功和来源页码。不要同时更改不同机器的预设内容。对话与索引执行期间固定使用开始时的配置，排队任务按领取时的配置运行。切换到云端前先检查数据外发许可并排空待处理任务。云端配置可能发送问题、历史、文档片段、索引文本和图片。已开始的任务不会因切换而停止。

本地配置使用向量和关键词混合检索，停用云端精排。向量标识包含预设、向量服务地址、模型名和维度。旧版标识无法确认来源，需重新索引。对话模型单独变更不影响向量标识。不要用相同模型名覆盖不兼容的向量权重。

## OCR 与图片

可选本机 CPU 识别需要单独启动以下进程，Python 3.11 至 3.13 和 uv 即可。首次运行需准备依赖与随包模型。运行时只监听本机，适合受信主机上的开发环境。多用户主机请隔离运行环境并限制端口访问。两套服务如需独立运行，为其分配不同的端口。

```powershell
$env:RAG_OCR_PORT='17861'
uv run --no-project tools/ocr_local.py
```

在 API 和工作进程同样设置该端口与 `RAG_OCR_ENABLED=true`。OCR 只处理图片和没有可提取文本的 PDF 页，最多识别 30 页。已有文字层的页面直接提取文本。同页图文混排、手写字、合并单元格及阅读次序需人工抽查。Office 文件解压上限 100 MiB、5000 项，表格上限 256 列、20 万单元格。跳过隐藏工作表与隐藏幻灯片，不执行公式，不解析嵌入图表和媒体。幻灯片支持文本、组合形状和表格。

不使用本机 OCR 服务时，设置端口为 0 并开启 OCR 将调用当前预设的视觉模型转录。使用云端预设时这会发送扫描页。本机 OCR 只处理文档转录，图片提问仍需视觉模型。问答会将图片可见信息加入检索条件，使用现有知识库权限、引用校验和会话归属，缺少有效引用时保留独立的观察与建议。

接口与示例见 [Web 契约](contracts/README.md)。代理应允许最大 50 MiB 的文档及 multipart 开销，图片问答的 JSON 请求需容纳 Base64 编码后的体积。长请求需按推理时延设置超时。

## 服务器部署 1.4.0

[rag-deploy](https://github.com/Rayekry777/rag-deploy/tree/v1.4.0) 的 cloud 预设把对话和视觉请求发往外部模型，把向量、精排和 RapidOCR 放在内网。Java 通过 RAG_EMBEDDING_BASE_URL、RAG_EMBEDDING_KEY、RERANKER_ENDPOINT 和 RAG_RERANK_KEY 设置独立推理服务。Python 使用 RAG_INFERENCE_URL 和 RERANK_URL。切换 local 需要额外提供兼容的对话和 1024 维向量服务。容器内回环地址只指向容器本身。
