# 系统架构

[项目首页](../README.md) · [接口](api.md) · [故障演练](../evaluation/faults/README.md)

## 部署与任务推进

```mermaid
flowchart LR
  UI[Vue 工作台] -->|Session / CSRF| Web
  Web -->|SSE 或轮询| UI
  subgraph JVM[Spring Boot 单体]
    Web[项目与资料 API] --> State[Tasks 状态事务]
    Sender[TaskDispatcher] --> D[DispatchStore]
    Worker[TaskWorker] --> State
    Worker --> File[文件池 PARSE / EXPORT]
    Worker --> Merge[归并池 MERGE]
    Worker --> AI[生成池 PLAN / GENERATE / VALIDATE]
    AI --> Judge[QualityReview 与检查点]
    AI --> Search[绑定证据与 RRF 检索]
    AI --> Agent[AgentClient 与 CallBudget]
    Judge --> Agent
    Repair[TaskRecovery] --> StateDB[(MySQL)]
    Index[IndexSync] --> StateDB
    Clean[ObjectJournal] --> StateDB
    Web --> Clean
    File --> Clean
    Web --> Search
    State --> StateDB
    Search --> StateDB
    D --> StateDB
    State --> Events[提交后事件]
    Events --> M[Micrometer]
    Worker --> M
    Agent --> M
  end
  Sender -->|原子限流| Redis
  Sender -->|任务号与版本| MQ[RocketMQ]
  MQ --> Worker
  Agent --> Model[本地规则或兼容模型接口]
  Clean --> MinIO
  Index --> Q[(Qdrant 片段与陈述)]
  Search --> Q
  M -->|独立令牌| Scrape[Prometheus 文本端点]
```

一次启动按 PARSE、MERGE、PLAN 自动推进，按章和题批并行 GENERATE，再进入 VALIDATE 和 EXPORT。INDEX 独立扫描。消息提供唤醒信号，数据库保存下一次可运行时间、投递状态、任务状态与执行权。网络请求和推理在状态事务之外。Redis 故障会推迟新投递，向量服务故障时仍可检索已绑定原文和 SQL 命中。

## 数据库关系与约束

```mermaid
erDiagram
  app_user ||--o{ project : user_id
  project ||--o{ document : project_id
  document ||--o{ document_chunk : document_id
  project ||--o{ knowledge_concept : project_id
  project ||--o{ knowledge_claim : project_id
  knowledge_concept ||--o{ knowledge_claim : concept_id
  knowledge_claim ||--o{ claim_source : claim_id
  document_chunk ||--o{ claim_source : chunk_id
  project ||--o{ sub_task : project_id
  project ||--o{ artifact : project_id
  artifact ||--o{ validation_record : artifact_id
  project ||--o{ export_file : project_id
  project ||--o{ task_failure : project_id
  project ||--o{ object_intent : project_id
  project ||--o{ review_checkpoint : project_id
```

系统使用 15 张业务表。上图展示有业务关联的 14 张表。独立的 `message_rejection` 按消息摘要记录非法载荷的拒绝原因和时间，不存储消息正文。

- `sub_task` 按项目、计划版本、任务类型和目标键唯一约束。重复启动同一项目时，已存在的任务继续执行。
- `review_checkpoint` 按项目、版本、条目、轮次和操作保存检查点。恢复时校验模型、提示版本和输入摘要，避免将旧结论套用到新题目。
- 原文片段与知识陈述使用独立向量集合。题目与审核记录通过 `artifact` 和 `validation_record` 关联，不依赖向量服务。详见[检索与引用](guide.md#检索与引用)。

## 一次迟到提交如何被拦截

```mermaid
sequenceDiagram
  participant A as 旧执行者
  participant D as MySQL
  participant R as 恢复扫描
  participant B as 新执行者
  A->>D: 条件领取任务并获得令牌 A
  A->>D: 逐项保存已完成的审核
  Note over A: 等待上游响应，进程退出或续租失败
  R->>D: 校验租约、项目状态和令牌
  R->>D: 改为 RETRY_WAIT 并清除令牌
  B->>D: 到期后重新领取，获得令牌 B
  B->>D: 读取有效检查点，继续审核
  opt 旧线程仍然存活
    A->>D: 用令牌 A 尝试发布
    D-->>A: 条件更新为零行，丢弃结果
  end
  B->>D: 复核版本、总时限、租约与令牌后提交
  D-->>B: 发布结果并推进后续阶段
```

[状态事务](../server/src/main/java/dev/studyforge/task/Tasks.java)先锁项目，再修改任务。租约过期可自动重试，总截止时间耗尽则归档失败等待手动恢复。执行者崩溃没有机会运行 finally，未结算模型调用保留预扣，已上传但未登记的对象由 [清理器](../server/src/main/java/dev/studyforge/project/ObjectJournal.java) 按写入意图回收。

## 任务如何恢复

1. 上传完成后自动启动解析。MySQL 在同一事务内更新项目状态并为每份资料创建版本 0 的 PARSE 子任务。所有解析均成功后，仅创建一次 MERGE 任务。归并完成后由 PLAN 任务规划大纲，通过校验后在同一事务内保存计划、切换到版本 1 并创建章节和题批任务。
2. 依次执行 GENERATE、VALIDATE、EXPORT。每步提交结果、检查点和下一步任务。生成草稿经过原文摘录、引用、答案下标检查后才可预览。导出失败重试时只读取已通过的产物。
3. 默认每 350 毫秒扫描到期任务，RocketMQ 消息只含 id 和 version。非法消息仅保存摘要、原因和时间，写入或确认已存在后才应答。未能发送会自动补投，已投递但 15 秒未被领取会再次调度。Redis Lua 令牌桶同时限制全局和单用户投递，满载时延后调度。文件处理和内容生成使用独立的有界线程池。
4. 工作线程领取时取得执行令牌，每 2 秒续租。进程退出后，过期租约通过扫描恢复。临时异常自动重试最多 3 次，间隔为 1、2、4 秒加随机抖动。永久输入错误直接提示用户。取消或删除项目会撤销在途任务提交权限。
5. 重启后重新登录即可查看进度。任务允许重复投递，同一阶段只接受一次有效提交。失败后可在“解析详情”或“生成详情”中展开“失败记录”，查看最近 100 次终态失败以及是否发起过重试。
6. 从解析到导出默认共用 30 分钟总时限（TASK_DEADLINE_SECONDS）。排队、自动重试和阶段切换共享时限。旧版待确认项目显式继续时开始计时。手动重试重新计时，累计用量保留。
7. 上传原件和写入 ZIP 前先在 MySQL 登记，业务事务成功时结算。未发布的遗留对象在 3 小时宽限期后可回收。移除资料时异步清理对应对象。项目删除默认保留历史对象（OBJECT_RETENTION_DAYS=-1），设为非负整数会在新删除项目的保留期结束后移除原件和各版 ZIP。详见[清理策略与异常排查](../evaluation/recovery/README.md)。

配置见 [.env.example](../.env.example)。`TASK_GLOBAL_RATE` 和 `TASK_USER_RATE` 默认每秒 20 和 4 次，按每秒额度设置桶容量。`TASK_LEASE_SECONDS` 默认 30 秒，最短 6 秒。共用基础设施的不同数据库使用不同 `TASK_NAMESPACE`，隔离主题、消费组和限流键。规划及生成使用独立有界线程池，单实例默认两个执行线程。

## 进度推送与资源隔离

- 进度在事务提交后触发。Redis Pub/Sub 只广播项目变更，订阅者按项目共享 MySQL 读请求。每 10 秒对账，慢连接只保留最新待发快照，终态优先。Redis 通知无法替代共享登录会话。

- 解析和导出共享两个线程，归并单独一个线程，规划、生成、审核共享两个线程。每池等待队列容量 16。每个服务实例内的远程对话并发由 `MODEL_CONCURRENCY` 控制，默认 2，可设 1～32。许可等待上限 2 秒，并受模型超时和项目剩余时间限制。等待失败不扣预算。此限制不覆盖本机嵌入推理。
- 未分类异常、数据约束冲突和 SQL 语法错误停止自动重试。临时连接、数据库锁冲突等沿用原任务重试上限。章节和题批保存时遇到明确的锁冲突，会先用已有结果重试一次事务提交，重新校验租约。可按 trace 查找失败类型和应用代码位置。新增指标 `studyforge_model_admission_rejected_total` 和 `studyforge_review_decisions_total` 记录等待失败与检索降级情况。按执行次数计数，重试可能重复计入。

### 章节选材与审核

[EvidenceSelector](../server/src/main/java/dev/studyforge/generation/EvidenceSelector.java) 用章节标题、重点与学习目标组成一次混合查询。检索层对全文和向量结果执行 RRF。选材保留原顺序，最多取 32 个不同片段，检索不可用时用章节已绑定的原文。并发首次选材可能重复发起查询，只有最先提交的排序生效。

[QualityReview](../server/src/main/java/dev/studyforge/generation/QualityReview.java) 先核验证据状态、来源、偏移、摘要和所属章节。手册逐字引用直接保留，只对改写内容做语义审核。遗漏或不合格时直接使用已核验的原文。题目汇合后全局判重。格式、答案出错或题意超出原文范围时，优先根据已核实的同一段原文重出一题并复审。错引、重复等造成的其他缺口由[本地匹配](../server/src/main/java/dev/studyforge/generation/RepairMatcher.java)统一分配。只使用本章尚未使用的可出题原文，匹配时避开上一轮失败来源，优先未覆盖的考点。保留项目总题量上限 100，不再单独限制匹配题位数。

补题不再发起检索或请求模型分配证据。改写和复审仍受项目预算与任务时限约束。重试时按输入摘要复用有效检查点，再做全局判重。题目最多修复两轮，部分通过则标明缺口，全部失败不发空包。

## 工程结构

| 位置 | 内容 |
|---|---|
| [server](../server/) | Java 21、Spring Boot 3、Spring Security、MyBatis-Plus、Flyway |
| [client](../client/) | Vue 3、TypeScript、Vite，含登录注册和工作台 |
| [docker-compose.yml](../docker-compose.yml) | 默认 MySQL 8、MinIO、Redis、RocketMQ、Qdrant |
| [V1 迁移](../server/src/main/resources/db/migration/V1__users_and_projects.sql) | 用户与项目表、外键、索引。后续表按阶段追加迁移 |
| [V2 迁移](../server/src/main/resources/db/migration/V2__single_document.sql) | document、document_chunk、artifact、export_file |
| [V3 任务表](../server/src/main/resources/db/migration/V3__durable_tasks.sql) · [V4 升级](../server/src/main/resources/db/migration/V4__resume_legacy_outlines.sql) | 子任务、调度与租约索引，兼容旧版待确认项目 |
| [任务调度与状态机](../server/src/main/java/dev/studyforge/task/) · [阶段处理](../server/src/main/java/dev/studyforge/project/PackageWork.java) | 投递、领取、续租、重试、进度与内容提交 |
| [解析器](../server/src/main/java/dev/studyforge/document/SourceParser.java) · [单章生成](../server/src/main/java/dev/studyforge/generation/StudyPack.java) · [离线模板](../server/src/main/resources/offline/quiz.html) | 内容处理与导出 |
| [知识归并](../server/src/main/java/dev/studyforge/knowledge/) · [检索与索引](../server/src/main/java/dev/studyforge/retrieval/) | V5 增加概念、陈述、证据与索引状态，V6 创建 MySQL 中文全文索引 |
| [自动规划](../server/src/main/java/dev/studyforge/project/PlanService.java) · [生成](../server/src/main/java/dev/studyforge/generation/AgentExecutor.java) · [用量](../server/src/main/java/dev/studyforge/generation/CallBudget.java) | 结构化大纲、分配考点、按章汇合、预算预留与结算 |
| [审核](../server/src/main/java/dev/studyforge/generation/QualityReview.java) · [独立作答](../server/src/main/java/dev/studyforge/generation/Critic.java) · [V7 迁移](../server/src/main/resources/db/migration/V7__validation_record.sql) | 逐项审核、跨批判重、有限修复和审核记录 |
| [请求追踪与监控](../server/src/main/java/dev/studyforge/ops/) · [任务事件](../server/src/main/java/dev/studyforge/task/TaskEvents.java) · [V10 迁移](../server/src/main/resources/db/migration/V10__trace.sql) | 请求标识、提交后失败计数、模型耗时与清理积压 |
| [审核检查点](../server/src/main/java/dev/studyforge/generation/ReviewCheckpoints.java) · [模型熔断](../server/src/main/java/dev/studyforge/generation/ModelCircuit.java) · [证据规则](../server/src/main/java/dev/studyforge/generation/EvidenceRules.java) · [V9 迁移](../server/src/main/resources/db/migration/V9__review_checkpoints.sql) | 分项判定、修复结果复用、熔断恢复与规则复核 |
| [时限与失败归档](../server/src/main/java/dev/studyforge/task/TaskRecovery.java) · [对象清理](../server/src/main/java/dev/studyforge/project/ObjectJournal.java) · [V8 迁移](../server/src/main/resources/db/migration/V8__recovery.sql) | 跨阶段时限、失败历史和对象写入登记 |
| [演示样本与预期结果](../evaluation/README.md) | 有意设计的重复、互补、版本差异和冲突资料 |
