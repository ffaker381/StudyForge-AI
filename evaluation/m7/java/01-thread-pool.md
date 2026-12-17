# Java 线程池面试手册

线程池扩容顺序是指 ThreadPoolExecutor 在运行线程数低于核心数时优先创建线程，达到核心数后优先排队，无法入队时才尝试增至最大线程数。

默认拒绝策略是指 ThreadPoolExecutor 默认使用 AbortPolicy 拒绝任务并抛出 RejectedExecutionException 异常。

调用者执行策略是指线程池尚未关闭时，CallerRunsPolicy 让提交任务的线程直接执行被拒绝的任务。
