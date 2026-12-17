# M9 代码审查与回归

复查范围为本机单体的上传、执行、审核、下载。高风险指可能改变用户资料、泄露其他项目内容或重复发布。中风险指造成资源残留、错误重试或明显性能损耗。低风险指可运维性限制。以下用例位于 [HTTP 流程](../../server/src/test/java/dev/studyforge/ProjectFlowTest.java)、[任务状态机](../../server/src/test/java/dev/studyforge/task/TasksTest.java) 和[对象完整性](../../server/src/test/java/dev/studyforge/project/DownloadTest.java)。

## 本轮修正

| 优先级 | 发现和处理 | 反例与结果 |
|---|---|---|
| 高 | 上传保存摘要，但解析直接信任对象。现在 PARSE 在解析前比较长度和 SHA-256。 | `corruptedSourceCannotEnterKnowledgeBase` 在测试桶将同长度文本的 3 次改为 9 次。旧版错误进入 WAIT_CONFIRM。修复后返回 INVALID_INPUT，片段数为零。移除并重新上传后到达 WAIT_CONFIRM。 |
| 高 | 上传登记抛异常时原来无条件删除对象。若数据库已提交而客户端未收到确认，可能丢原件。现在上传和导出都在明确回滚时补偿。重复上传未采用的新对象以及失去提交权的 ZIP 单独丢弃。 | `cleanupRequiresDefiniteRollback` 模拟事务回调。已提交和结果未知都不删，明确回滚时仅删指定对象。测试覆盖回调语义，未模拟数据库断电。 |
| 中 | 手动重试同时唤醒同类已取消的兄弟任务，缺少版本条件。补齐 plan_version，避免旧版本重新进入调度。原领取逻辑已有版本检查。 | `retryDoesNotReviveCanceledSiblingsFromAnotherVersion` 人工构造两个取消版本，重试 v2 后 v1 仍取消，快照只含 v0 和 v2。 |
| 中 | SSE 与轮询共用的快照原先每次开启只读事务并查两次。改成带所属用户和软删除条件的单条 LEFT JOIN。版本和类型条件在 ON 中，保留空草稿。 | 空草稿、其他账号 404、历史版本过滤、取消重试与重复确认均通过。[同负载对比](README.md)按接口和任务分别统计。 |
| 中 | 校验时读取全项目片段后还逐条查引用。现在按项目一次取 ID 与正文，检查偏移范围、摘录和片段哈希。旧格式缺少 sources 时保留顺序号校验。 | `forgedReferenceIsRepairedWithoutDiscardingSiblingQuestions` 与完整交付、部分交付流程通过。仍需在内存保留项目片段，大文件场景未压测。 |

实现见 [MaterialController](../../server/src/main/java/dev/studyforge/project/MaterialController.java)、[MaterialStore](../../server/src/main/java/dev/studyforge/project/MaterialStore.java)、[PackageWork](../../server/src/main/java/dev/studyforge/project/PackageWork.java) 和 [Tasks](../../server/src/main/java/dev/studyforge/task/Tasks.java)。

## 逐段核对

| 路径 | 已有控制与验证 | 仍需注意 |
|---|---|---|
| 上传及访问 | 会话、CSRF、项目所属用户、软删除、文件类型与大小。项目锁内复查内容摘要，数据库唯一键兜底。`singleDocumentLifecycleAndOwnership` 覆盖跨账号上传、进度、SSE、重试、证据和下载。 | 登录态保存在单机内存，重启需要重新登录。当前配置只适合本机演示。 |
| 调度和执行 | 先锁项目再更新任务，耗时准备在事务外。线程池有界，提交被拒可重新调度。`redeliveryAndRepeatedConfirmationCommitOneResultPerStage`、`expiredWorkerCannotCommitEvenAfterReplacementIsRunning`、`cancellationAndNewVersionFenceLateWrites` 覆盖并发写入边界。 | 消息可能重复、推理可能重复收费。Redis 限制投递速率，无法直接保证供应商的并发配额。 |
| 审核及版本 | 证据复核、盲答、最多两轮修复、无合格产物禁止发布。见 `repeatedAmbiguityStopsAfterTwoRepairsWithoutPublishingEmptyZip`、`regenerationFencesStaleRequestsAndReusesOtherParts`、`projectBudgetStopsFurtherGeneration`。 | 同一模型自审会共享偏差。归并依赖规范化和领域规则，遇到复杂同义改写与跨版本语境仍需人工核对。 |
| 导出和删除 | 随机对象键、版本唯一约束、授权后读 ZIP 并核对长度和 SHA-256。`blocksTruncationAndSameLengthCorruption`、`multiDocumentMergeSearchAndDelete` 覆盖损坏与删除。 | 软删除撤销访问并异步清向量，MySQL 历史与 MinIO 对象仍保留。不能承诺物理擦除。 |
| 日志 | 查看任务、模型客户端与对象存储异常路径。业务警告只记录任务标识、阶段或异常类型，模型异常映射固定提示。发布检查只输出文件名和统计。 | 日志框架和第三方调试输出未做全量脱敏验证。不要公开本机配置、请求体、原始服务日志或账户 Cookie。 |

## 运维边界

- **中风险，孤立对象。** 进程在 PUT 后退出、事务未建立、提交结果未知或删除失败均可能留存文件。当前没有自动回收器。排查时在停止写入后对照 document.object_key 和 export_file.object_key，包含软删除与旧版本，保留不确定对象。仅清理已核实未被引用且超过保留期的对象。
- **中风险，服务恢复。** MySQL 保存任务事实。Broker 未就绪或 Redis 不可用时检查投递状态，恢复依赖后等待扫描。Qdrant 可降级并回填，见 `vectorOutageDoesNotBlockExportAndIndexRecoversAfterCompletion`。备份需同时覆盖 MySQL 与 MinIO。
- **中风险，推理成本。** 先按项目预留，成功后按用量结算。响应丢失保留预留额，预算不足会停止后续调用。外部模型服务需要单独确认资料授权和费用。
- **低风险，测量范围。** 浏览器与压测均在同一台 Windows 主机。小样本、短窗口、已有依赖缓存和共享中间件影响结果。没有持续运行、跨机网络或大 PDF 的容量结论。
