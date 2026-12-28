# Java 开发数据库与迁移

## 环境和执行顺序

- PostgreSQL 配合 pgvector 0.8.7，向量 1024 维。基线数据结构以 [V1](src/main/resources/db/migration/V1__baseline.sql)、[V2](src/main/resources/db/migration/V2__account.sql) 和 [V3](src/main/resources/db/migration/V3__durable_index.sql)、[V4](src/main/resources/db/migration/V4__embedding_space.sql)、[V5](src/main/resources/db/migration/V5__retrieval.sql) 为准。应用只执行 JPA validate，尚未接入自动迁移器。
- 新库由 DBA 创建独立数据库、受限账号和 vector 扩展。使用对象所有者依次在同一事务执行 V1、V2、V3、V4、V5，失败回滚。V1 仅面向空库，不能重复运行。已删除旧的重建和示例数据脚本。
- 已有库先备份并比对十张存量表。匹配时按已安装版本依次补 V2、V3、V4、V5。迁移前核对原用户 ID、部门授权、会话归属与原对象存储。先停发旧会话，在应用专用 Redis 范围内注销旧凭证。V2 不创建任何默认账号。若切回旧系统，先禁用新账户登录并撤销令牌，保留新增表和所有原数据，避免恢复演示认证。
- 1.4.0 在空库完成 V1 至 V5 并通过 JPA 校验，共 12 张业务表。

## 数据边界

| 表 | 用途与关键约束 |
| --- | --- |
| kb_account | 正整数主体 ID，用户名唯一。密码只保存 Spring Security 生成的 `{bcrypt}` 编码，角色 MEMBER 或 ADMIN。enabled 默认关闭 |
| kb_knowledge_base、kb_permission | 归属部门、公开与删除标记，按库和用户或部门授权，READ、WRITE、ADMIN 逐级授权 |
| kb_document、kb_doc_chunk | 文件、当前版本、分块、页码和章节。检索按文档、库、版本和删除标记过滤。全文 GIN 与向量索引见 V1 |
| kb_index_task | 目标版本唯一、不可变输入、提交者、重试时间、执行代次和租约。详情见下方 |
| kb_chat_session、kb_chat_message | UUID 会话、用户、固定知识库集合、消息和 JSONB 引用。本人访问，写入再次检查身份 |
| kb_answer_feedback | 关联私有会话的助手消息 |
| kb_eval_dataset、kb_eval_result | 标注和评测结果，评测不创建聊天会话 |

## 首个账户

通过受信管理流程分配唯一用户 ID，存量用户保留原 ID。使用 `PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(password)` 生成摘要。应用只接受带 `{bcrypt}` 前缀的结果，输入最多 72 个 UTF-8 字节。用参数化 SQL 写入 `kb_account(id, username, password_hash, department_id, role, enabled)`。核对已有资源归属后启用。不要把口令或摘要放进仓库。应用没有内置管理员。部署仓首次初始化会随机生成独立的管理员密码，未接入企业 SSO。

## V3 部署与恢复

先停止旧版写入和工作进程，确认 PENDING、RUNNING 已排空并逐一核对旧失败文档，再执行 V3。V3 为 DONE 文档建立当前原件的基线记录，不能重建旧版已经删除的原件。旧任务的 target_version 为空，不被新队列领取。只迁移已核对的数据库，应用切换与数据库回滚须分别制定方案。

kb_document.version 和 desired_version 分别记录生效版本和目标版本。新任务提交时取消未完成的旧任务。worker 通过 SKIP LOCKED 领取，租约 15 分钟，按嵌入批次续租，最多三次。模型与对象存储调用都在发布事务外。发布时重新验证文档、目标版本、执行代次、租约、用户和写权限，单事务写入分块、切换原件并更新状态。保留上一版分块，历史成功原件保留用于重新索引。软删除后用户无法再读取。对象存储保留期和未引用对象回收仍待配置。

## V4 向量空间

增加 kb_doc_chunk.embedding_space，类型 varchar(100)，非空。旧行保留 legacy，不能与新模型混检。新行保存配置指纹，全文、向量与 HyDE 召回均按当前空间过滤。先排空旧任务，执行 V4 后再启动新版进程，按库重建原件。回退时保留新增列，避免旧应用读到多个模型的向量，先停用检索并统一重建。开发库 rag_java_web_dev 在没有文档和在途任务时已应用 V4。

## V5 词法索引与关系边

开发库 rag_java_web_dev 已执行 [V5](src/main/resources/db/migration/V5__retrieval.sql)。迁移为 kb_doc_chunk 新增可空 search_text，建立 GIN 表达式索引。kb_graph_edge 以 chunk_id、subject、predicate、object 为主键，分块删除级联删除关系。关系与分块在同一事务写入，只有当前已发布版本可访问。旧分块 search_text 为空时提示重建。上线前暂停索引写入并评估建索引锁表时间。回退应用时可保留新增列和表。
