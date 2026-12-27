# 专题 2：并发——线程池、阻塞队列、AQS 锁与基础工具

> 代码在 `src/main/java/lab/concurrency/`，测试在 `src/test/java/lab/concurrency/`。
> 本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。
> 所有并发测试都带 `@Timeout` 超时保护：并发代码写错最常见的下场是挂死。

## 一、原理

### 1.1 BoundedBlockingQueue：Lock + 双 Condition

有界阻塞队列是生产者-消费者与线程池的共同地基。两个设计要点：

- **双 Condition 精准唤醒**：生产者等"不满"（`notFull`）、消费者等"不空"
  （`notEmpty`）是两个不同条件，分开后 put 只唤醒消费者、take 只唤醒生产者。
  `synchronized` + wait/notify 只有一个等待集，只能 `notifyAll` 惊群式全叫醒。
  这是显式 Lock/Condition 相对 synchronized 的核心优势之一。
- **必须有界**：无界队列在生产快于消费时无限堆积直至 OOM，还掩盖下游
  处理不过来的事实。有界队列把背压（backpressure）传导回生产者，
  逼系统在入口限流/拒绝，而不是在内存里爆炸。

等待必须用 `while` 复检条件而非 `if`：被唤醒不代表条件成立
（虚假唤醒、多生产者抢同一空位）。带超时版本要用 `awaitNanos` 的返回值
扣减剩余预算，否则总等待会超支。底层环形数组 head/tail 取模回绕，
入队出队 O(1) 且无节点分配；出队位置要置 null 让 GC 回收。

### 1.2 MiniAqsLock：state CAS + CLH 队列

AQS（AbstractQueuedSynchronizer）是"造锁的框架"：`ReentrantLock`、
`Semaphore`、`CountDownLatch`、`ReentrantReadWriteLock` 全是它换个
state 语义的产物。本实现是独占锁骨架：

- **state**：volatile int，0 空闲，>0 被持有且值即重入次数。
  抢锁 = CAS 把 0 改 1；重入只有 owner 自己走，计数加一即可。
- **CLH 等待队列**：抢不到的线程把自己挂到队尾节点后 `park` 挂起让出 CPU。
  只有队首等待者（前驱是哨兵 head）有资格再抢，unlock 时定向 `unpark`
  后继，FIFO 公平、没有惊群。`LockSupport` 的许可机制保证
  unpark 先于 park 也不丢唤醒。
- **非公平**：新来线程先直接 CAS 插队抢一次，抢不到才排队。吞吐高
  （刚释放的锁被还在 CPU 上的线程拿到，省上下文切换），代价是等待者
  可能被反复插队。公平版只需 CAS 前检查队列是否有人。
- **顺序细节**：unlock 必须先清 owner 再把 state 放到 0，反之新抢锁者
  设好的 owner 会被旧线程的 null 覆盖——并发代码的正确性常卡在这种顺序上。

### 1.3 MyThreadPool：四步提交 + 状态机

线程池把并发度钉死在可控范围，避免突发流量创建上万线程把 CPU 花在
上下文切换上。`execute` 的四步顺序是面试高频题：

1. 工作线程数 < core：新建核心线程执行；
2. 否则入队等待（队列吸收突发）；
3. 队列满且线程数 < max：新建非核心线程扩容救火；
4. 队列满且已达 max：触发拒绝策略。

反直觉之处：**max 线程要等队列满了才创建**。core=5、max=10、队列=100 时，
并发长时间只是 5，积压 100 个后才扩到 10。参数调优必须理解这一点。
阿里规范禁止 `Executors` 快捷工厂，正因它默认无界队列/无界线程数，
过载问题全被藏起来直到爆炸；显式给出 core/max/队列/拒绝策略，
等于提前想清楚过载怎么办。拒绝策略三选一：Abort 抛异常快速失败、
CallerRuns 调用方亲自执行（对提交方限流）、Discard 静默丢弃（慎用，排查最坑）。

状态机 RUNNING → SHUTDOWN（`shutdown()`：不收新任务，队列已有执行完）
或 → STOP（`shutdownNow()`：丢弃队列任务并返回，执行中线程发中断）。
工作线程用带超时的 `poll` 取任务而非 `take` 死等，是为了周期性醒来
复查状态：否则 shutdown 后空闲线程永远退不掉，非核心线程也无法按
keepAlive 回收。`submit` 用 `FutureTask` 包装，异常封在 Future 里；
`execute` 的任务异常则会被工作线程吞掉——这正是它"无声失败"的来源。

### 1.4 volatile、DCL、ThreadLocal、生产者-消费者

- **volatile** 保证可见性与有序性，不保证原子性。普通变量的写可能停留在
  CPU 缓存里，JIT 还可能把循环读优化成寄存器读，另一线程永远看不见；
  volatile 禁止这种优化并加内存屏障。但 `volatile int count; count++`
  仍是读-改-写三步，多线程照样丢更新，要用 `AtomicInteger` 或加锁。
- **双重检查锁定单例**：锁外判空走无锁快路径，锁内再判空防重复创建。
  `instance` 必须 volatile：`new` 分三步（分配内存、构造初始化、引用赋值），
  重排后可能引用先非空、对象还没初始化完，别的线程拿走半成品。
  volatile 写屏障保证构造完成先于引用发布。
- **ThreadLocal** 数据存在每个 Thread 自己的 ThreadLocalMap 里
  （key 是 ThreadLocal 的弱引用，value 强引用）。泄漏/串话根源：
  线程池线程长期存活复用，value 不清就回收不掉；更危险的是上个请求的
  用户上下文残留，下个请求读到别人的数据。对策：`finally` 里 `remove()`。
- **生产者-消费者**用毒丸（poison pill）结束：生产完后放与消费者数等量的
  特殊值，排在真实数据之后，天然保证先消费完再退出；volatile 标志位
  既保证不了这一点，也叫不醒阻塞在 `take()` 上的消费者。

## 二、代码导读

| 文件 | 看什么 |
|---|---|
| `BoundedBlockingQueue.java` | 双 Condition 分工、`while` 复检、`awaitNanos` 剩余预算、环形数组回绕与置 null。 |
| `MiniAqsLock.java` | `tryAcquire` 的 CAS+重入、`lock()` 入队 park 循环（只队首能抢）、`unlock()` 先清 owner 的顺序与定向 unpark。 |
| `MyThreadPool.java` | `execute` 四步、`addWorker` 先 CAS 占名额、`getTask` 用 poll 超时复查状态与 keepAlive 回收、状态机与三种拒绝策略。任务队列直接复用自写 `BoundedBlockingQueue`。 |
| `ProducerConsumer.java` | 毒丸结束协议；`run()` 返回消费总数与总和供测试断言"没丢没重"。`main` 是 demo。 |
| `VolatileDemo.java` | 带开关：`runDemo(true/false)` 对照 volatile 与普通变量；守护线程 + 2 秒超时，普通版死循环也拖不死测试。 |
| `DclSingleton.java` | 双重判空 + volatile；类注释讲 `new` 三步重排为什么让 volatile 必不可少。 |
| `ThreadLocalDemo.java` | SimpleDateFormat 与请求上下文两个例子；`finally` 里 `remove()`；类注释讲泄漏与串话。 |

测试对照：`MyThreadPoolTest`（执行计数、三种拒绝、shutdown 排空/shutdownNow 返回队列）、
`BoundedBlockingQueueTest`（阻塞唤醒、offer/poll 超时时长）、
`MiniAqsLockTest`（10 线程 × 1 万次自增精确计数、重入、tryLock、非 owner unlock 抛异常）、
`ProducerConsumerTest`（总量/总和精确、单例、volatile 可见性、ThreadLocal 隔离）。

## 三、面试问答（5 题）

**Q1：线程池核心参数怎么定？为什么 max 线程迟迟不创建？**
CPU 密集型约核数+1，IO 密集型可放大（常见公式：核数 × (1 + IO等待/CPU计算)），
但更要紧的是队列容量与拒绝策略要与业务过载预案匹配。max 不创建是因为
execute 顺序是"先入队、队列满才扩容"：core=5、max=10、队列=1000 时
并发长期只有 5，队列却积压上千——想靠 max 救火就别把队列设太大。

**Q2：AQS 的 state 和队列分别解决什么？CLH 队列为什么公平且无惊群？**
state 是同步状态的原子载体，CAS 抢占决定谁进临界区，语义由子类定义
（独占锁是重入计数，Semaphore 是剩余许可，CountDownLatch 是倒计数）。
队列安置抢不到的人：节点只盯前驱，释放时只 unpark 后继一个，
唤醒定向且按 FIFO 顺序，不像 notifyAll 把所有人叫醒再竞争。

**Q3：volatile 能保证 count++ 线程安全吗？它到底保证什么？**
不能。volatile 保证可见性（写对后续读可见）和有序性（禁止相关重排、
内存屏障），不保证复合操作的原子性。count++ 是读-改-写三步，
两线程可读到同一旧值各加一，丢一次更新。计数用 AtomicInteger（CAS），
或 LongAdder（分段计数，高并发更优）。

**Q4：DCL 单例为什么必须加 volatile？不加会怎样？**
`new` 可重排为"分配内存 → 引用赋值 → 构造初始化"。不加 volatile 时
另一线程可能在锁外判空看到非 null 引用，直接使用尚未初始化完成的
半成品对象，字段是默认值。volatile 写屏障禁止该重排，
保证构造完成先于引用发布，读屏障保证看到引用时也看到完整对象。

**Q5：ThreadLocal 为什么会内存泄漏？线程池里还有什么更严重的后果？**
ThreadLocalMap 的 key 是弱引用会被回收，但 value 是强引用，
线程活着 value 就回收不掉；线程池线程长期复用，泄漏持续累积。
更严重的是串话：上个请求 set 的用户/租户上下文没 remove，
下个请求复用同一线程读到别人的数据，是安全事故。
对策是 try-finally 中 remove()；框架层也常用拦截器统一清理。

## 四、练习（4 题）

1. **公平锁**：给 `MiniAqsLock` 加公平模式开关——CAS 前检查队列是否有等待者，
   有则排队。用测试对比公平/非公平下等待者的获取顺序与吞吐。
2. **可中断与超时加锁**：实现 `lockInterruptibly()` 与 `tryLock(timeout)`，
   难点是中断/超时后要把自己的节点从 CLH 队列摘掉并唤醒后继，
   否则队列会留下一个永远不抢锁的"僵尸"节点堵住后面所有人。
3. **线程池预热与动态调参**：实现 `prestartAllCoreThreads()`，
   并支持运行中修改 core/max（注意缩容时如何让多余线程自然退出而非强杀）。
4. **用 AQS 思想写 Semaphore**：state 表示剩余许可，acquire 时 CAS 扣减、
   不够则入队 park，release 时加回并 unpark 队首；
   再想想共享模式下为什么唤醒要"传播"（一个 release 可能放行多个等待者）。
