# RAG Java 1.4.0

Java 21、Spring Boot 3.5.11 和 Spring AI 1.1.2 构建的独立知识库后端。使用 PostgreSQL + pgvector 存放文档版本、任务、分块和向量，Redis 管理登录状态和缓存，MinIO 保存原件。

[从空库部署](https://github.com/Rayekry777/rag-deploy/tree/v1.4.0) · [共用前端](https://github.com/Rayekry777/rag-web/tree/v1.4.0) · [Python 版本](https://github.com/Rayekry777/rag-py/tree/v1.4.0)

## 快速验证

完整系统从部署仓开始，克隆时将本仓库目录命名为 `rag-java`。仅验证 Java 源码需要 JDK 21 和 Maven 3.9，首次运行需下载依赖。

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
