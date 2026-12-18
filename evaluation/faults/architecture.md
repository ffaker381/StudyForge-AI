# StudyForge AI · M13 架构与恢复边界

> 本页保留实验当时的设计和数据。当前版本只为原文片段和知识陈述建立向量索引，见[系统架构](../../docs/architecture.md)。

[实测与口径](README.md) · [后端源码](../../server/src/main/java/dev/studyforge/) · [V1～V10 迁移](../../server/src/main/resources/db/migration/) · [前端](../../client/src/)

## 部署与任务推进

```mermaid
flowchart LR
  UI[Vue 工作台] -->|Session / CSRF| Web
  Web -->|SSE 或轮询| UI
  subgraph JVM[Spring Boot 单体]
    Web[项目与资料 API] --> State[Tasks 状态事务]
    Sender[TaskDispatcher] --> D[DispatchStore]
    Worker[TaskWorker] --> State
    Worker --> File[文件池 PARSE / MERGE / EXPORT]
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
  Index --> Q[(Qdrant 三个集合)]
  Search --> Q
  M -->|独立令牌| Scrape[Prometheus 文本端点]
```

项目按 PARSE、MERGE、PLAN 推进，到 WAIT_CONFIRM 等待人工确认。确认后按章和题批并行 GENERATE，再进入 VALIDATE 和 EXPORT。INDEX 独立扫描。消息提供唤醒信号，数据库保存下一次可运行时间、投递状态、任务状态与执行权。网络请求和推理在状态事务之外。Redis 故障会推迟新投递，向量服务故障时仍可检索已绑定原文和 SQL 命中。

## V10 关系与约束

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

14 张业务表。V8 新增总时限、失败归档和写入意图，V9 加入审核检查点，V10 在项目和失败记录中保存请求标识。审核检查点主键由项目、计划版本、条目、轮次和操作组成。复用还要求输入摘要、模型与提示版本等信息吻合。已接受题目、知识陈述和原文片段分别建立索引，向量点 ID 根据集合、来源行和索引版本确定。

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

[状态事务](../../server/src/main/java/dev/studyforge/task/Tasks.java)先锁项目，再修改任务。租约过期可自动重试，总截止时间耗尽则归档失败等待手动恢复。执行者崩溃没有机会运行 finally，未结算模型调用保留预扣，已上传但未登记的对象由 [清理器](../../server/src/main/java/dev/studyforge/project/ObjectJournal.java) 按写入意图回收。
