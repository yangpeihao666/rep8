# 专题3：迷你 Spring（IoC + AOP + 声明式事务）

亲手实现一个能跑的 Spring 骨架：包扫描、依赖注入、单例池、三级缓存解循环依赖、
JDK 动态代理 AOP、事务传播。代码在 `src/main/java/lab/springmini/`，零框架依赖。

## 一、原理

### 1. IoC：控制反转与依赖注入

没有容器时，对象自己 `new` 依赖：`new OrderServiceImpl(new DefaultPricingService(), ...)`。
依赖关系写死在代码里，换实现要改代码、测试时没法替换假对象。

IoC 把「创建和组装对象」的控制权反转给容器：你只声明「我需要一个 PricingService」，
容器负责找到实现、创建、注入。依赖注入（DI）是实现 IoC 的手段，常见三种：

| 方式 | 写法 | 评价 |
|---|---|---|
| 构造器注入 | 构造器参数 | **推荐**：依赖不可变（final）、对象一出生就完整、不用容器也能手动构造测试 |
| 字段注入 | `@Autowired private X x;` | 简洁但隐藏依赖、无法 final、脱离容器就是 null |
| setter 注入 | setter 方法 | 适合可选依赖，现在较少用 |

容器启动分两步：先扫描注解收集 **BeanDefinition**（只有元数据，还没创建对象），
再按定义实例化并注入。默认急切创建全部单例，配置错误在启动期就暴露，
而不是等第一个请求进来才炸。

### 2. 单例池与三级缓存

Spring 的 Bean 默认单例：容器里只存一份，所有注入点共享。单例池就是一张 Map。
但创建过程中有个难题——**循环依赖**：A 依赖 B，B 又依赖 A。

- **构造器注入的循环**：A 还没造出来就要 B，B 又要 A。没有任何对象引用可以先给出去，
  无解，Spring 直接抛 `BeanCurrentlyInCreationException`。本实验室同样。
- **字段注入的循环**：A 先实例化（字段先空着），创建 B 时 B 需要 A，
  可以先把「还没填完字段的 A」给 B，B 完成后再回头把 B 填进 A。能解，靠三级缓存：

| 缓存 | 内容 | 作用 |
|---|---|---|
| 一级 `singletonObjects` | 完全创建好的单例 | 日常 `getBean` 走这里 |
| 二级 `earlySingletonObjects` | 已提前暴露的早期引用（可能还没填完字段） | 循环依赖的对方先拿这个 |
| 三级 `singletonFactories` | 生产早期引用的工厂 | 延迟决定要不要提前建 AOP 代理 |

为什么需要三级而不是直接把半成品放二级？因为 Bean 可能需要 **AOP 代理**：
提前暴露出去的必须是代理对象，否则循环依赖的对方拿到的是没织入切面的裸对象，
而且和最终单例不是同一个对象，单例语义就破了。用工厂延迟生产，
只在「确实发生了循环依赖、有人来要早期引用」时才创建代理；
没有循环时代理在正常初始化阶段创建，避免无谓的提前代理。

### 3. AOP：JDK 动态代理与拦截链

AOP 解决横切关注点（日志、事务、权限）：这些逻辑散落在每个方法里会重复又难维护，
抽成切面后由代理统一织入。

**JDK 动态代理**：运行期生成一个实现指定接口的代理类，所有方法调用先进
`InvocationHandler.invoke()`，我们在里面决定先做什么、再调用目标方法、后做什么。
前提是目标类必须有接口；没接口时 Spring 改用 CGLIB（生成目标类的子类）。
这也是「为什么 Spring 推荐面向接口编程」的实际原因之一。

**拦截链**：多个切面织入同一方法时按 `@Order` 排成洋葱——order 小的在外层
（先进入、后退出）。每个环绕通知拿到 `ProceedingJoinPoint`，
调用 `proceed()` 才往下一环走；不调用就拦截掉这次调用，调用多次相当于重试。

两个经典坑，都源于「代理」二字：

1. **自调用不生效**：同类内部 `this.methodB()` 不经过代理，
   methodB 上的 `@Transactional`/切面全部失效。解法：拆到另一个 Bean，
   或注入自己的代理再调用。
2. **final 方法/类**：CGLIB 靠继承，final 的东西代理不了；
   JDK 代理则要求有接口。选哪种代理，Spring Boot 2.x 起默认 CGLIB。

### 4. 声明式事务与传播行为

`@Transactional` 本身不做任何事：AOP 代理发现方法带这个注解，
就把调用包进事务管理器——正常返回提交、抛异常回滚。所以它同样受自调用坑影响。

事务上下文**绑定在当前线程**上（ThreadLocal），同一线程的嵌套调用能看见外层事务，
换线程（如 `@Async`、新开线程）就看不见，事务不传递。数据库连接也是这样绑定的。

传播行为回答「内层方法被外层事务方法调用时怎么办」，最常用两种：

- **REQUIRED**（默认）：有事务就加入，没有就新建。内层和外层同生共死。
  内层抛异常时不直接回滚，而是把整个事务标记 **rollbackOnly**；
  哪怕外层 catch 吞掉异常想提交，提交时也会发现标记改为回滚，
  并抛 `UnexpectedRollbackException`。这是最容易踩的坑。
- **REQUIRES_NEW**：挂起当前事务，新建独立事务，结束后恢复。
  典型场景：操作日志要独立落库，主业务回滚也不能把日志带走。

（Spring 共七种：还有 SUPPORTS、MANDATORY、NOT_SUPPORTED、NEVER、NESTED，
其中 NESTED 用保存点实现部分回滚。面试说清 REQUIRED/REQUIRES_NEW 的区别通常够用。）

## 二、代码导读

```
lab/springmini/
├── annotation/        自写注解：Component/Autowired/Aspect/Around/Order/Transactional
├── MiniApplicationContext.java   容器：扫描、注入、三级缓存
├── aop/               ProceedingJoinPoint、AspectAdvice、AopProxyFactory（JDK 代理+拦截链）
├── tx/                Propagation、TxManager（线程绑定、挂起/恢复、rollbackOnly）
└── demo/              订货场景：OrderService + 定价/库存 + 日志/耗时切面 + 循环依赖一对
```

阅读顺序建议：

1. `annotation/*`——先看注解长什么样，尤其注意 `RUNTIME` 保留级别：
   容器运行期靠反射读注解，级别不够就读不到。
2. `MiniApplicationContext.scan()`——包名转路径、遍历 `.class` 文件、
   加载类挑 `@Component`。这就是 `@ComponentScan` 的主线（真实 Spring 还处理 jar 和 ASM）。
3. `MiniApplicationContext.createBean()`——创建五步：查三级缓存 → 实例化（构造器注入）
   → 放三级工厂 → 填字段 → 织入 AOP 进一级缓存。循环依赖的解法全在这一个方法里。
4. `AopProxyFactory`——`wrapIfNeeded` 判断要不要代理；
   `InterceptingHandler.invokeChain` 递归推进拦截链；
   注意反射调用必须拆开 `InvocationTargetException`，否则业务异常被包装、事务判断失真。
5. `TxManager.execute()`——传播行为状态机。挂起/恢复用栈实现，
   事件流水记进 `events()` 方便观察和断言。
6. `demo/SpringMiniDemo.main`——跑一遍看日志/耗时切面的洋葱顺序和事务事件。

运行：

```bash
mvn -o test -Dtest='lab.springmini.**'
java -cp target/classes lab.springmini.demo.SpringMiniDemo
```

## 三、面试问答

**Q1：Spring 如何解决循环依赖？三级缓存各存什么，为什么需要三级？**

字段/setter 注入的单例循环依赖靠三级缓存：实例化后把早期引用工厂放三级，
对方来要时工厂生产早期引用并提升到二级，创建完成进一级、清理二三级。
需要三级（工厂）是因为 AOP：提前暴露的必须是代理而非裸对象，
用工厂延迟到真正发生循环时才决定是否提前建代理。
构造器注入的循环无解——对象尚未存在，没有引用可暴露，直接抛异常；
原型（prototype）作用域的循环依赖也无解，因为不进单例缓存。

**Q2：JDK 动态代理和 CGLIB 有什么区别？Spring 怎么选？**

JDK 代理生成实现接口的代理类，要求目标有接口；CGLIB 生成目标类的子类，
不要求接口，但 final 类/方法无法代理。Spring 的规则：有接口默认 JDK
（可配置强制 CGLIB），无接口用 CGLIB；Spring Boot 2.x 起默认统一 CGLIB
（`spring.aop.proxy-target-class=true`）。两者都是运行期生成字节码。

**Q3：@Transactional 在什么情况下会失效？**

① 同类自调用不经代理；② 方法非 public（代理拦截不到，Spring 默认只对 public 生效）；
③ 异常被 catch 吞掉，代理看不到异常就不回滚；④ 抛的是受检异常且没配
`rollbackFor`（默认只回滚 RuntimeException 和 Error）；
⑤ 数据库引擎不支持事务（如 MyISAM）；⑥ Bean 没被 Spring 管理（自己 new 的）。
根源都是「注解靠代理生效」这一条。

**Q4：REQUIRED 和 REQUIRES_NEW 的区别？内层 REQUIRED 抛异常被外层 catch 会怎样？**

REQUIRED 加入现有事务，同生共死；REQUIRES_NEW 挂起外层、新开独立事务，
内层提交后外层回滚也不影响它。内层 REQUIRED 抛异常会把事务标记 rollbackOnly，
外层即使 catch 吞掉、正常返回，提交时仍会回滚并抛 UnexpectedRollbackException。

**Q5：为什么推荐构造器注入而不是字段注入？**

依赖显式声明在构造器签名里，不会隐藏；字段可 final、对象创建即完整；
脱离容器也能手动构造做单元测试；循环依赖在启动期就暴露而不是运行期才发现。
字段注入唯一的优势是写起来短。Spring 官方文档也推荐构造器注入。

## 四、练习

1. **加 @Qualifier**：给容器加一个按名称消歧的注解，
   让两个同类型实现能按名字注入。想一想：注入点要从哪里读到这个名字？
2. **原型作用域**：给 `@Component` 加 `scope` 属性，
   prototype 的 Bean 每次 `getBean` 都新建、不进单例池。
   然后验证：原型 Bean 的字段循环依赖为什么会无限递归？
3. **@Before/@AfterReturning**：在切面里支持这两种通知，
   想清楚它们和 @Around 在拦截链里如何统一排序。
4. **自调用演示**：在 demo 里加一个方法内部调用同类的 @Transactional 方法，
   用事务事件流水证明事务没生效；再用「注入自己代理」的方式修好它。
