# Java 并发复习资料的出处

按 Java SE 21 官方 API 文档整理的中文面试复习要点，供功能和质量检查。题干和参考要点由项目自行组织，没有采集个人面试记录。

| 位置 | 独立核对点 | 依据 |
|---|---|---|
| 手册 1～3 | 先核心线程、再队列、再扩容。区分 AbortPolicy 和仍在运行时的 CallerRunsPolicy | [ThreadPoolExecutor 的队列和拒绝策略](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html) |
| 面经 1～2 | shutdown 不等待，shutdownNow 尽力中断并返回未开始任务，不能承诺全部终止 | [ExecutorService 的关闭语义](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html) |
| 面经 3、笔记第一个定义 | 键和值均不可为 null，重复表述应合并并保留两个出处 | [ConcurrentHashMap 的空值约束](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html) |
| 笔记最后两个定义 | 区分 join 和 get 的异常类型。allOf 汇合结束状态，结果需另取 | [CompletableFuture 的异常传播与 allOf](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html) |

[三份输入](java/) 按文件名顺序上传。9 条陈述中有一组重复，预期 8 个考点、0 组冲突。冲突及缺口另用 M6 的 B 组测。M6 小样用于连通试验，三份 Java 资料用于调试及回归。以下[单独样本](holdout/)只做受控对照。

| 考点 | 参考判定 | 依据 |
|---|---|---|
| CountDownLatch | 计数归零后不能重置同一实例 | [Java 21 CountDownLatch](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CountDownLatch.html) |
| Semaphore | 许可没有线程所有权 | [Java 21 Semaphore](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Semaphore.html) |
| CyclicBarrier | 各方正常会合后可以复用 | [Java 21 CyclicBarrier](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CyclicBarrier.html) |
| Future | 允许尝试中断不保证立即停止 | [Java 21 Future](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html) |
