# Java 后端基础实验室

亲手造轮子学原理。每个专题都是可运行代码 + 单测 + 讲义 + 面试问答 + 练习，
场景尽量贴餐饮集团五系统（订货 / ERP / 财务 / 门户 / MES），面试时能把原理落回自己的项目。

- Java 17，单模块 Maven，**零框架依赖**（只有测试用的 JUnit 5）——轮子全部手写，不许偷用现成实现。
- 中文注释讲「为什么」，不只讲「是什么」。
- 三层递进：L1 入门打地基 → L2 进阶补高频深水区 → L3 深入/实战对标线上问题与分布式。

## 层级地图

### L1 入门（已有七专题）

- **前置**：Java 基础语法、集合/线程基本概念；能独立写 CRUD 后端。
- **预计时长**：约 4 周（每天 1.5 小时，见[学习路线](docs/学习路线.md)）。
- **过关标准**：**能讲清**——每个专题原理口述不卡，面试速查 1–40 题能答出结论+原理+五系统落点。

| # | 包 | 内容 | 讲义 |
|---|---|---|---|
| 1 | `lab.collections` | 手写 HashMap（扩容 rehash）、LRU 两版、跳表、一致性哈希 | [01](docs/01-collections.md) |
| 2 | `lab.concurrency` | 手写线程池、阻塞队列、AQS 简版锁、生产者消费者、volatile/DCL/ThreadLocal | [02](docs/02-concurrency.md) |
| 3 | `lab.springmini` | 迷你 IoC（三级缓存解循环依赖）、迷你 AOP、事务传播模拟 | [03](docs/03-spring-mini.md) |
| 4 | `lab.networkio` | 手写 HTTP 服务器、BIO vs NIO、迷你 RPC | [04](docs/04-network-io.md) |
| 5 | `lab.dbmw` | B+ 树、MVCC、缓存淘汰、限流三算法、雪花 ID、布隆过滤器 | [05](docs/05-db-middleware.md) |
| 6 | `lab.patterns` | 单例/工厂/策略/模板/观察者/责任链/装饰器（五系统场景） | [06](docs/06-design-patterns.md) |
| 7 | `lab.jvm` | 双亲委派、自定义 ClassLoader、反射性能基准、内存泄漏演示、GC 日志阅读 | [07](docs/07-jvm-lab.md) |

### L2 进阶（新增六专题）

- **前置**：L1 过关（能讲清）；尤其专题 1/2/3/5 是 L2 的地基。
- **预计时长**：约 3 周（每天 1.5 小时，每专题 3 天：读讲义→跑 demo→遮住重写）。
- **过关标准**：**能默写**——红黑树插入修复、CompletableFuture 编排、Bean 生命周期八步、
  MyBatis 一级缓存规则、连接池五机制，能不看资料写出核心代码并通过本仓库单测。

| # | 包 | 内容 | 讲义 |
|---|---|---|---|
| 8 | `lab.level2.rbtree` | 红黑树实现（插入修复五情况、删除双黑修复）与 TreeMap 原理，单测验五性质 | [08](docs/08-red-black-tree.md) |
| 9 | `lab.level2.future` | CompletableFuture 串行/并行/任一完成/异常三件套/超时 | [09](docs/09-completable-future.md) |
| 10 | `lab.level2.atomic` | CAS/Atomic 家族、ABA、LongAdder 分段、StampedLock 乐观读 | [10](docs/10-cas-atomic.md) |
| 11 | `lab.level2.bean` | Bean 生命周期全流程（事件流水断言顺序） | [11](docs/11-bean-lifecycle.md) |
| 12 | `lab.level2.mybatis` | MyBatis 迷你版：Mapper 动态代理、注解 SQL、参数绑定、一级缓存 | [12](docs/12-mybatis-mini.md) |
| 13 | `lab.level2.pool` | 连接池迷你版：借还/等待超时/最大连接/泄漏检测/有效性校验 | [13](docs/13-connection-pool.md) |

### L3 深入/实战（新增四专题）

- **前置**：L2 过关（能默写）；有五系统项目经验可对照（Outbox、事件投递）。
- **预计时长**：约 3 周（每天 1.5 小时；分布式两篇各一周，字节码与 GC 各半周）。
- **过关标准**：**能独立做**——拿到一份 GC 日志能分型定位、拿到双写/锁/分片/事务
  场景能独立选型并说清脏窗口与兜底，面试速查 41–70 题口述不卡。

| # | 包 | 内容 | 讲义 |
|---|---|---|---|
| 14 | `lab.level3.bytecode` | javap 导读、class 文件魔数/常量池解析、动态代理字节码 | [14](docs/14-bytecode.md) |
| 15 | `lab.level3.gc` | GC 调优实战：三份模拟日志案例（Full GC 频繁/大对象/元空间）+ 排查清单 | [15](docs/15-gc-tuning.md) |
| 16 | `lab.level3.distributed` | 缓存一致性四方案时序模拟、分布式锁三方案（Redis/DB/ZK） | [16](docs/16-distributed-cache-lock.md) |
| 17 | `lab.level3.distributed` | 分库分表路由、MQ 迷你版、TCC + 本地消息表（呼应五系统 Outbox） | [17](docs/17-distributed-data-mq-tx.md) |

配套：[面试速查 70 题](docs/面试速查.md)（1–40 L1、41–58 L2、59–70 L3）· [学习路线](docs/学习路线.md)

## 运行

```bash
# 全量测试（136 个）
mvn test

# 按层级测试
mvn test -Dtest='lab.level2.**'   # L2
mvn test -Dtest='lab.level3.**'   # L3

# 各 demo main（先 mvn compile）
java -cp target/classes lab.collections.MyHashMap          # L1 扩容演示
java -cp target/classes lab.concurrency.ProducerConsumer   # L1 3000 个一个没丢
java -cp target/classes lab.springmini.demo.SpringMiniDemo # L1 IoC+AOP+事务+循环依赖
java -cp target/classes lab.networkio.NetworkIoDemo        # L1 HTTP+RPC+BIO/NIO
java -cp target/classes lab.dbmw.BPlusTree                 # L1 分裂与范围查询
java -cp target/classes lab.jvm.ReflectionBenchmark        # L1 反射性能对照
java -cp target/classes lab.level2.rbtree.RedBlackTree     # L2 顺序插入不退化
java -cp target/classes lab.level2.future.FutureOrchestration # L2 编排+异常三件套
java -cp target/classes lab.level2.atomic.AtomicLab        # L2 ABA/LongAdder/乐观读
java -cp target/classes lab.level2.bean.BeanLifecycle      # L2 生命周期事件流水
java -cp target/classes lab.level2.mybatis.MiniMyBatis     # L2 一级缓存命中演示
java -cp target/classes lab.level2.pool.MiniConnectionPool # L2 借满超时+泄漏告警
java -cp target/classes lab.level3.bytecode.ClassFileReader # L3 魔数/常量池解析
java -cp target/classes lab.level3.gc.GcLab                # L3 三案例定性
java -cp target/classes lab.level3.distributed.CacheConsistencySim # L3 脏窗口对照
java -cp target/classes lab.level3.distributed.DistributedLockSim  # L3 锁三方案
java -cp target/classes lab.level3.distributed.ShardingRouter      # L3 扩容迁移率
java -cp target/classes lab.level3.distributed.MiniMq              # L3 消费组/offset
java -cp target/classes lab.level3.distributed.DistributedTxSim    # L3 TCC+Outbox 全链
```

离线环境注意：本机 Maven 本地仓库在 `~/.m2/repository`，JDK 的 `user.home`
可能指向别处，离线构建时加 `-Dmaven.repo.local=$HOME/.m2/repository -o`。

## 与五系统的关系

实验室不是第六个业务系统，是五系统的「原理底座」：

- 订货的审批流 → 责任链；支付渠道 → 策略；订单事件 → 观察者；报表导出 → 模板方法。
- ERP 的批次库存与拣货 → HashMap/跳表/B+ 树索引思维；缓存淘汰 → Redis 策略。
- 五系统全是 Spring Boot → 迷你 IoC/AOP/事务传播就是拆开看的 Spring；
  L2 的 Bean 生命周期、MyBatis 一级缓存、连接池是日常排查三件套。
- 系统间事件与 RPC → 网络 IO 专题的 HTTP/RPC 骨架；雪花 ID/布隆/限流是网关层常识。
- JVM 专题对应线上排查：类加载冲突、GC 日志、内存泄漏；L3 字节码与 GC 案例是进阶版。
- L3 分布式专题直接呼应五系统：Outbox 本地消息表就是订货→ERP/财务的事件投递模式，
  缓存一致性/分布式锁/分库分表是五系统扩到多实例时必然要答的题。

## 学法

按[学习路线](docs/学习路线.md)推进：L1 能讲清 → L2 能默写 → L3 能独立做。
每专题：先读讲义，再跑 demo，然后遮住实现自己重写一遍核心类，
用单测验收，最后口述面试题。练习题在每篇讲义末尾，
参考答案就是仓库实现——先做后看。
