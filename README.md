# StudyForge AI

[![StudyForge CI](https://github.com/ffaker381/StudyForge-AI/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/ffaker381/StudyForge-AI/actions/workflows/ci.yml)

把散落在 PDF、Markdown 和 TXT 里的知识点整理成**带原文出处的复习手册和离线题库**。选择资料和题量后，系统自动合并重复知识、标记争议、分章生成并审核。遇到有争议的答案，可以从题目直接回到原文。

[下载 Java 并发学习包](https://github.com/ffaker381/StudyForge-AI/raw/main/evaluation/sample/StudyForge-M8.zip) · [预览题库 PDF](evaluation/sample/StudyForge-M8-quiz.pdf) · [本地启动](#start) · [系统架构](docs/architecture.md) · [API](docs/api.md)

![Java 并发面试复习示例，展示手册原文引用、题库和质量审核结果](evaluation/ui/images/pack-result.png)

## 先看一份成品

解压示例 ZIP，用浏览器打开 `quiz.html` 就能断网练习。这个示例用[三份 Java 并发资料](evaluation/local-model/java/)整理了线程池和异步协作两个章节，共 8 道题。

| 文件 | 用途 |
| --- | --- |
| `handbook.md` | 按章节复习，核对每个知识点的原文摘录与来源 |
| `quiz.html` | 按章做题、查看解析、收藏题目，练习进度保存在本机浏览器 |
| `report.md` | 核对引用、审核结果、未解决的冲突和缺题原因 |

手册和题库可分别选择。原始文件不随学习包导出。资料不足时，系统会保留通过审核的内容并标明缺口。可以对照这份[未达到目标题量的样例](evaluation/sample/StudyForge-M8-partial.zip)。

## 试试两份资料说法不同的情况

1. 点击“生成学习包”，选择[开发手册](evaluation/fixtures/01-manual.md)和[培训笔记](evaluation/fixtures/02-notes.txt)，可选填“区分星桥队列 v2 的重试次数与总投递次数”。
2. 勾选手册、题库或两者，点击“开始生成”。所有文件上传完并启动任务后，可以关闭窗口，稍后从工作台查看结果。
3. 再用相同资料加上[历史记录](evaluation/fixtures/03-versions.md)生成一份，展开“知识归并”，查看旧规则和冲突来源，核对哪些内容未被用于出题。

更多操作见[使用指南](docs/guide.md)和[桌面与移动端截图](evaluation/ui/README.md)。

<a id="start"></a>

## 本地启动

需要 JDK 21、Maven 3.9、Node.js 22.12+、npm 和 Docker Compose v2。默认使用本地规则与 BGE 中文嵌入模型，无需 API Key。使用大模型规划、生成和审核前，请阅读[模型配置和数据发送范围](docs/setup.md#模型配置与隐私)。

**1. 准备配置**　在仓库根目录执行以下命令，已有 `.env` 时请保留原文件。旧版用户先看[升级说明](docs/upgrade.md)。

```sh
# macOS / Linux
test -f .env || cp .env.example .env
```

```powershell
# Windows PowerShell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
```

在 `.env` 中为 `MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD`、`MINIO_ROOT_PASSWORD` 分别设置不同的随机字母数字串。请勿将该文件提交到 Git。

**2. 启动中间件与后端**　首次构建会从固定版本源码编译 MinIO，可能需要几分钟。等 MySQL 健康检查通过后启动后端。

```sh
docker compose up -d --wait
cd server
mvn spring-boot:run
```

**3. 启动前端**　另开一个终端，从仓库根目录执行以下命令。

```sh
cd client
npm ci
npm run dev
```

打开 [工作台](http://127.0.0.1:5173) 创建账号。后端默认监听 `127.0.0.1:9090`。停止前后端后，可在仓库根目录运行 `docker compose stop` 保留数据卷。

## 后端如何工作

Java 21 与 Spring Boot 3 提供 API 和后台任务执行，Vue 3 与 TypeScript 实现工作台。应用以单体部署，长任务在请求线程之外执行。

| 环节 | 实现 |
| --- | --- |
| [资料与证据](server/src/main/java/dev/studyforge/knowledge/) | MinIO 存原件，MySQL 保存片段、知识陈述和出处。同一知识点允许保留多个来源。 |
| [混合检索](server/src/main/java/dev/studyforge/retrieval/) | MySQL 全文检索与 Qdrant 向量召回通过 RRF 融合。向量服务中断时保留关键词检索，恢复后补齐索引。 |
| [异步任务](server/src/main/java/dev/studyforge/task/) | MySQL 保存任务状态，RocketMQ 分发任务，Redis Lua 控制全局和用户投递速率。通过租约和执行令牌拒绝迟到的提交。 |
| [生成与审核](server/src/main/java/dev/studyforge/generation/) | 按章节和题批并行生成，逐项校验引用和答案。补题时在本章内匹配原文，只改写未通过的题目。审核中断后复用有效检查点。 |

## 文档与验证

- [系统架构、数据关系与任务时序](docs/architecture.md) · [HTTP API 与 SSE](docs/api.md)
- [部署与模型配置](docs/setup.md) · [升级与旧索引清理](docs/upgrade.md) · [监控与排障](docs/operations.md)
- [运行测试](docs/testing.md) · [评测与故障实验](evaluation/README.md) · [持续集成记录](https://github.com/ffaker381/StudyForge-AI/actions)
