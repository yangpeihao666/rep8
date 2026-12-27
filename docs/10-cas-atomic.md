# 专题 10（L2）：CAS、Atomic 家族、LongAdder、StampedLock

> 代码在 `src/main/java/lab/level2/atomic/`，测试在 `FutureAndAtomicTest`。
> 前置：L1 专题 2（volatile、AQS）。本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 CAS 与自旋

CAS（Compare And Swap）是硬件原子指令：比较内存值与预期，相等才写入新值，
全程不可分割。Java 经 Unsafe/VarHandle 暴露。`AtomicInteger.incrementAndGet`
就是自旋循环：读旧值 → CAS(旧, 旧+1) → 失败说明被抢先，重读再试。
无锁的好处：不阻塞、不死锁、上下文切换少；代价：高竞争下大量自旋烧 CPU。

Atomic 家族：AtomicInteger/Long/Boolean、AtomicReference（对象引用）、
AtomicStampedReference（带版本号）、AtomicIntegerFieldUpdater（不改类结构
把普通 volatile 字段变原子，省内存，框架常用）。

### 1.2 ABA 问题

值 A→B→A，CAS 以为没人动过。计数器不在乎；无锁链表/栈在乎
（节点被摘下又放回，结构已变）。解法 AtomicStampedReference 配版本号，
每次修改戳+1，CAS 同时比对值和戳。

### 1.3 LongAdder 为什么快

AtomicLong 高竞争时所有线程 CAS 同一个变量，失败重试+缓存行乒乓。
LongAdder 分段：内部 Cell 数组（思想同 ConcurrentHashMap 分桶），
线程按哈希 CAS 不同 Cell，`sum()` 时累加。写多读少（QPS 计数、指标）
快一个数量级。代价：sum() 不是强一致快照（累加期间还在变），
不能用于余额这类要精确读的场景；内存也更大。LongAccumulator 是其函数式版。

### 1.4 StampedLock 乐观读

ReentrantReadWriteLock 的读锁也要 CAS 改共享状态，高并发读时状态字本身
就是热点。StampedLock 加**乐观读**：先不加锁读数据，读完 `validate(stamp)`
检查期间有没有写；没有就直接用（零锁开销），有就退化悲观读锁重读。
适合读多写极少（坐标、配置快照）。坑：不可重入；乐观读期间数据可能
不一致，校验前绝不能用读到的值做副作用；不能配 Condition。

## 二、代码导读

- `CasCounter`：手写自旋 + 失败重试计数，并发单测断言不丢数。
- `abaDemo`：普通引用被 A→B→A 骗过、带戳识破，单测断言。
- `adderVsAtomic`：8 线程对照（只断言结果，不断言谁快，原理见讲义）。
- `StampedPoint`：乐观读坐标，单测并发读写断言读到的一对坐标恒一致。

## 三、面试问答 5 题

1. **CAS 原理与缺点？** 硬件原子比较交换+自旋；缺点 ABA、自旋开销、只保证单变量。
2. **ABA 怎么解决？** AtomicStampedReference 加版本号；或用不可变对象整体替换。
3. **LongAdder 为什么比 AtomicLong 快？什么时候不能用？** 分段 Cell 分散竞争；
   sum 非强一致，余额/库存扣减不能用，只适合统计计数。
4. **StampedLock 乐观读流程？** tryOptimisticRead 拿戳→读→validate→失败退化读锁；
   不可重入、校验前不能用数据。
5. **两个 Atomic 各自原子，合起来原子吗？** 不。 多变量一致性要锁，或打包成
   不可变对象用 AtomicReference 整体 CAS。

## 四、练习 4 题

1. 用 AtomicReference<不可变对象> 实现"账户余额+版本号"整体 CAS 更新。
2. 跑 adderVsAtomic 改线程数 1/4/16/64，记录耗时曲线并解释拐点。
3. 给 StampedPoint 加写少读多压测，统计乐观命中率与 fallback 次数。
4. 用 AtomicIntegerFieldUpdater 把一个普通类的 volatile int 字段原子化。
