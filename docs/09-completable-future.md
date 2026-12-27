# 专题 9（L2）：CompletableFuture 编排

> 代码在 `src/main/java/lab/level2/future/`，测试在 `FutureAndAtomicTest`。
> 前置：L1 专题 2（线程池）。本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 它解决什么

Future 只能阻塞 get()，没法表达" A 完了做 B""三路并发汇合""谁先回用谁"。
CompletableFuture 是可组合的异步流水线：每个阶段是一个节点，
完成时自动触发下游，回调跑在完成它的线程或指定线程池里。

### 1.2 四种编排

- **串行**：`thenApply` 同步变换；下一步也是异步用 `thenCompose`（相当于 flatMap），
  否则得到 `CompletableFuture<CompletableFuture<T>>` 嵌套娃。
- **并行汇合**：`allOf` 等全部完成，但它不聚合结果、也不短路——一个失败也要等
  其余结束才异常完成；结果自己从各 future 里取。两个汇合用 `thenCombine`。
- **任一完成**：`anyOf` 竞速，多渠道查价、主备双读。
- **超时**：`orTimeout` 到时异常完成（TimeoutException）；
  `completeOnTimeout` 到时给默认值。注意：只让 Future 结束，
  **不中断底层任务**，任务还在池里跑，治理靠任务自己设超时（如 HTTP 客户端超时）。

### 1.3 异常三件套（最高频坑）

| 方法 | 何时触发 | 能否改结果 |
|---|---|---|
| exceptionally | 仅异常 | 能，给兜底值（≈catch） |
| handle | 成功失败都 | 能，改值也能改异常 |
| whenComplete | 成功失败都 | **不能**，只观察（日志/埋点），自身异常被原异常盖住 |

异常在链中被包装成 CompletionException，取根因要解包 cause。
没挂任何异常处理的链，异常会被吞——至少在链尾加 whenComplete 打日志。

### 1.4 线程池坑

`supplyAsync` 不传池就用 ForkJoinPool.commonPool：全 JVM 共享，
阻塞 IO 塞进去会饿死并行流和其他异步任务，且 commonPool 线程数=核数-1，
IO 密集根本不够。业务代码必须传自己的池，并按 IO/CPU 分开。

## 二、代码导读

- `serialPrice`：查会员等级→算价，thenCompose 摊平。
- `parallelCheck`：allOf + 逐个 join 取结果组装。
- `exceptionTrio`：同一失败源挂三种处理，返回值语义对照（单测断言）。
- `withTimeout/withTimeoutDefault`：两种超时结局。
- 全部显式传业务线程池，demo 里 orTimeout 后底层任务仍在跑。

## 三、面试问答 5 题

1. **thenApply vs thenCompose？** 前者同步变换，后者下一步异步时摊平嵌套（flatMap）。
2. **exceptionally/handle/whenComplete 区别？** 见 1.3 表格，重点 whenComplete 改不了结果。
3. **allOf 一个失败会怎样？** 不短路，等全部结束才以该异常完成；要快速失败自己实现或用 anyOf 技巧。
4. **orTimeout 能停掉任务吗？** 不能，只让 Future 异常完成；任务治理靠下游超时/中断检查。
5. **为什么不能用默认 commonPool？** 全 JVM 共享、线程数按核数定，阻塞 IO 会饿死其他任务；必须传业务池。

## 四、练习 4 题

1. 实现"三路并行，任一失败立即整体失败"（快速失败版 allOf）。
2. 给 serialPrice 加整体超时 + exceptionally 兜底价，写单测。
3. 用 thenCombine 改写 parallelCheck 的两路版本。
4. 实验：whenComplete 里抛异常，最终 join 抛的是哪个？写单测验证你的结论。
