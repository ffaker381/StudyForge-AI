# M10 任务时限、故障恢复与存储清理

[项目首页](../../README.md) · [V8 迁移](../../server/src/main/resources/db/migration/V8__recovery.sql) · [回归记录](checks.json)

## 可见变化

展开项目的“解析详情”或“生成详情”，再展开“失败记录”。此时才读取 `GET /api/v1/projects/{projectId}/failures`。记录按新到旧排列，最多显示 100 条终态失败。记录显示已发起重试只表示服务端已受理，交付结果以当前任务状态为准。自动重试仍在各子任务中展示。

重试入口沿用 `POST /api/v1/projects/{projectId}/tasks/{taskId}/retry`。项目所有者才能重试当前版本和阶段的失败或取消任务。旧记录只供查看。删除或移除资料后，原任务即使不再存在，失败归档也不会因此被覆盖。软删除后用户无法读取历史。

## 截止时间如何生效

[任务状态机](../../server/src/main/java/dev/studyforge/task/Tasks.java) · [恢复与归档](../../server/src/main/java/dev/studyforge/task/TaskRecovery.java) · [工作线程](../../server/src/main/java/dev/studyforge/task/TaskWorker.java)

| 行为 | 总时限 |
|---|---|
| 开始分析 | 分块、归并和规划共用一个窗口。升级前在途项目首次启动时补齐截止时间 |
| 等待确认 | 清空时间，人工编辑不计入 |
| 确认大纲、局部重生成 | 各开启一个窗口，覆盖生成、审核、导出 |
| 自动重试、心跳、重新投递 | 继续原窗口，不能延长 |
| 手动重试 | 新窗口，保留已完成的工作和项目累计模型用量 |

`TASK_DEADLINE_SECONDS` 默认为 1800，必须为正数。投递、领取、续租、预留模型预算及结果提交都检查时限。每秒扫描最多 32 个逾期项目，锁定项目后再次核对。归档一条代表性失败并取消同一版本仍在途的兄弟任务，保留已成功的任务。超时代码为 `DEADLINE_EXCEEDED`。手动重试时，同阶段被取消的并行任务随之恢复。

租约仍用于识别失联的执行者。续租失效时尝试中断准备阶段的工作线程。对不响应 Java 中断的底层调用，能撤销数据库提交权，不能保证立即释放线程或退回已产生的模型费用。数据库不可用时扫描需等服务恢复。时限检查的边界是取得提交权，已开始的短事务可以完成。

## 对象写入和清理

[ObjectJournal](../../server/src/main/java/dev/studyforge/project/ObjectJournal.java) · [MaterialStore](../../server/src/main/java/dev/studyforge/project/MaterialStore.java) · [项目删除](../../server/src/main/java/dev/studyforge/project/ProjectService.java)

```mermaid
sequenceDiagram
    participant W as 上传接口或导出线程
    participant D as MySQL
    participant O as MinIO
    participant S as 清理器
    W->>D: 独立登记 UUID 对象键，OPEN
    W->>O: PUT 原件或 ZIP
    alt 业务提交成功
        W->>D: 同一事务写入业务引用并删除 OPEN 记录
    else 内容重复或丢失提交权
        W->>D: 标为 READY
    else 进程退出或事务没有提交
        Note over D: OPEN 记录保留，等待 3 小时宽限期
    end
    S->>D: 条件更新领取到期记录，写入令牌
    S->>D: 复核对象键、项目状态与引用
    alt 允许清理
        S->>O: 幂等删除
        S->>D: 按令牌结算或延迟重试
    else 关联仍有效或路径不符
        S->>D: FAILED，保留待核查记录
    end
```

- `object_intent` 按对象键唯一，`task_failure` 只关联项目，原任务重置后仍能查看历史。V8 还为 project 增加 deadline_at，为两处引用增加索引。升级后共 13 张业务表。
- 删除单份资料时，清理登记和解除引用在同一事务。项目整体删除使用 `OBJECT_RETENTION_DAYS`，默认 -1 表示保留历史对象。配置为 0 即可在新删除项目的下一轮清理中永久移除文件，正数按天保留。**只影响配置生效后发生的项目删除，已登记的清理计划不会因重新配置而撤销。** MySQL 的文档、片段和历史行仍保留。需要保留文件时保持默认配置。
- 默认每 15 秒最多领取 32 条。清理进程退出后，5 分钟未结算的任务允许接管。删除异常按 30、60、120、240 秒退避，第五次失败进入 FAILED，日志发出 `Object cleanup suspended`。受保护的引用立即停止并告警。对象键只允许本项目的原件和导出 UUID 格式。没有遍历桶、清除历史无主文件或自动删除 V8 前孤立对象的操作。
- 手工排查可用下列只读 SQL。先核对对象状态和引用，再判断是否需人工干预。不要批量重置保护性失败。每个数据库固定使用独立的桶、任务命名空间和向量集合前缀，切换桶前检查待清理记录。

```sql
SELECT reason, status, last_error, COUNT(*) AS jobs, MIN(due_at) AS oldest
FROM object_intent GROUP BY reason, status, last_error;

SELECT task_type, error_code, COUNT(*) AS failures, MAX(failed_at) AS latest
FROM task_failure WHERE replayed_at IS NULL GROUP BY task_type, error_code;
```

## 回归与复跑

2026-12-17 在 Windows 11、JDK 21、规则模型下执行。后端在独立 MySQL 8 容器和真实 Redis、RocketMQ、MinIO、Qdrant 上 52 项通过。默认 H2 环境 49 项通过、3 项按外部服务条件跳过。前端 `npm run build` 通过。详见[分套件计数与浏览器输出](checks.json)。

| 验证点 | 证据 |
|---|---|
| 排队过期、正常心跳逾期、旧线程迟到提交、旧扫描不影响重放、等待确认时清空时限 | [TasksTest](../../server/src/test/java/dev/studyforge/task/TasksTest.java) |
| 模拟生成调用阻塞并在收到中断后返回旧内容。超时后导出为零，重试后只有一个 ZIP。两个账号验证失败归档的读写隔离 | [ProjectFlowTest](../../server/src/test/java/dev/studyforge/ProjectFlowTest.java) |
| 模拟遗留的 PUT 记录，清理器删除真实 MinIO 对象并保留已发布原件，移除资料后验证 NoSuchKey | [ProjectFlowTest](../../server/src/test/java/dev/studyforge/ProjectFlowTest.java) |
| 过期写入、存储故障、保留期、错误引用保护、重试上限与清理中断后接管。对象端使用测试替身 | [ObjectJournalTest](../../server/src/test/java/dev/studyforge/project/ObjectJournalTest.java) |
| 空白资料失败、手动重试、刷新后保留两条记录。完整样本交付 10 题，冲突样本交付 2/10 | [失败记录](history.cjs) · [完整和部分交付](../retrieval/accept.cjs) |

后端按[项目首页](../../README.md)的独立测试库说明运行 `mvn -ntp -B clean verify`。真实环境额外设 `SF_TEST_NAMESPACE=StudyForgeM10Tests`、`SF_TEST_PREFIX=sf_m10tests_`、`MINIO_BUCKET=studyforge-m10-tests`。仅在测试环境使用这些名称。浏览器需要 Chrome，在仓库根目录执行以下命令，SF_UI 指向已连接独立测试后端的前端。

```powershell
npm install --prefix .local playwright-core@1.66.0
$env:SF_UI='http://127.0.0.1:5173'
node evaluation/recovery/history.cjs
node evaluation/retrieval/accept.cjs
node scripts/check-repository.cjs
```

本轮手工构造宕机后的持久化状态和逾期时间，未强杀生产进程、等待真实三小时或测试外部模型计费。极端情况下，底层 PUT 在宽限期和清理完成后才返回仍可能遗留文件。跨进程故障演练和持续负载复测安排在 M13。
