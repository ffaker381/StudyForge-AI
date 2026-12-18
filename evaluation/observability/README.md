# M12 请求追踪、监控与架构约束

2026-12-17 在独立 MySQL 测试库上从空库迁移到 V10，连接 RocketMQ、Redis、MinIO 和 Qdrant，91 项通过。H2 环境 88 项通过，跳过 2 项 Qdrant 和 1 项 RocketMQ 环境用例。前端 `npm run build` 通过类型检查和打包。两套测试日志均未检出测试口令、样本正文标记和 Bearer 令牌前缀。

[日志节选](trace.txt)中的请求 A 在任务 20 遇到模拟 503，1.578 秒后被重新认领，最终由任务 24 导出。请求 B 的任务 91 超过测试人为提前的截止时间，迟到结果标记为 stale。手动重试产生请求 C，同一任务重新执行，项目最终只有一条导出记录。

## 从失败记录找回一次生成

用户确认大纲时，接口返回 HTTP 202，表示任务已入队。后续的生成仍有可能失败。打开工作台的失败记录复制请求标识，或在浏览器网络面板找到对应 POST 响应头 `X-Trace-Id`。它是服务端生成的 32 位十六进制字符串。轮询、查看记录和重试各有自己的请求标识。

在已保存的后端日志中查找此次请求，再按任务编号区分并行章节。以下命令在项目根目录执行，按实际情况指定日志路径。

```powershell
$log = '.local/m12real.log'
$trace = Read-Host '输入失败记录中的请求标识'
Select-String -Path $log -SimpleMatch -Pattern "trace=$trace","previousTrace=$trace"
```

- **自动恢复**　如果看到 `code=MODEL_HTTP_503 next=retry`，在同一 trace 下找同一 task 的 `retries=1` 和 `outcome=success`。这时无需手动操作。最后检查 EXPORT 和项目交付状态。单个章节成功不能代表整包完成。
- **手动恢复**　如果看到 `code=DEADLINE_EXCEEDED next=stop`，先查慢阶段和上游状态，恢复后在工作台重试。以 `manual replay` 的 `newTrace` 继续查找。旧线程即使返回，也不能发布已失效的结果。若返回 `INVALID_INPUT`，先修改或替换无效资料。
- **没有失败历史**　自动重试成功时只会保留运行日志与计数。终止失败才写入 `task_failure`。历史接口按项目归属校验，旧版记录的 trace 可以为空。项目只保存最近一轮标识，需按保留期保存服务日志。

## 启用 Prometheus 采集

`GET /ops/prometheus` 默认返回 404。将单独生成的随机令牌放进服务端环境变量 `METRICS_TOKEN` 后重启。未提供令牌或令牌错误返回 401，已登录的业务账号也一样。采集令牌不授予业务 API 权限。不要放入前端环境变量、URL、仓库或工单。远程采集时使用受保护的网络和 TLS。

```yaml
scrape_configs:
  - job_name: studyforge
    metrics_path: /ops/prometheus
    scrape_interval: 15s
    authorization:
      type: Bearer
      credentials_file: /run/secrets/studyforge_metrics_token
    static_configs:
      - targets: ['127.0.0.1:9090']
```

示例适用于采集器与服务共用本机网络。采集器单独部署时调整地址。服务仅暴露应用指标，未启用其他管理接口。

| 指标 | 读法 |
| --- | --- |
| `studyforge_task_queue_seconds` | 任务到期可执行至被认领的时长，按 phase 分组，排除主动退避 |
| `studyforge_task_stage_seconds` | 每次执行的耗时，按 phase 和 success、failed、stale 分组 |
| `studyforge_task_failures_total` | 事务成功提交后记录失败，按阶段、原因类别和 retry 或 stop 区分。具体 HTTP 错误码查日志 |
| `studyforge_model_call_seconds`、`studyforge_model_blocked_total` | 按角色和结果观察实际调用，熔断拒绝单独计数 |
| `studyforge_model_tokens_total` | 分 input、output，区分本地估计和供应商上报。无用量响应不累加，预算仍按原规则预留 |
| `studyforge_leases_expired` | 采样时已过期的主流程租约数，不含 INDEX。短暂过期可另查失败计数的 LEASE_EXPIRED |
| `studyforge_cleanup_due`、`studyforge_cleanup_failed` | 到期可清理和已暂停的对象数。失败时先核实对象引用与存储权限 |
| `studyforge_backlog_sample_timestamp_seconds` | 最近成功采样的 Unix 秒。默认每 15 秒刷新，抓取时不查数据库。多副本读取同一库时取最大值 |

查看近五分钟各阶段的平均排队秒数。计时器输出 `_sum` 和 `_count`，此配置不提供百分位数。

```promql
sum by (phase) (rate(studyforge_task_queue_seconds_sum[5m]))
/ sum by (phase) (rate(studyforge_task_queue_seconds_count[5m]))
```

## 代码边界与复验

- [调度持久化](../../server/src/main/java/dev/studyforge/task/DispatchStore.java)负责抢占投递和确认。发送消息、准备模型或文件结果均在状态事务之外。[状态变更](../../server/src/main/java/dev/studyforge/task/Tasks.java)继续按项目、任务顺序加锁。[任务事件](../../server/src/main/java/dev/studyforge/task/TaskEvents.java)只在事务提交后处理。进程在提交后立即退出可能丢失监控事件，数据库是最终依据。
- [审核汇总](../../server/src/main/java/dev/studyforge/generation/ReviewReport.java)只计算覆盖率和报告。[ArchUnit](../../server/src/test/java/dev/studyforge/ArchitectureTest.java)检查控制器、服务、投递、审核和监控依赖方向。保留错误响应的 `message` 和 HTTP 状态，同时提供 `code` 与 `traceId`。日志只记录诊断字段，指标不使用标识、资料、路径、提示词或模型输出作标签。
- 在 server 目录使用 JDK 21 执行 `mvn clean verify`。只复现两条恢复路径可运行下面的命令。测试的 503 由 AgentExecutor 测试替身注入，模型使用 stub。真实模型的对照记录见 [M11](../checkpoints/README.md)。本阶段未部署独立 Prometheus 服务，测试直接抓取 HTTP 文本。

```powershell
mvn "-Dtest=ProjectFlowTest#traceAndMetricsAcrossTransientFailure+stuckGeneratorLosesPublicationRightsAndCanBeReplayed" test
```

[分套件回归结果](checks.json) · [脱敏故障样例](trace.txt)
