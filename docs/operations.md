# 运行与排障

`GET /health` 返回 `UP` 表示进程可响应。`GET /ready` 使用后台探测结果，依赖可用时返回 200，采样失败或过期时返回 503。向量和模型服务故障单独处理。[监控与处置](../evaluation/hardening/README.md)包含采集配置、告警测试与故障演练结果。

[追踪实验](../evaluation/observability/README.md)覆盖自动重试、手动恢复和监控隔离。遇到任务失败，先复制失败记录中的请求标识，或从响应头获取 `X-Trace-Id`，再按 `trace=` 检索服务端日志。`GET /ops/prometheus` 默认关闭，配置单独的 `METRICS_TOKEN` 后使用 Bearer 令牌采集。

## 从工作台定位故障

先从失败历史或提交请求的 `X-Trace-Id` 取标识，按 `trace=` 筛选日志，再用任务号收窄到一个章节。手动重试后按 `previousTrace` 找下一轮。HTTP 202 只说明请求已受理。采集端点默认关闭，配置和 PromQL 见 [采集配置](../evaluation/observability/README.md)。

| 现象 | 如何判别 | 处理与复核 |
|---|---|---|
| 已入队很久，attempt 未增加 | 对照 next_run_at、dispatch_until、dispatch_status。DISPATCH_ERROR 时查看 dispatch failed 的异常类型 | Redis 超时先恢复连接，MQClientException 先查 NameServer 和 Broker 注册。等调度器再次扫描，核对 RECEIVED 和阶段进度。不要直接改任务为成功 |
| 消费积压但项目已完成 | 对比同一消费组各队列的 Broker Offset 与 Consumer Offset，核对任务 attempt 和导出版本 | 启动原消费组，观察位点追平。复查尝试、预算和导出行数。新建组或跳过位点会改变排障证据 |
| 向量检索降级 | 搜索结果 degraded 为真、日志提示 SQL 降级、INDEX 处于 INDEX_RETRY | 检查集合维度、连接和写入权限。恢复后等索引补偿，复查 degraded 为假、命中所属项目且有效点数与 SQL 一致 |
| 审核反复失败 | 区分 INVALID_JSON、TIMEOUT、鉴权错误和 CIRCUIT_OPEN。核对模型用量和检查点 | 修复上游格式或鉴权，再按失败状态选择重试。预算包含未结算的预留。不要直接删除检查点或清空预算 |
| 超时或旧线程返回 | 过期租约观察 LEASE_EXPIRED 与 next=retry。总截止观察 DEADLINE_EXCEEDED 与 next=stop | 前者等自动重领。后者检查原因后手动重试，确认旧结果没有发布。stale 表示失去提交资格 |
| 存储写入后服务退出 | 核对 OPEN 意图、due_at、原件与导出引用。结合 cleanup_due、cleanup_failed 和采样时间 | 未到期先等待。PROTECTED 先核实引用，REMOVE_FAILED 检查存储权限与连通性。仅对已确认无引用的对象恢复清理，禁止按桶扫描直接删除 |

## 只读核查

在具备项目访问权限的诊断连接中设置目标项目号。时间以 UTC 为准。下列查询只输出状态、数量和时间。

```sql
SET @pid = 1;
SELECT id, plan_version, task_type, status, dispatch_status, attempt, retry_count,
       error_code, next_run_at, dispatch_until, lease_until
FROM sub_task WHERE project_id=@pid ORDER BY id;

SELECT plan_version, COUNT(*) AS exports FROM export_file
WHERE project_id=@pid GROUP BY plan_version;
SELECT reason, status, last_error, COUNT(*) AS items, MIN(due_at) AS earliest
FROM object_intent WHERE project_id=@pid GROUP BY reason,status,last_error;
SELECT plan_version, operation, COUNT(*) AS saved FROM review_checkpoint
WHERE project_id=@pid GROUP BY plan_version,operation;
```

## 历史演练证据

[故障数据](../evaluation/faults/runs/faults.json)中第 7 次审核中断后，已保存的 6 条判断被复用。重启后原请求没有结算事件，项目保留预扣，最终题面与对照一致。[重启对账](../evaluation/faults/runs/consistency.json)中 4 个消费队列各落后一个位点。任务和导出已经成功，重新消费后位点追平，11 份导出保持不变。

监控有采样间隔，实例重启后计数器重新开始。需要查一次具体故障时，以数据库状态和对应日志为准。脚本中缩短租约、提前到期、强杀 JVM 的操作只适用于隔离测试。
