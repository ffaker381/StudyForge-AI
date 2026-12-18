# 从旧版升级

新安装无需手动建表或建集合。已部署的实例请先备份 MySQL，并确认 Qdrant 地址和 `QDRANT_PREFIX` 对应当前环境。停止旧版 API 和工作进程后再启动新版，避免旧代码继续读写已移除的字段。

## 数据库变更

[Flyway V13](../server/src/main/java/db/migration/V13__Retire_quiz_index.java) 自动执行以下操作。

- 将仍在排队、等待重试或执行中的 `INDEX / QUIZ` 子任务标为取消并撤销租约。历史成功记录保留。生成题目的 `GENERATE` 任务、知识索引任务和清理任务不受影响。
- 删除 `artifact` 的 `ix_artifact_sync` 索引及 `index_status`、`index_version`、`indexed_at` 三个派生字段。保留题目正文、来源、审核记录和导出文件。

部署后，检查 Flyway 日志已到达版本 13，打开一个已完成的项目，核对题目并下载原有学习包。若要回滚到依赖旧字段的版本，请使用升级前的备份恢复匹配的数据库结构。

## 旧 Qdrant 集合

应用只访问 `<前缀>document_chunks` 和 `<前缀>knowledge_claims`。审核时对题目做本地相似度计算，无需持久化题目向量。

旧库的 `<前缀>quiz_questions` 可能仍有历史向量。应用不会自动删除外部集合，删除项目时也不会再访问旧集合。以下是默认本地地址和默认前缀下的只读核查命令。

```sh
curl -fsS http://127.0.0.1:16333/collections
curl -fsS http://127.0.0.1:16333/collections/studyforge_quiz_questions
```

若集合不存在，无需操作。需要释放空间或清除旧向量时，先核实没有其他实例或旧版本依赖该集合，按保留要求完成备份，再通过 Qdrant 管理界面删除该环境下的 **`<前缀>quiz_questions` 单个集合**。请保留片段和陈述集合。清理后重新列出集合，验证原文检索和离线题库仍能使用。
