# 专题4：网络 IO（HTTP 服务器 / BIO vs NIO / 迷你 RPC）

手写三件套：一个能解析请求行/头/查询参数并路由的 HTTP 服务器、
BIO 与 NIO 两种 Echo 服务器对照、一个带长度前缀协议的迷你 RPC。
代码在 `src/main/java/lab/networkio/`（RPC 在 `rpc/` 子包）。

## 一、原理

### 1. HTTP 是跑在 TCP 上的文本协议

一次 HTTP 交换就是一段有格式的文本：

```
GET /hello?name=Tom HTTP/1.1     <- 请求行：方法 路径 协议版本
Host: 127.0.0.1                  <- 请求头：键: 值
                                 <- 空行：头结束
（正文，长度由 Content-Length 决定）
```

响应同理：状态行 + 头 + 空行 + 正文。Tomcat、Spring MVC 做的核心事
就是把这套解析做健壮，再加连接复用、线程池、超时等工程细节。

两个关键点：

- **TCP 是字节流，没有消息边界**。一次 `read` 可能读到半个请求，
  也可能读到一个半请求（粘包/拆包）。所以正文必须靠 `Content-Length`
  （或 chunked 编码）才知道读到哪算完——这是所有应用层协议都要解决的问题，
  RPC 的长度前缀也是同一个套路。
- **Content-Length 是字节数不是字符数**。中文 UTF-8 一个字 3 字节，
  写错长度客户端就会等不到数据或读到下一响应的头。

本实验室的服务器每连接一线程、处理完关连接（`Connection: close`），
不做 keep-alive。真实服务器用连接复用省掉反复建连的三次握手开销。

### 2. BIO vs NIO：线程在等什么

| | BIO（阻塞 IO） | NIO（非阻塞 IO） |
|---|---|---|
| 模型 | 每连接一线程 | 单线程 Selector 管所有连接 |
| 线程阻塞点 | 某个连接的 `accept`/`read` | `selector.select()` 等任意连接事件 |
| 空闲连接代价 | 占一个线程干等 | 几乎为零 |
| 连接上限 | 线程数（几千就吃力） | 文件描述符数（数万） |
| 代码形态 | 顺序读写，直观 | 事件驱动，要自己处理半包/半写 |
| 适用 | 连接少、业务处理重 | 连接多、单连接流量小（IM、网关） |

这就是 **C10K 问题**：1 万个并发连接时，每连接一线程的栈内存
（默认每线程约 1MB 栈）和上下文切换先把机器拖垮。
NIO 的解法是**多路复用**：一个线程盯着所有连接，哪个就绪处理哪个。

NIO 编程的几个要点（代码里都有对应处理）：

- 通道必须 `configureBlocking(false)` 才能注册到 Selector。
- `selectedKeys` 处理完要手动 `remove`，否则下轮重复处理。
- 非阻塞 `write` 可能只写出一部分甚至 0 字节，剩余数据要留着
  等 `OP_WRITE` 事件续写；写完后要取消 OP_WRITE 关心，
  否则 select 会因为「一直可写」而空转烧 CPU。
- `ByteBuffer` 的 flip/clear：写模式与读模式靠 position/limit 切换，
  flip 是最容易忘的一步。

Netty 就是 NIO 模型的工程化版本：EventLoop ≈ 本专题的事件循环线程，
但它把粘包拆包、线程模型（主从 Reactor）、内存池都做成了成熟组件。

### 3. RPC：像调本地方法一样调远程服务

RPC 的全部秘密是**动态代理**（和专题3 的 AOP 同一种技术）：

1. 客户端拿到接口的代理对象，方法一调，`InvocationHandler` 把
   接口名、方法名、参数类型、参数值打包成请求帧发出去；
2. 服务端查本地注册表（接口名 → 实现对象），反射调用真实方法；
3. 结果（或异常的类型名+消息）打包成响应帧写回，客户端拆包当返回值。

帧格式用**长度前缀**：先写 4 字节长度，再写序列化字节。
读的时候先读长度、再精确读满那么多字节，粘包拆包问题就解决了。

本实验室用 Java 原生序列化，简单但只能 Java 对 Java、且反序列化有安全风险，
仅供学习。真实框架的差异主要在：序列化换 JSON/Protobuf（跨语言、更小更快）、
注册中心做服务发现（Nacos/ZooKeeper，而不是写死 IP:端口）、
连接复用/连接池、负载均衡、超时重试、熔断限流。

异常处理细节：服务端只回传异常的**类名和消息**，不传异常对象本身——
客户端未必有那个异常类，异常对象也常带不可序列化的字段。
Dubbo 等框架同样这样处理（或做异常类映射）。

## 二、代码导读

```
lab/networkio/
├── MiniHttpServer.java   ServerSocket + 协议解析 + 路由表（随机端口可启停）
├── HttpRequest/HttpResponse/MiniJson.java   请求/响应模型与手写 JSON
├── BioEchoServer.java    每连接一线程
├── NioEchoServer.java    Selector 单线程事件循环
├── rpc/
│   ├── RpcServer.java    注册表 + 线程池 + 反射分发
│   ├── RpcClient.java    接口动态代理
│   ├── RpcCodec.java     长度前缀帧编解码
│   └── CalculatorService(+Impl)   Demo 服务
└── NetworkIoDemo.java    三合一演示 main
```

阅读顺序建议：

1. `MiniHttpServer.parseRequest()`——请求行、头、空行、正文的解析顺序，
   以及为什么正文要按 Content-Length 读。
2. `MiniJson`——JSON 序列化就是带转义的文本拼接，
   看完就明白手拼 JSON 为什么容易出错。
3. `BioEchoServer` 与 `NioEchoServer` 对照读：
   同样是 Echo，一个是「线程等连接」，一个是「线程等事件」。
   重点看 NIO 的 `read`/`write` 如何处理半写和 OP_WRITE 的开关。
4. `rpc/RpcCodec`——4 字节长度前缀解决粘包拆包；
   再看 `RpcClient.create()` 的代理如何把方法调用变成网络请求，
   和专题3 的 AOP 代理对照：同一种技术，一个织切面，一个发网络。

所有服务器都支持传端口 0（随机空闲端口）+ `start()/stop()`，
这是写网络代码测试的标准姿势：不抢固定端口、测完关停不挂死。

运行：

```bash
mvn -o test -Dtest='lab.networkio.**'
java -cp target/classes lab.networkio.NetworkIoDemo
```

## 三、面试问答

**Q1：BIO、NIO、AIO 有什么区别？**

BIO：阻塞 IO，每连接一线程，线程阻塞在 read 上。
NIO：非阻塞 IO + 多路复用（Selector），单线程管多连接，
就绪了才处理；本质仍是同步——数据拷贝到用户缓冲区这一步要自己做。
AIO（NIO.2）：异步 IO，操作系统完成读写后回调通知，应用只管发请求；
Linux 上实现不成熟，Netty 等主流框架仍用 NIO。面试答清 BIO/NIO 的线程模型差异是重点。

**Q2：什么是粘包/拆包？怎么解决？**

TCP 是字节流没有消息边界，发送方的多次写可能被合并成一次读（粘包），
一次写也可能被拆成多次读（拆包）。应用层协议必须自己定义边界，常见三种：
固定长度、分隔符（如换行）、长度前缀（先发长度再发内容）。
HTTP 用 Content-Length/chunked，RPC 普遍用长度前缀，本专题两者都用了。

**Q3：Selector 的原理是什么？为什么单线程能管上万连接？**

Selector 底层是操作系统的多路复用机制（Linux epoll）。
线程调用 `select()` 阻塞等待，内核在任意连接就绪时唤醒它并告知是哪些。
空闲连接不占线程，所以连接数上限由文件描述符决定而非线程数。
epoll 相比早期 select/poll 的优势：就绪列表由内核维护，
不用每次遍历全部连接，连接越多优势越明显。

**Q4：一次 RPC 调用经历了什么？**

客户端代理拦截方法调用 → 序列化请求（接口/方法/参数）→ 经连接池发给
负载均衡选中的服务实例 → 服务端反序列化、查注册表、反射调用实现 →
结果序列化回传 → 客户端拆包返回。沿途还要处理超时、重试（注意幂等）、
熔断、链路追踪。服务地址不是写死的，而是从注册中心订阅并动态更新。

**Q5：为什么 HTTP 需要 Content-Length 或 chunked？Keep-Alive 是什么？**

因为 TCP 字节流没有边界，接收方靠 Content-Length 知道正文多长、
从哪开始是下一个响应；chunked 则是分块报长度，适合流式生成、事先不知道总长。
Keep-Alive（连接复用）让一条 TCP 连接连续处理多个请求，
省掉反复三次握手和慢启动的开销；HTTP/2 进一步做多路复用，
一条连接上并发多个请求流。

## 四、练习

1. **路径变量路由**：让 MiniHttpServer 支持 `/users/{id}` 这样的路由，
   把路径变量解析进 HttpRequest。想一想路由表的数据结构要怎么改。
2. **Keep-Alive**：改造 MiniHttpServer 支持一条连接处理多个请求
   （循环解析直到客户端关闭或 `Connection: close`），
   用原始 Socket 发两个请求验证。
3. **RPC 连接复用**：把 RpcClient 改成一条长连接多路复用——
   请求帧加请求 ID，响应按 ID 对应回等待的线程。
   这正是真实 RPC 框架的做法，也是理解「为什么需要请求 ID」的最好方式。
4. **NIO 版 HTTP**：用 Selector 重写 MiniHttpServer 的 IO 层，
   路由和解析逻辑复用。难点在半包：请求头可能分两次到达，
   你需要给每个连接维护一个累积缓冲区。
