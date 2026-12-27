# 专题 15（L3）：GC 调优实战——三份日志案例

> 代码在 `src/main/java/lab/level3/gc/`，测试在 `BytecodeAndGcTest`。
> 前置：L1 专题 7（内存区域、GC 算法、日志阅读入门）。
> 本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 先立规矩

**调优第一步是看日志，不是改参数。** 开日志：
`-Xlog:gc*:file=gc.log:time,uptime:filecount=5,filesize=20M`。
一行日志读四样：触发原因、回收类型、停顿、回收前后堆占用。
健康指标：GC 时间占比 <5%、停顿 P99 不超 SLA、Full GC 接近于零。
收集器选型：G1 是 JDK9+ 默认（停顿可控、Region 化）；ZGC/Shenandoah
追求亚毫秒停顿（大堆、低延迟）；Parallel 追求吞吐（离线批处理）。
面试先讲"按目标选"，再讲参数。

### 1.2 案例一：Full GC 频繁（回收不掉）

```
GC(41) Pause Full (Allocation Failure) 1980M->1650M(2048M) 850ms
GC(42) Pause Full (Allocation Failure) 2010M->1720M(2048M) 920ms
GC(43) Pause Full (Allocation Failure) 2030M->1780M(2048M) 1010ms
```

读法：Full GC 后占用仍 >80% 且逐次抬升 = 对象回收不掉：
内存泄漏（静态集合只进不出、ThreadLocal 未清、监听器未注销）
或缓存无上限。排查：`jmap -histo:live` 看大户 → dump + MAT 支配树
找引用链 → 改代码。改参数（加大堆）只是推迟 OOM。
另一类 Full GC 频繁是元空间阈值/显式 System.gc() 触发，
看日志括号里的原因区分；System.gc 可用 -XX:+DisableExplicitGC 禁掉
（注意 NIO 直接内存回收依赖它时慎用）。

### 1.3 案例二：大对象（Humongous）

G1 中超过 Region 一半的对象叫 Humongous，直接进老年代，
分配时可能触发并发标记甚至 Full GC。典型来源：报表导出一次性拼大字符串、
大数组、批量查询全量载入。排查：日志搜 Humongous →
async-profiler 找大分配点 → 改流式/分片处理；
或调大 Region（-XX:G1HeapRegionSize，1/2/4/8/16/32M）抬高阈值。
治本是改代码：分页查、流式写。

### 1.4 案例三：元空间溢出

```
GC(60) Pause Full (Metadata GC Threshold) 800M->500M(2048M) 300ms
java.lang.OutOfMemoryError: Metaspace
```

Metaspace 是本地内存，不在堆里，-Xmx 管不着。类元数据放这里：
动态生成类（CGLIB 代理、脚本引擎、热部署）不释放、类加载器泄漏
（Web 应用反复部署）会撑爆。排查：-XX:MaxMetaspaceSize 先封顶
（否则吃光机器内存），`jcmd <pid> VM.classloader_stats` 看加载器数量，
找谁在不停生成类。堆占用正常却 OOM，先想 Metaspace/直接内存/线程栈。

### 1.5 排查步骤清单（背下来）

1. 确认现象：GC 日志看类型/频率/停顿/回收后占用；
2. 分型：Young 频繁=分配速率高；Full 频繁=回收不掉或晋升太快；
   停顿长=堆大/引用多；OOM 分清堆/元空间/直接内存；
3. 定位：jmap -histo、dump+MAT、jstack（线程状态）、async-profiler（分配热点）；
4. 先改代码（泄漏、大对象、缓存上限），再动参数；
5. 参数一次改一个：堆大小、-XX:MaxGCPauseMillis、晋升阈值等；
6. 压测对比吞吐与 P99 停顿，上线观察日志一周。

## 二、代码导读

- `GcLab.parseLog/diagnose`：解析模拟日志并按规则定性，规则即清单浓缩；
  三份案例日志 + 健康对照组，单测断言定性结果。
- `youngChurn/humongousAlloc/leak`：三种分配形状演示，默认轻量；
  加 churn 参数配 `-Xmx128m -Xlog:gc` 看真实 Young GC。

## 三、面试问答 5 题

1. **Full GC 频繁怎么排查？** 看回收后占用：降不下去=泄漏/无界缓存，
   jmap/MAT 定位；降得下去但频繁=晋升太快/老年代太小。
2. **大对象有什么危害？** G1 Humongous 直达老年代、触发并发标记/Full GC；
   改流式处理或调大 Region。
3. **Metaspace OOM 原因？** 动态类生成不释放、类加载器泄漏；
   本地内存 -Xmx 管不着，要 MaxMetaspaceSize 封顶。
4. **G1 vs ZGC 怎么选？** G1 停顿可控通用默认；ZGC 亚毫秒停顿适合大堆低延迟，
   吞吐略让；Parallel 吞吐优先离线任务。
5. **GC 调优步骤？** 日志→分型→定位→先代码后参数→一次改一个→压测对比。

## 四、练习 4 题

1. 本机跑 churn 演示配 -Xlog:gc，数 Young GC 次数与平均停顿。
2. 用 leak() 模拟泄漏，jmap -histo 找到 byte[] 大户。
3. 给 diagnose 加"晋升太快"规则（Young 后老年代涨幅大），自备日志验证。
4. 查自己五系统任一服务的 JVM 参数，逐项说明每个参数防什么。
