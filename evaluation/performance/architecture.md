# StudyForge AI 实现图

> 本页保留实验当时的设计和数据。当前版本只为原文片段和知识陈述建立向量索引，见[系统架构](../../docs/architecture.md)。

> 本图对应 M9 的 V7 数据库。后续 [M10 恢复与对象清理](../recovery/README.md)补充了 V8 的两张表与事务时序。

[返回 M9](README.md) · [源代码](../../server/src/main/java/dev/studyforge/) · [迁移](../../server/src/main/resources/db/migration/)

## 单体部署与数据边界

```mermaid
flowchart TB
  UI["Vue 工作台"] -->|Cookie + CSRF| Web
  Web -->|SSE / 进度快照| UI
  subgraph App["Spring Boot · 同一个 JVM"]
    Web["认证、项目、资料、任务 API"]
    Repo["项目 / 大纲 / 产物事务"]
    D["TaskDispatcher"]
    W["TaskWorker · 领取后续租"]
    File["文件池 · PARSE / MERGE / EXPORT"]
    AI["生成池 · PLAN / GENERATE / VALIDATE"]
    S["Retrieval · 绑定证据 + RRF"]
    I["IndexSync · 独立扫描 INDEX"]
    Web --> Repo
    Web --> S
    W --> File
    W --> AI
    AI --> S
    W -->|校验版本和租约| Repo
  end
  Repo <--> DB[(MySQL 8)]
  DB -->|到期任务| D
  D -->|Lua 限流| R[(Redis)]
  D -->|任务 ID 与版本| MQ[RocketMQ]
  MQ --> W
  Web <-->|上传与下载| O[(MinIO)]
  File <-->|读原件 / 写 ZIP| O
  DB <--> I
  I --> B[BGE 中文嵌入]
  B --> Q[(Qdrant)]
  S -->|关键词与原文复核| DB
  S -->|向量召回| Q
  AI <--> M["规则实现 / 兼容 Chat Completions 的模型"]
  UI -->|下载并解压| Z["静态手册、报告、离线题库"]
```

[调度](../../server/src/main/java/dev/studyforge/task/TaskDispatcher.java)与[执行](../../server/src/main/java/dev/studyforge/task/TaskWorker.java)同进程。两个执行池各 2 线程，队列各 16。工作线程准备结果，短事务发布。MySQL 保存可重建的原文片段、证据定位和状态，原文件及 ZIP 在 MinIO。向量集合为 `document_chunks`、`knowledge_claims` 和 `quiz_questions`，名称前可加命名空间。集合用途不同，题目索引不作为原文引用。

[检索](../../server/src/main/java/dev/studyforge/retrieval/Retrieval.java)先保留绑定证据，再融合词法与语义候选。各路按片段去重，合并分数为各路 1/(60+名次) 之和。最多取融合前 12 个候选，给前两个锚点各补同文档前后一个片段，按 8,000 字符截取完整片段。最终回查项目、所属用户、软删除和文档状态。向量不可用时仍有绑定证据和 SQL，[索引任务](../../server/src/main/java/dev/studyforge/retrieval/IndexSync.java)独立重试。

## 物理外键与关键约束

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
```

图中只画迁移声明的外键。例如片段另存 project_id 方便检索，但其物理外键指向 document。V1–V5、V7 是 SQL，[V6](../../server/src/main/java/db/migration/) 处理中文全文索引。以下组合均在数据库中有唯一约束。

| 表 | 组合键 | 用途 |
|---|---|---|
| document / document_chunk | project_id + sha256 / document_id + seq | 相同字节去重与文档内顺序 |
| knowledge_concept / knowledge_claim | project_id + normalized_name + scope_key / concept_id + claim_hash | 区分作用域，归并相同陈述 |
| claim_source | claim_id + chunk_id + start_offset + end_offset | 同一陈述可追溯多处原文 |
| sub_task | project_id + plan_version + task_type + target_key | 每个版本内区分文档、章与题批 |
| artifact | project_id + plan_version + kind + item_key + revision | 区分草稿与修订 |
| validation_record | artifact_id + round_no + check_type | 保留各轮审核结果 |
| export_file | project_id + plan_version + format | 每版本每格式只发布一次 |

## 生成与审核

```mermaid
sequenceDiagram
    actor U as 用户
    participant A as API
    participant D as MySQL
    participant W as 工作线程
    participant M as 规则或模型
    participant O as MinIO
    U->>A: 上传资料
    A->>O: UUID 对象键写入
    A->>D: 锁项目，登记摘要与对象键
    U->>A: 解析
    A->>D: 项目状态与各份 PARSE 一起提交
    loop 分发和领取每份资料
        W->>O: 读取并核对大小与 SHA-256
        W->>D: 保存分块与候选
    end
    W->>D: 最后一份完成后创建 MERGE，归并后创建 PLAN
    W->>M: 规划大纲
    W->>D: WAIT_CONFIRM
    U->>A: 编辑并确认 revision
    A->>D: 冻结版本，创建各章与各题批
    loop 每个 GENERATE
        W->>D: 读范围和证据，预留调用预算
        W->>M: 生成结构化内容
        W->>D: 结算并按目标写草稿
    end
    W->>M: VALIDATE 客观题隐藏答案独立作答
    W->>D: 核验证据，有限修复，保存审核记录
    alt 有合格内容
        W->>O: EXPORT 写唯一临时对象
        W->>D: 提交 ZIP 引用与完成或部分成功状态
        U->>A: 下载指定项目的导出
        A->>O: 回读并校验长度和摘要
    else 无可交付内容
        W->>D: NO_DELIVERABLE，不创建空包
    end
```

[PackageWork](../../server/src/main/java/dev/studyforge/project/PackageWork.java) 准备内容，[Tasks](../../server/src/main/java/dev/studyforge/task/Tasks.java) 决定提交权。图省略了每步分发、预算和心跳的重复往返。审核明细见 [QualityReview](../../server/src/main/java/dev/studyforge/generation/QualityReview.java)。局部重生成建立新版本，复用未选范围。

## 重投、失联与迟到提交

```mermaid
sequenceDiagram
    participant D as MySQL
    participant S as 调度器
    participant Q as RocketMQ
    participant A as 工作线程 A
    participant B as 工作线程 B
    S->>D: 预占到期任务，设置投递期限
    S->>Q: 发送 id 与 version
    Q->>A: 消费端提交到有界线程池
    alt 未被领取
        S->>D: 期限到后重新扫描
        S->>Q: 重投，仍使用相同任务 ID
    else 已领取
        A->>D: 锁项目并条件更新，取得 token A
        A->>D: 每 2 秒按 token 续租
        Note over A,D: 模拟失联超过租约
        B->>D: 恢复扫描确认过期，有限退避
        S->>Q: 再次投递
        Q->>B: 领取并取得 token B
        A->>D: 迟到提交，旧 token 更新 0 行
        Note over A: 丢弃未发布的临时对象
        B->>D: 当前版本与有效租约匹配，提交产物和下一步
    end
```

恢复扫描是同一应用内的定时方法，图中 B 表示恢复后的工作端。投递期限默认 15 秒，执行租约默认 30 秒，从实际领取开始。临时异常最多自动重试 3 次，分别等待 1、2、4 秒并加小于 500 毫秒抖动。取消、删除或版本变动同样会拒绝迟到写入。事务边界只涵盖数据库，推理和对象写入可能重复，详见[审查与运行边界](review.md)。
