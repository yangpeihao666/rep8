# 专题 12（L2）：MyBatis 原理迷你版

> 代码在 `src/main/java/lab/level2/mybatis/`，测试在 `BeanMyBatisPoolTest`。
> 前置：L1 专题 3（动态代理）、专题 5（数据库）。离线仓库无 H2，
> 本实现用内存 Map 模拟执行器，结构与真实 MyBatis 一一对应。
> 本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 Mapper 接口为什么不用实现类

`getMapper(UserMapper.class)` 返回 JDK 动态代理（MapperProxy）；
调方法时按"接口全名.方法名"查 MappedStatement（注解/XML 解析出的
SQL 模板），绑定参数后交给 Executor 执行，结果由 ResultSetHandler
映射成对象。所谓"接口即实现"，本质是代理 + 配置驱动。

### 1.2 参数绑定：#{} vs ${}

`#{name}` 换成 `?` 走 PreparedStatement 预编译参数，防 SQL 注入；
`${name}` 是字符串直拼，有注入风险，只用于表名/排序字段等不能预编译的位置
（且必须白名单校验）。参数来源：@Param 命名、单个 POJO 展开字段、
Map、单个简单参数。

### 1.3 Executor 三种

SimpleExecutor 每次新建 Statement；ReuseExecutor 复用 Statement；
BatchExecutor 攒批提交（批量插入用它，注意要手动 flushStatements，
且与自增主键回填冲突）。默认 Simple。

### 1.4 一级缓存与二级缓存

一级缓存：SqlSession 级别，默认开、关不掉。同会话相同 statement+参数
第二次查直接命中（返回**同一对象引用**）；任何增删改清空它。
经典坑：另一会话改了库，本会话查到的还是旧值——排查"查不到新数据"
先想一级缓存。Spring 集成时 SqlSessionTemplate 保证事务内同一会话、
事务结束即关，所以一级缓存生命周期=事务。

二级缓存：namespace 级别跨会话，需显式开启、实体可序列化；
多表关联时易脏，生产多被 Redis 替代，知道概念即可。

### 1.5 结果映射

列名→字段：下划线转驼峰（mapUnderscoreToCamelCase）或 resultMap 显式映射；
一对多用 collection、association，嵌套查询有 N+1 问题，优先 join 映射。

## 二、代码导读

- `MiniMyBatis.SqlSession.getMapper`：JDK 代理，invoke 里分发查询/更新。
- `MiniExecutor.bind`：#{name}→? 并按序收集参数，模拟预编译绑定。
- `localCache`：key=statementId+参数；增删改 clear()。单测用 queryCount
  断言命中（第二次查不打 DB、返回同一引用、更新后重新查）。
- `FakeDatabase`：内存表模拟 DB；真实 MyBatis 这一步是 JDBC。

## 三、面试问答 5 题

1. **Mapper 接口原理？** JDK 动态代理 + MappedStatement 配置驱动，见 1.1。
2. **#{} 与 ${} 区别？** 预编译参数防注入 vs 字符串直拼；表名排序才用 ${} 并白名单。
3. **一级缓存何时失效？** 增删改、clearCache、会话关闭；同会话同查询命中同一引用。
4. **查不到刚更新的数据怎么排查？** 先想一级缓存（同会话旧值）、再想事务隔离级别、
   最后想二级缓存/Redis。
5. **MyBatis 批量插入怎么做？** BatchExecutor 或 foreach 拼多值 INSERT；
   注意参数个数上限与主键回填。

## 四、练习 4 题

1. 给迷你版加二级缓存（namespace 级 Map + 增删改失效），写单测验证跨会话命中。
2. 实现 ${} 直拼并演示注入攻击（传入 `1 OR 1=1`），再加白名单校验堵住。
3. 支持 WHERE 双条件（AND），扩展执行器解析。
4. 实现一对多映射：订单 join 明细行 → Order 含 List<Item>。
