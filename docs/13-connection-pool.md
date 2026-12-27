# 专题 13（L2）：连接池迷你版与 HikariCP 原理

> 代码在 `src/main/java/lab/level2/pool/`，测试在 `BeanMyBatisPoolTest`。
> 前置：L1 专题 2（阻塞队列/Condition 思想）、专题 5。
> 本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 为什么池化

建一条 DB 连接要 TCP 握手+认证+会话初始化，毫秒到几十毫秒；
一条 SQL 可能只要 1ms。不池化，建连成本碾压业务。池化=预建、借还复用，
`close()` 不真关而是归还（代理拦截 Connection.close）。

### 1.2 五个必备机制

1. **借还**：空闲队列+活跃登记，归还唤醒等待者；
2. **最大连接数**：保护 DB（每连接占内存/线程）。不是越大越好，
   Hikari 官方公式 connections = 核数×2 + 磁盘数，量级个位数到几十；
   池子过大只会让 DB 上下文切换、锁竞争更糟；
3. **等待超时**（connectionTimeout）：借不到快速失败，
   否则线程全堵在借连接上，故障级联雪崩；
4. **有效性校验**：借出前验活（isValid/testQuery），DB 重启、防火墙
   掐空闲连接后，死连接必须丢弃重建，不能递给业务；
   配套 maxLifetime（连接最长寿命，错开 DB 侧超时）、idleTimeout；
5. **泄漏检测**（leakDetectionThreshold）：借出超时未还告警并打借出堆栈，
   定位忘 close 的代码；只告警不强制回收（可能正在用）。

### 1.3 HikariCP 快在哪

ConcurrentBag 无锁借还（ThreadLocal 缓存最近用过的连接 + CAS 抢占，
避免锁竞争）、字节码级微优化、默认不做多余校验（靠 isValid 驱动支持）。
本迷你版用 Lock+Condition 写清语义，性能不是目标，机制完整是目标。

### 1.4 故障排查口诀

借连接超时先看三件事：活跃连接是否打满（慢 SQL 占着）、
有没有泄漏（leak 告警堆栈）、DB 本身是否慢（连接都在等 DB 回包）。
池子参数调大治标不治本，先定位占连接的人。

## 二、代码导读

- `MiniConnectionPool.borrow`：复用空闲→未达上限新建→等待超时；
  借出前验活、死连接丢弃补建，单测覆盖。
- `PooledConnection.close`：归还且幂等（重复 close 不 double-free）。
- `checkLeaks`：超阈值告警带借出堆栈，每条只报一次（真实 Hikari 是定时任务）。
- 单测：上限超时、归还唤醒等待者、死连接替换、泄漏告警。

## 三、面试问答 5 题

1. **连接池为什么 close 不真关？** 代理拦截，close=归还复用，省建连成本。
2. **池子大小怎么定？** Hikari 公式核数×2+磁盘数起步；过大伤 DB，
   结合慢 SQL 与并发压测调，connectionTimeout 快速失败兜底。
3. **借连接超时怎么排查？** 活跃打满？慢 SQL？泄漏？DB 慢？见 1.4。
4. **maxLifetime 干什么？** 连接到期主动退休，错开 DB/防火墙的空闲掐断，
   避免借到死连接；应小于 DB wait_timeout。
5. **HikariCP 为什么快？** ConcurrentBag 无锁借还+ThreadLocal 缓存、
   少校验、字节码优化。

## 四、练习 4 题

1. 给池子加 minIdle 预热与 idleTimeout 空闲回收，后台线程周期执行。
2. 实现 maxLifetime：连接超龄归还时直接销毁。
3. 把借还改成"等待队列公平"版本，讨论公平与吞吐取舍。
4. 模拟慢 SQL 占满池子，写一段排查脚本输出活跃连接的借出堆栈 TopN。
