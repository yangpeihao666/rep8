# 专题 11（L2）：Bean 生命周期全流程

> 代码在 `src/main/java/lab/level2/bean/`，测试在 `BeanMyBatisPoolTest`。
> 前置：L1 专题 3（迷你 IoC/AOP）。本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 八步顺序（默写版）

1. **实例化**：反射调构造器，属性全是默认值；
2. **属性填充**：依赖注入（字段/setter），循环依赖三级缓存就在这一步；
3. **Aware 回调**：BeanNameAware → BeanClassLoaderAware → BeanFactoryAware
   （ApplicationContextAware 由 BPP 处理，顺序更靠后）；
4. **BeanPostProcessor 前置**：postProcessBeforeInitialization；
   `@PostConstruct` 也在这一步（CommonAnnotationBeanPostProcessor）；
5. **初始化**：InitializingBean.afterPropertiesSet → 自定义 init-method；
6. **BeanPostProcessor 后置**：postProcessAfterInitialization，
   AOP 代理通常在此生成——注入到别人手里的可能是代理而非本体；
7. **使用中**：进单例池；
8. **销毁**：@PreDestroy → DisposableBean.destroy → destroy-method，
   容器关闭时按创建逆序执行；prototype 容器不管销毁。

### 1.2 三个高频追问

- **@PostConstruct 里能用注入的依赖吗？** 能，它在第 4 步，属性填充已完成；
  构造器里则还是 null——这也是构造器注入优于字段注入的理由之一：
  对象一出生就是完整的，且能用 final、能防循环依赖被掩盖。
- **BPP 前置与后置分工？** 改属性值用前置，包代理用后置；
  顺序反了代理包不到初始化后的状态。
- **为什么销毁逆序？** 后创建的 Bean 可能依赖先创建的，先销毁依赖者
  才不会在销毁时用到已销毁的对象。

### 1.3 与三级缓存的关系（L1 专题 3 复习）

属性填充（第 2 步）时若发现循环依赖，从三级缓存拿早期引用先注入，
等对方初始化完再补齐。构造器循环依赖无解，因为实例化（第 1 步）
还没完成就没有早期引用可暴露。

## 二、代码导读

- `BeanLifecycle.createBean`：八步逐段实现，每步往 events 流水记一笔。
- 单测断言完整事件序列，包括"orderService 先实例化、填充时才递归创建
  inventoryService"这个真实顺序细节。
- BPP 返回值替换 bean：演示后置可以换成代理（本实现原样返回，讲义说明）。
- close() 逆序销毁；prototype 每次新建且不销毁，单测覆盖。

## 三、面试问答 5 题

1. **Bean 生命周期顺序？** 实例化→属性填充→Aware→BPP 前→初始化
   （afterPropertiesSet→init-method）→BPP 后→使用→销毁。
2. **@PostConstruct 何时执行？** BPP 前置阶段，依赖已注入、初始化未开始。
3. **AOP 代理在哪一步生成？** BPP 后置（AbstractAutoProxyCreator），
   所以注入的是代理；循环依赖时靠三级缓存提前暴露代理。
4. **prototype Bean 会被容器销毁吗？** 不会，创建后容器不管，销毁归调用方。
5. **构造器注入 vs 字段注入？** 构造器：对象完整、final、防循环掩盖、易测试；
   字段：简洁但依赖隐藏、构造器里不可用。官方推荐构造器注入。

## 四、练习 4 题

1. 给容器加 @PostConstruct 模拟：在 BPP 前置阶段扫描注解方法并调用。
2. 写一个 BPP 后置把 OrderService 包成 JDK 代理打日志，验证注入拿到的是代理。
3. 实现构造器注入版 BeanDefinition，与 setter 版对比循环依赖行为。
4. 故意让 afterPropertiesSet 抛异常，观察容器状态，讨论 Spring 的处理方式。
