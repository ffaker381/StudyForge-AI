# StudyForge AI 工程加固验收

2026-12-17 · M13 后的 P0 与 P1 · Windows、JDK 21、单机 Docker

## 验收结果

| 环境 | 通过 | 条件跳过 | 失败或错误 | JaCoCo 行 | JaCoCo 分支 |
|---|---:|---:|---:|---:|---:|
| [H2、内存存储、进程内投递](h2.json) | 97 | 4 | 0 | 82.62% | 69.98% |
| [MySQL 8、Redis、RocketMQ、MinIO、Qdrant](integration.json) | 101 | 0 | 0 | 90.93% | 75.58% |

两行对应同一套测试，按环境分别执行 `mvn clean verify`。JSON 摘录来自 Surefire 各测试套件和 JaCoCo 根节点计数。H2 跳过真实限流、异常消息投递、Qdrant 故障和检索基准。两次构建都通过 Spotless 与 JaCoCo，行覆盖率下限 80%，分支覆盖率下限 65%。门槛针对整个服务端。运行后可查看 `server/target/site/jacoco/index.html`。

[前端组件测试](../../client/tests/materials.test.ts) 4 项通过，覆盖断线后快照恢复与旧事件隔离、失败提示与防重复重试、无合格产物时隐藏重试、身份失效后停止重连。执行了 npm ci、npm test 和 npm run build。组件挂载使用 jsdom。

## P0 故障处理

| 故障 | 服务端行为 | 排查入口 |
|---|---|---|
| 参数错误、约束冲突或数据库不可用 | 保留对应 HTTP 状态及请求标识。只有注册时的重名才提示用户名重复 | [API 映射](../../server/src/main/java/dev/studyforge/ApiErrors.java)、[任务分类](../../server/src/main/java/dev/studyforge/task/TaskFailure.java) |
| 模型大纲出现重复、遗漏或未知知识点 | 在项目预算内附带校验原因重新规划一次。再次不合格归为 `MODEL_INVALID_PLAN`，停止自动重试，用户可手动重试 | [规划实现](../../server/src/main/java/dev/studyforge/project/PlanService.java)、[测试](../../server/src/test/java/dev/studyforge/project/ModelPlanTest.java) |
| 无法解析的投递或非法 id、version | [V11](../../server/src/main/resources/db/migration/V11__message_rejection.sql) 以 SHA-256 为主键，保存原因和首次隔离时间。隔离写入失败时让 MQ 重投，原始消息不入库 | [投递器](../../server/src/main/java/dev/studyforge/task/TaskDispatcher.java)、[真实投递测试](../../server/src/test/java/dev/studyforge/ProjectFlowTest.java) |
| 调度、心跳或回收的单项异常 | 单项捕获并记录计数，其他项继续处理。部分共享依赖故障会提前结束当前投递批次，避免逐条超时 | [隔离测试](../../server/src/test/java/dev/studyforge/task/SchedulerIsolationTest.java) |
| Qdrant 长时间不可用 | [索引任务](../../server/src/main/java/dev/studyforge/retrieval/IndexSync.java)持久化失败计数，按 6、12、24 秒递增至最多 900 秒。第 5 次失败记警告，成功批次重置计数。故障期间保留 SQL 检索 | 查看 `studyforge_index_stalled` 和任务的 `next_run_at` |

真实 Broker 连续投递两条相同的畸形消息，两次都触发隔离计数，数据库只有一条摘要。该表用于排查，无法从摘要恢复消息内容。当前没有自动清理策略，长期运行要关注记录增长。

## P1 就绪检查与告警

- `GET /health` 只检查 HTTP 进程，返回 200 和 `UP`。存活探针使用该接口。
- `GET /ready` 返回 200 和 `READY`，首次采样前、依赖检查失败或成功样本超过 30 秒时返回 503 和 `UNAVAILABLE`。后台每轮完成后约 10 秒再检查数据库、对象存储和投递链路，HTTP 请求直接读取缓存。RocketMQ 模式检查 Redis 和 Broker。新主题首次投递前允许探测自动建主题的默认路由。该探测不保证每次写入都能成功。
- Qdrant 和外部模型可独立降级，不纳入整机就绪条件。建议单独查看索引和模型告警。

**实际演练**　先在空 MySQL 库迁移 V1～V11，使用新主题，提交首个任务前取得 200。另在独立测试栈运行一次 Redis 停启演练，顺序观察到以下响应。演练是单独执行的本地检查，未计入上表，也不会在公共 CI 停启共享服务。

| 操作 | /ready | /health |
|---|---|---|
| 初始采样通过 | 200 READY | — |
| 停止测试 Redis，等待探测 | 503 UNAVAILABLE | 200 UP |
| 恢复测试 Redis，等待重新采样 | 200 READY | — |

**接入监控**　设置独立的 `METRICS_TOKEN`，把同一令牌写到采集端凭据文件。未配置时 `/ops/prometheus` 返回 404。按[采集示例](../../ops/prometheus.example.yml)调整目标、端口和凭据路径。示例假定采集器与应用在同一主机网络上，应用默认占用 9090，Prometheus 的 Web 监听端口需另选。保留任务名 `studyforge`，将[告警规则](../../ops/alerts.yml)放在配置旁。

11 条规则覆盖采集失败、实例未就绪、采样停滞、索引长期失败、投递积压、租约过期、清理失败、非法消息、调度异常、模型熔断和多次任务终止。阈值是本项目初始值。事件计数按实例与标签组合分别评估。新出现的计数器会检查首个采样值，采集长时间中断后恢复也可能再次触发，应结合日志确认。

在 ops 目录用 promtool 3.5.0 执行以下验证。[规则用例](../../ops/alert-tests.yml)覆盖触发、恢复、首次采集已发生隔离以及短暂未就绪。

```sh
promtool check config --syntax-only prometheus.example.yml
promtool check rules alerts.yml
promtool test rules alert-tests.yml
```

## 复核与边界

- [构建与本地测试](../../README.md)提供默认环境和独立 MySQL 的运行方法。真实联测使用隔离的库、桶、消息命名空间和集合前缀。Redis、MinIO、RocketMQ 镜像版本与 [CI 配置](../../.github/workflows/ci.yml)一致。
- GitHub Actions 为推送和拉取请求设置两种后端环境、前端和告警检查。工作流通过 actionlint 1.7.7。本次未推送到 GitHub，未运行托管任务，也未部署 Prometheus 或通知接收端。
- 运行 `node scripts/check-repository.cjs` 复核 15 张表、61 个 Java 主源码文件。按历史口径，服务端主目录 7,720 行、服务端测试 3,062 行、前端 src 1,602 行，共 12,384 非空行。Spotless 全量格式化会改变行数，前端 tests 和运维配置没有计入。
- 使用模型桩和本地 HTTP 模拟模型故障。[M13 结果](../faults/README.md)保留为历史证据。本次没有重跑完整压测、外部模型内容评测或浏览器端到端演练。
