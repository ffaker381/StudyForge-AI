# 一次生成学习包

[选择资料](images/pack-start.png) · [手册与交付说明](images/pack-result.png) · [运行当前浏览器验收](../../docs/testing.md#浏览器验收)

当前版本自动规划、生成和审核。旧版手工编辑、确认、局部重生成的界面与实验仅供回看。复现这些操作请使用历史版本 f7198ad。

## M8 历史记录

[Java 并发学习包](../sample/StudyForge-M8.zip) · [题库打印稿](../sample/StudyForge-M8-quiz.pdf) · [证据不足时的部分交付](../sample/StudyForge-M8-partial.zip)

## 现场演示

只使用仓库自带的资料，注册演示账号即可。前两条路线使用默认规则模式，最后一条使用[本机千问配置](../local-model/README.md)。

1. **展示可编辑大纲和完整交付**。创建手册和题库项目，选择 10 题，上传 [A 组三份资料](../retrieval/a/)。重复上传第一份，核对去重提示。解析后改一个章节名，刷新恢复尚未保存的修改。尝试删除和添加章节，在未分配列表中将知识点重新分配。保持三个章节和原有知识点分组时，点“按知识点分配题量”，三章分别得到 3、3、4 题。保存大纲，确认生成。
2. **展示证据不足时的行为**。另建项目，目标填“复习 v2 投递规则”，计划 10 题，上传 [B 组三份资料](../fixtures/) 中的 01-manual.md、02-notes.txt、03-versions.md。打开知识归并，查看冲突的两种说法及排除原因。生成后核对 2/10、缺 8 道、1 组冲突和报告。覆盖率 2/2 只统计有资格入选的考点。
3. **展示真实模型**。使用 [Java 三份资料](../local-model/java/)，选择 1200 字、8 题，目标填“面向 Java 后端面试，按线程池与异步协作分成两章，每章四个考点。”。确认大纲后展开生成详情，检查任务状态和用时。关闭窗口后再从卡片进入。切换章节，点引用查看高亮原文。展开局部重生成，选择题批查看复用范围，先下载旧版本再确认，旧链接会失效。
4. **展示离线复习**。解压 ZIP，断网打开 quiz.html。在“按章节练习与跳题”里选择某章，完成一题并收藏。刷新核对当前位置和收藏记录。禁用存储时界面明确提示仅保留当前页面内的进度。打印请在在线预览切换到题库后选择打印，答案从新页开始。

## 界面对照

下图使用同一组 Java 资料、相同目标、1360 × 900 视口和本机模型，分两次独立生成，措辞与调用数可能不同。点击图片可看原尺寸。

| 场景 | 改版前 | M8 |
|---|---|---|
| 登录 | [![登录改版前](images/before-login.png)](images/before-login.png) | [![登录改版后](images/after-login.png)](images/after-login.png) |
| 工作台 | [![工作台改版前](images/before-desk.png)](images/before-desk.png) | [![工作台改版后](images/after-desk.png)](images/after-desk.png) |
| 编辑大纲 | [![编辑大纲改版前](images/before-editor.png)](images/before-editor.png) | [![编辑大纲改版后](images/after-editor.png)](images/after-editor.png) |
| 生成进度 | [![生成进度改版前](images/before-progress.png)](images/before-progress.png) | [![生成进度改版后](images/after-progress.png)](images/after-progress.png) |
| 阅读与审核 | [![阅读与审核改版前](images/before-result.png)](images/before-result.png) | [![阅读与审核改版后](images/after-result.png)](images/after-result.png) |

### 360 × 780 视口

| 上传与恢复 | 成品与练习 |
|---|---|
| [上传错误与重复](images/mobile-uploads.png) · [解析异常](images/mobile-failure.png) · [取消后继续](images/mobile-cancel.png) | [10 题完整交付](images/mobile-result.png) · [冲突与缺口](images/mobile-partial.png) · [Java 结果](images/mobile-java.png) |
| [登录](images/mobile-login.png) · [长标题卡片](images/mobile-board.png) · [恢复编辑](images/mobile-draft.png) | [引用定位](images/mobile-citation.png) · [题库与答案](images/mobile-quiz.png) · [离线选章](images/mobile-offline.png) · [禁用存储](images/mobile-offline-blocked.png) |

## 验收记录

2026-12-17 在 Windows、JDK 21、Chrome、Node 26 和 Playwright Core 1.66 上运行。

| 范围 | 结果 |
|---|---|
| 后端 | Maven clean verify 通过 38 项，失败、错误、跳过均为 0。使用独立 MySQL 测试库及真实 Redis、RocketMQ、Qdrant、MinIO。新增的回归断言验证重生成后只统计当前版本的 9/10 题，其他账号看不到该项目 |
| 前端 | vue-tsc 类型检查和 Vite 生产构建通过 |
| [桌面完整与部分交付](../retrieval/accept.cjs) | A 组人工调为两章，交付 10/10，重生成一个题批后版本变更且离线存储键隔离。B 组交付 2/10。两个项目都检查了 360px 宽度 |
| [移动端完整与部分交付](mobile.cjs) | 真实上传、空白解析失败与移除、取消后继续、中断事件流后恢复、刷新草稿、跨窗口版本冲突、Tab 和 Enter 操作、Esc 返回、10/10 和 2/10、断网练习与禁用存储均通过 |
| [Java 浏览器流程](java.cjs) | 本机 Qwen3-4B，三份资料生成两章、8/8 题，25 次调用、10,810 Token，手册和题库各覆盖 8/8 个考点。人为阻断首次生成进度连接，观察到提示、后续连接和任务完成。核对预览题量、卡片、离线题干及移动端宽度 |
| [打印与导出](artifacts.cjs) | 普通示例与 Java 示例的预览、ZIP 和 PDF 题量相符，答案均从第 2 页开始。手册章节、报告与部分交付数量一致 |
| [单独的模拟场景](states.cjs) | 浏览器拦截接口，模拟预算耗尽、模型超时、自动重试、长段落和围栏代码。确认禁用或重试入口、代码按纯文本展示，以及 PDF 留有最后一行。这些情况不计入模型实测 |

## 复跑

先按[项目说明](../../README.md)准备基础设施和开发展示环境。脚本从项目根目录启动，需要 Chrome、tar、可执行的 pdftotext 和 `npm install --prefix .local playwright-core@1.66.0`。示例采用开发端口 5173，本机预览端口为 15173。使用独立演示环境，浏览器流程会创建新账号与项目。结果写入 .local，截图写入 images 并覆盖同名文件。

```powershell
$env:SF_UI='http://127.0.0.1:5173'
# 规则模式
node evaluation/retrieval/accept.cjs
node evaluation/ui/mobile.cjs
node evaluation/ui/states.cjs
node evaluation/ui/artifacts.cjs --rule-only
# 按 M7 文档启动本机模型并切换后端配置，再运行
node evaluation/ui/java.cjs
node evaluation/ui/artifacts.cjs
```

`java.cjs --before` 用于改版前留档，已保留当时截图。不要在 M8 上用它覆盖旧图。后端联测环境变量及构建命令见[项目说明](../../README.md)。

## 使用边界

- 未主动保存的编辑只暂存在当前标签页，按账号、项目和大纲修订号隔离。点击“保存大纲”才会写入服务器。旧草稿不会自动覆盖其他窗口保存的新版。停用会话存储时需主动保存。
- 剩余预算取自服务端快照，任务数只统计章节与每批至多 5 道题的生成任务。审核、重试、修复及输入长度会影响实际费用。按知识点分配不保证每个知识点都能生成合格题。
- 文件上传显示浏览器传输进度，解析另算。阶段耗时包含排队与重试，并行任务的耗时不可相加。局部重生成的复用项按当前版本的大纲任务与新生成任务之差展示。
- 手机验收使用 Chrome 触摸模拟视口，未在真机或 Safari 上实测。PDF 为浏览器输出，未进行纸质打印。离线导航只包含通过审核的题，手册按证据覆盖，字数是目标值。
