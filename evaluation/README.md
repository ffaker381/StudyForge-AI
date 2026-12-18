# 示例与评测

[项目首页](../README.md) · [运行当前版本的测试](../docs/testing.md) · [系统架构](../docs/architecture.md)

## 从输入到输出

- [Java 并发资料](local-model/java/) → [工作台截图](ui/README.md) → [离线学习包](sample/StudyForge-M8.zip) · [题库打印稿](sample/StudyForge-M8-quiz.pdf)
- [星桥队列资料](fixtures/)刻意包含重复陈述、互补信息和版本冲突，可按[手工核对基准](baseline.md)检查来源和排除项。
- [多章资料](outline/)适合检查章节划分与题量分配。[其他导出样例](sample/)包含无法凑齐题量时的部分结果。

## 按问题查找实验

| 想验证的问题 | 输入与记录 |
| --- | --- |
| 相似的说法是否应该合并？ | [归并标注对](merge/pairs.tsv) · [混合检索和引用](retrieval/README.md) |
| 真实模型的表现和规则模式有何差异？ | [本机模型对照](local-model/README.md) · [生成与审核流程](agent/README.md) · [质量评测](quality/README.md) |
| 审核中途返回 503，已经通过的题目会重做吗？ | [检查点与模型重试](checkpoints/README.md) |
| 服务中断后，任务和文件能恢复到什么状态？ | [超时和对象清理](recovery/README.md) · [故障注入](faults/README.md) |
| 如何定位慢任务和失败请求？ | [单机压测](performance/README.md) · [追踪与监控](observability/README.md) · [告警演练](hardening/README.md) |

## 离线核对历史结果

在仓库根目录运行以下脚本。它们读取仓库中的实验记录，无需启动中间件，也不会重新压测或调用模型。

```sh
node evaluation/checkpoints/report.cjs
node evaluation/faults/report.cjs
node evaluation/performance/report.cjs
```

例如，检查点实验在第 7 题审核时模拟服务不可用，比较重试前后对已完成题目的重复调用。故障实验包含 10 个异常场景和 1 个对照，其中一个场景需要手动重试。

各目录保留当时的版本编号、输入和统计口径。当前一次生成流程的浏览器验收使用 [java.cjs](ui/java.cjs)，历史手工编辑和确认场景的 mobile.cjs、states.cjs 仅适用于旧版。旧报告中的三个向量集合对应当时的实现。自 [V13](../docs/upgrade.md) 起，只保留原文片段和知识陈述两个集合。当前版本的通过情况见 [GitHub Actions](https://github.com/ffaker381/StudyForge-AI/actions/workflows/ci.yml)。
