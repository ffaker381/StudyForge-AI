# Java 并发面试问答要点

有序关闭是指 ExecutorService 的 shutdown 方法停止接收新任务，继续执行已提交的任务，方法本身不会等待所有任务结束。

立即关闭是指 ExecutorService 的 shutdownNow 方法尝试中断正在执行的任务并返回尚未开始的任务列表，无法保证运行中的任务一定停止。

并发映射的空值约束是指 ConcurrentHashMap 的键和值都不能为 null。
