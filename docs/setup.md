# 本地部署与配置

[项目首页](../README.md) · [升级说明](upgrade.md) · [运行排障](operations.md)

## 从新环境启动

需要 JDK 21、Maven 3.9、Node.js 22.12+ 和 npm，以及 Docker Compose v2 或独立的 MySQL 8、MinIO、Redis、RocketMQ 和 Qdrant。下列命令从项目根目录执行。用 `mvn -v` 确认 Maven 使用 JDK 21。Windows 如有多个 JDK，可在当前终端设置 `$env:JAVA_HOME` 与 `$env:PATH`。

1. 如果还没有 `.env`，复制 [.env.example](../.env.example) 并给 `MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD` 和 `MINIO_ROOT_PASSWORD` 设置不同的随机字母数字串（建议至少 24 位）。不要提交此文件。默认仅绑定本机回环地址。

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   # 编辑 .env 后运行
   docker compose config -q
   docker compose up -d mysql minio redis namesrv broker qdrant
   docker compose ps
   ```

   如果使用已有 MySQL，从上面的启动命令去掉 mysql，准备专用空库与该库的读写、建表和迁移权限，在 `.env` 配置 MYSQL_HOST、MYSQL_PORT、MYSQL_DATABASE、MYSQL_USER、MYSQL_PASSWORD。Flyway 建表，数据库本身需要预先存在。

   只需要 MinIO 时执行 `docker compose up -d minio`。首次启动通过 [Dockerfile](../infra/minio/Dockerfile) 编译固定版本的 MinIO，需访问 Go 模块代理，可能耗时几分钟。已有可用镜像时，可将 `MINIO_IMAGE` 设为镜像名并运行 `docker compose up -d --build minio`。旧配置若无法拉取 `minio/minio`，请清空该变量后重建。SDK 默认连接 127.0.0.1:19000，首次写入创建私有桶。连接独立服务时配置 MINIO_ENDPOINT、MINIO_ACCESS_KEY、MINIO_SECRET_KEY、MINIO_BUCKET。

2. 在第一个终端启动后端。应用从项目根目录或 server 运行时均能读取根目录的 `.env`。默认 API 地址为 `http://127.0.0.1:9090/api/v1`。

   ```powershell
   Set-Location server
   mvn spring-boot:run
   ```

3. 在第二个终端启动前端。开发服务器将 `/api` 代理给本机后端。打开 [工作台](http://127.0.0.1:5173)，选择“创建账号”。

   ```powershell
   Set-Location client
   npm ci
   npm run dev
   ```

4. 终端中 Ctrl+C 停止前后端。在项目根目录用 `docker compose stop` 停止容器并保留数据卷。已有数据卷不会因修改 `.env` 自动重设口令。

### 中间件

宿主机应用连接 `127.0.0.1:9876`，Broker 发布本机地址和 10911 端口。首次启动需要等待 Broker 注册，首次投递可能需要数秒。broker-storage 初始化卷权限后正常退出。Redis 宿主机端口默认为 16379。Qdrant 默认连接 `http://127.0.0.1:16333`。可通过 QDRANT_URL 指定独立服务。初次构建会下载模型和 ONNX Runtime 依赖。

<a id="help"></a>

### 常见问题

| 现象 | 建议检查 |
|---|---|
| API 连不上或登录后返回 403 | 先访问 [默认会话接口](http://127.0.0.1:9090/api/v1/auth/session)。修改 SERVER_PORT 后重启 Vite。登录后刷新 CSRF，后端重启后重新登录。 |
| MySQL 拒绝连接或 Flyway 无法迁移 | 用 `docker compose ps` 确认健康，核对已有卷初始化时的用户名和密码，以及目标库权限。新口令不会自动更新旧卷。保留原卷并先备份。 |
| 上传或下载失败 | 检查 MinIO 端口、桶和认证。上传原件在解析时复核长度和 SHA-256，校验失败可在资料页移除后重新上传。ZIP 校验失败请重新生成。 |
| 任务一直等待 | 看生成详情中的阶段和投递状态。旧版 WAIT_CONFIRM 项目请点击“继续生成”。其他待执行任务检查 `docker compose ps` 及 `docker compose logs --tail 60 namesrv broker redis`。不同数据库应隔离 TASK_NAMESPACE、QDRANT_PREFIX 和 MINIO_BUCKET。 |
| 报告提示向量降级或模型超时 | 检查 Qdrant 和本地模型健康。向量降级仍可查 SQL，索引异步补齐。模型超时可在恢复后重试，检查剩余预算。 |
| 有题目未交付 | 先看报告中的冲突、证据与修复结果。资料不足时可补充可靠资料后重新生成学习包。缺题不代表下载损坏。 |

本机演示结束后用 Ctrl+C 停止各服务，按上文停止容器。关闭开发环境不会清空数据卷，后台清理在应用运行时执行。[风险与数据保留](../evaluation/recovery/README.md)中列出了具体边界。

## 模型配置与隐私

- **按题续审**　审核时按题号、段落、操作和轮次保存判定及有效修复输出。重试时校验已核实的证据、输入、模型、端点、提示版本和 24 小时有效期。恢复后仍按原顺序执行跨批去重并重新计算覆盖率。发布和清理检查点在同一事务内完成。
- **模型故障**　请求超时取模型配置与本轮剩余时限的较小值。连续 3 次临时通信故障后，当前进程暂停模型请求 5 秒，然后允许一次探测。熔断拦截不计调用额度，已发送但没有用量的请求保守保留预留值。模型失败不会自动变成规则审核通过。
- **部署边界**　同一业务库的所有工作进程需使用相同的模型、桶、向量前缀及调度配置。调度器直接扫描数据库，单独切换 MQ 命名空间无法隔离共用数据库中的任务。不同环境必须使用独立数据库。

- 如需本机真实推理，按 [本地模型配置](../evaluation/local-model/README.md) 安装独立的可选适配器。前端标明当前模型和提示版本。脚本只监听本机，模型权重不进入仓库。

- 默认 `MODEL_MODE=stub`，规划按可用知识点的稳定顺序分组，重点词用于调整摘录和题目优先级。页面显示模拟调用与估算 Token，没有真实模型费用。
- 如需远程规划、生成与审核，在项目根目录的 .env 设置 `MODEL_MODE=openai`、`MODEL_BASE_URL`（如服务商提供的 API 根地址，含 /v1）、`MODEL_NAME` 和 `MODEL_API_KEY`，再重启后端。服务需支持 /chat/completions、JSON 对象输出和 max_tokens。使用自己信任的 HTTPS 服务。启用后，目标、概念目录、冲突说明、章节重点、已分配原文摘录及待审核的内容会发送给该服务。密钥仅由服务端读取。小模型可能返回不合格甚至泄露答案的题目，演示建议先用本地模式。文本抽取和默认归并在本地完成。另设 `SEMANTIC_MERGE=true` 时，自动归并阶段会向所配置的模型发送最多 8 对候选原句。默认关闭此选项。
- 每个项目默认共用 60 次调用额度，含可选语义归并、规划、生成、远程审核和改写。补题证据在本地分配，不消耗模型额度。项目 Token 预算为 100000。可在 .env 设置 `MODEL_CALL_BUDGET`、`MODEL_TOKEN_BUDGET`、`MODEL_TIMEOUT_SECONDS`。每次调用前通过项目行锁预留次数和 Token，释放事务后请求模型，返回后按 usage 结算。超时、进程崩溃或未返回用量时保留预留额。Token 预估并非服务商账单上限。未分到可出题证据的批次直接记录缺口，不发起模型调用。
- 规划或生成超预算时项目进入 FAILED，子任务显示 BUDGET_EXCEEDED，停止本轮未完成任务。提高服务端预算并重启后可以重试。已完成的章节与批次不重新生成。审核期间耗尽额度则保留通过项，在报告中标明审核预算不足。用量记录复用 project.usage_json，大纲复用 project.plan_json。

- 运行可选的本地 Qwen 固定样例前，按 [本地模型配置](../evaluation/local-model/README.md) 准备模型权重及 Node 依赖，确保 19107 端口空闲。项目根目录执行 `node evaluation/agent/loopback.mjs`，适配器使用临时密钥和回环地址。
