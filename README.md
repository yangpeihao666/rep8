# Java 后端基础实验室

亲手造轮子学原理。每个专题都是可运行代码 + 单测 + 讲义 + 面试问答 + 练习，
场景尽量贴餐饮集团五系统（订货 / ERP / 财务 / 门户 / MES），面试时能把原理落回自己的项目。

- Java 17，单模块 Maven，**零框架依赖**（只有测试用的 JUnit 5）——轮子全部手写，不许偷用现成实现。
- 中文注释讲「为什么」，不只讲「是什么」。

## 专题地图

| # | 包 | 内容 | 讲义 |
|---|---|---|---|
| 1 | `lab.collections` | 手写 HashMap（扩容 rehash）、LRU 两版、跳表、一致性哈希 | [01](docs/01-collections.md) |
| 2 | `lab.concurrency` | 手写线程池、阻塞队列、AQS 简版锁、生产者消费者、volatile/DCL/ThreadLocal | [02](docs/02-concurrency.md) |
| 3 | `lab.springmini` | 迷你 IoC（三级缓存解循环依赖）、迷你 AOP、事务传播模拟 | [03](docs/03-spring-mini.md) |
| 4 | `lab.networkio` | 手写 HTTP 服务器、BIO vs NIO、迷你 RPC | [04](docs/04-network-io.md) |
| 5 | `lab.dbmw` | B+ 树、MVCC、缓存淘汰、限流三算法、雪花 ID、布隆过滤器 | [05](docs/05-db-middleware.md) |
| 6 | `lab.patterns` | 单例/工厂/策略/模板/观察者/责任链/装饰器（五系统场景） | [06](docs/06-design-patterns.md) |
| 7 | `lab.jvm` | 双亲委派、自定义 ClassLoader、反射性能基准、内存泄漏演示、GC 日志阅读 | [07](docs/07-jvm-lab.md) |

配套：[面试速查 40 题](docs/面试速查.md) · [4 周学习路线](docs/学习路线.md)

## 运行

```bash
# 全量测试（103 个）
mvn test

# 单专题测试
mvn test -Dtest='lab.collections.**,lab.concurrency.**'

# 各 demo main（先 mvn compile）
java -cp target/classes lab.collections.MyHashMap          # 扩容演示
java -cp target/classes lab.collections.ConsistentHash     # 节点增减迁移比例
java -cp target/classes lab.concurrency.ProducerConsumer   # 3000 个一个没丢
java -cp target/classes lab.springmini.demo.SpringMiniDemo # IoC+AOP+事务+循环依赖
java -cp target/classes lab.networkio.NetworkIoDemo        # HTTP+RPC+BIO/NIO
java -cp target/classes lab.dbmw.BPlusTree                 # 分裂与范围查询
java -cp target/classes lab.jvm.ReflectionBenchmark        # 反射性能对照
```

离线环境注意：本机 Maven 本地仓库在 `~/.m2/repository`，JDK 的 `user.home`
可能指向别处，离线构建时加 `-Dmaven.repo.local=$HOME/.m2/repository -o`。

## 与五系统的关系

实验室不是第六个业务系统，是五系统的「原理底座」：

- 订货的审批流 → 责任链；支付渠道 → 策略；订单事件 → 观察者；报表导出 → 模板方法。
- ERP 的批次库存与拣货 → HashMap/跳表/B+ 树索引思维；缓存淘汰 → Redis 策略。
- 五系统全是 Spring Boot → 迷你 IoC/AOP/事务传播就是拆开看的 Spring。
- 系统间事件与 RPC → 网络 IO 专题的 HTTP/RPC 骨架；雪花 ID/布隆/限流是网关层常识。
- JVM 专题对应线上排查：类加载冲突、GC 日志、内存泄漏。

## 学法

按 [学习路线](docs/学习路线.md) 每周两个专题：先读讲义，再跑 demo，
然后遮住实现自己重写一遍核心类，用单测验收，最后口述面试题。
练习题在每篇讲义末尾，参考答案就是仓库实现——先做后看。
