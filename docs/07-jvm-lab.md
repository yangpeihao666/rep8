# 专题7 JVM 实验室（lab.jvm）

三件可运行的实验：类加载与双亲委派、反射性能基准、内存泄漏演示；
加一节只写讲义的 GC 日志阅读。

## 一、原理

### 1. 类加载与双亲委派（ClassLoaderDemo）
层级：Bootstrap（C++ 实现，加载 java.lang 等核心类，`getClassLoader()` 返回 null）
→ Platform（JDK 平台类）→ App（classpath 应用类）→ 自定义。
双亲委派：先委托父加载器，父加载不了才自己加载。两个目的：
①安全——用户写的 java.lang.String 永远轮不到被加载，核心类不可冒充；
②唯一性——同名类只加载一份（类的身份 = 全限定名 + 加载器，
两个加载器各加载一份同名类，instanceof 互不认，测试里有验证）。
打破委派的场景：SPI/JDBC（Bootstrap 加载的 DriverManager 要找 classpath 上的驱动，
靠线程上下文类加载器反向委托）；Tomcat（每 webapp 独立加载器隔离同名库不同版本，
子优先加载，但 java.* 仍委派 Bootstrap——安全底线不能碰）。
本演示：`ByteArrayClassLoader` 从内存字节码加载（源码运行时用 JDK 编译器编译，
不往仓库塞 .class）；`loadGreeterFromFile` 从文件加载；`ChildFirstClassLoader` 是子优先版。

### 2. 反射 vs 直接调用 vs 动态代理（ReflectionBenchmark）
反射慢在：参数装箱、权限检查、调用目标运行时才定导致 JIT 无法内联。
JDK 有反射膨胀：同一 Method 调用超 15 次后生成字节码存取器，之后快很多——
所以基准必须预热，否则测的是冷启动。MethodHandle 是现代替代，
invokeExact 可被内联，接近直接调用。动态代理 = 接口方法分发到 InvocationHandler，
通常内部再反射调用实现类，成本介于两者之间。
基准方法论：预热到 JIT 稳态、校验和防死代码消除、nanoTime 计时；
严谨测量用 JMH，本基准只看数量级。框架（Spring/MyBatis）反射多在启动期，
运行期热点会缓存 Method 或改句柄——不必对反射一味恐惧，但热点路径别裸用。

### 3. 内存泄漏 / OOM（MemoryLeakDemo）
有 GC 还会泄漏，因为 GC 只回收不可达对象：静态集合是 GC Root，
只进不出时对象永远可达（逻辑泄漏）。常见形态：静态 Map 当无界缓存、
监听器不注销、ThreadLocal 在线程池中不 remove、连接/流不关闭。
演示默认不跑，`java -Xmx64m -cp target/classes lab.jvm.MemoryLeakDemo --leak` 才真泄漏。
排查：`jmap -histo` 看哪类对象最多 → 堆 dump + MAT 看 GC Root 引用链 →
找"谁抓着不放"。生产开 `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=...` 留现场。
OOM 种类要分清：Java heap space（堆满）、Metaspace（类太多/类加载器泄漏）、
GC overhead limit exceeded、unable to create native thread（线程数爆）、
Direct buffer memory（堆外）。每种的排查方向完全不同。

### 4. GC 日志阅读（只讲义）
开启（JDK 9+ 统一日志）：
```bash
java -Xms512m -Xmx512m \
  -Xlog:gc*:file=gc.log:time,uptime,level,tags \
  -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp/dump.hprof \
  -jar app.jar
```
只看暂停可 `-Xlog:gc`；排查 Full GC 原因加 `gc+cause`；看晋升/年龄分布加 `gc+age=trace`。
G1 一次 Young GC 日志示例（节选改写）：
```
[0.523s][info][gc] GC(4) Pause Young (Normal) (G1 Evacuation Pause) 180M->42M(512M) 12.345ms
[1.210s][info][gc] GC(5) Pause Young (Normal) (G1 Evacuation Pause) 210M->55M(512M) 15.678ms
[8.900s][info][gc] GC(9) Pause Full (System.gc()) 480M->300M(512M) 210.123ms
```
解读要点：
- `GC(n)` 是 GC 序号；`Pause Young/Full` 是类型；括号里是触发原因
  （Normal、System.gc()、Allocation Failure、Metadata GC Threshold 等）——
  先看原因再看时长，很多 Full GC 是代码显式 System.gc() 或元空间触发的。
- `180M->42M(512M)`：GC 前堆占用 -> GC 后 -> 堆总容量。看 GC 后占用（存活集大小）
  是否随时间爬升：爬升不回落 = 泄漏或缓存无界；看晋升量是否异常。
- 末尾时长是 STW 暂停。关注：单次暂停是否超业务容忍、频率是否过高
  （两次 GC 间隔太短说明新生代太小或分配速率太高）、Full GC 次数（正常应极少）。
- G1 还要看 `Pause Mixed`、`Concurrent Mark` 周期与 `to-space exhausted`
  （疏散失败会退化为 Full GC，通常是堆太小或大对象太多）。
- 工具：GCViewer、GCEasy、JDK 自带 `jstat -gcutil <pid> 1000` 实时看各区占用与 GC 次数/耗时。
- 调优顺序：先定堆大小与 GC 类型（G1 通用、ZGC 低延迟），再看日志证据调，
  不要凭感觉加参数；Full GC 频繁先查泄漏/大对象/显式 gc，再谈参数。

## 二、代码导读

| 文件 | 看点 |
|---|---|
| `ClassLoaderDemo.java` | `hierarchyLines` 打印层级；`findClass` 是标准扩展点；子优先加载器对 java.* 的强制委派；运行时编译源码取字节码 |
| `ReflectionBenchmark.java` | 四条路径同校验和；预热含反射膨胀；`invokeExact` 的签名精确匹配 |
| `MemoryLeakDemo.java` | 静态集合泄漏源；`--leak` 开关默认关；测试只塞小块并清理 |

测试 `JvmLabTest` 7 个：层级断言、内存/文件加载、同名类不同加载器不等、
子优先不碰核心类、基准校验和一致、泄漏演示默认关。测试不真 OOM、不挂死。

## 三、面试问答

**Q1：双亲委派是什么？为什么？怎么打破？**
加载请求先委托父加载器。防核心类冒充、保证类唯一。打破：重写 loadClass 做子优先
（Tomcat），或用线程上下文类加载器反向委托（SPI/JDBC）。
自定义加载器通常只重写 findClass，保留委派骨架。

**Q2：一个类被两个加载器加载，instanceof 会怎样？热部署原理？**
视为两个不同的类，强转抛 ClassCastException。热部署/插件隔离正是靠
每模块独立加载器：新版本用新加载器加载，旧加载器连同其类一起被 GC
（前提是无引用残留，否则 Metaspace 泄漏）。

**Q3：反射为什么慢？怎么优化？**
装箱、权限检查、无法内联。优化：缓存 Method 并 setAccessible(true) 跳过检查、
用 MethodHandle、或生成字节码（框架的 CGLIB/ASM 代理）。启动期反射无所谓，
热点路径才需要优化。

**Q4：Java 内存泄漏常见场景与排查？**
静态集合无界增长、ThreadLocal 不 remove、监听器/回调不注销、连接不关闭、
类加载器泄漏（热部署残留）。排查：jmap -histo、堆 dump + MAT 引用链、
看 GC 后存活集是否单调爬升。

**Q5：线上 Full GC 频繁怎么排查？**
先看 GC 日志原因（System.gc/元空间/分配失败）、GC 后占用趋势（泄漏？）、
大对象与晋升情况；jstat 实时观察；堆 dump 分析大对象。
先排除泄漏与代码问题，再考虑堆大小/GC 参数，不要一上来调参。

## 四、练习

1. 写一个从 jar 文件加载类的加载器（读 jar 内 .class 字节），加载后反射调用其方法。
2. 用 JMH 重写反射基准，对比本基准数字，理解预热/死代码消除对结果的影响。
3. 给 MemoryLeakDemo 加 ThreadLocal 泄漏版：线程池提交任务 set 不 remove，
   观察值残留；再补 remove 修复。
4. 本机跑一个小程序加 `-Xlog:gc*`，人为触发几次 Young GC 和一次 System.gc()，
   对照讲义逐字段解读日志。
