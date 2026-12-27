package lab.level2.mybatis;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MyBatis 原理迷你版（L2）：Mapper 接口为什么不用写实现类？
 *
 * <p>全链路（面试默写版）：
 * <pre>
 * sqlSession.getMapper(UserMapper.class)
 *   → JDK 动态代理生成代理对象（MapperProxy 实现 InvocationHandler）
 *   → 调方法时按"接口全名.方法名"查 MappedStatement（注解/XML 解析出的 SQL 模板）
 *   → 参数绑定：#{name} 占位符换成 ?，值按顺序收集（防 SQL 注入的根本：预编译参数）
 *   → Executor 执行（SimpleExecutor 每次新建 Statement；Reuse 复用；Batch 攒批）
 *   → ResultSetHandler 把结果行按列名映射到对象字段（下划线转驼峰）
 * </pre>
 * 一级缓存：SqlSession 级别，同一个会话里相同 statement+参数的查询第二次直接命中，
 * 不打 DB；任何增删改都会清空它（怕读到旧数据）。它默认开启、关不掉，
 * 只能靠 flushCache/换会话绕开——这也是"为什么查不到刚更新的数据"的经典排查点：
 * 另一个会话改了库，本会话一级缓存里还是旧的。二级缓存是 namespace 级别跨会话，
 * 需显式开启，实体要可序列化，生产中多被 Redis 替代，知道概念即可。
 *
 * <p>本实现用内存 Map 模拟执行器（离线仓库无 H2，且实验室零依赖）：
 * FakeDatabase 是"表名 → 行列表"，MiniExecutor 解析极简 SQL 子集
 * （SELECT/INSERT/UPDATE/DELETE + 单条件 WHERE col=#{x}）。
 * 真实 MyBatis 把这一步换成 JDBC PreparedStatement，其余结构一一对应：
 * 本类的 Statement 模板 ≈ MappedStatement，bindParams ≈ BoundSql 参数映射，
 * queryCount 计数器用来在单测里证明缓存命中。
 */
public class MiniMyBatis {

    // ---- 注解：对应 MyBatis 的 @Select/@Insert/@Update/@Delete/@Param ----
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Select {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Insert {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Update {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Delete {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    public @interface Param {
        String value();
    }

    /** 内存假 DB：表名 → 行（列名→值）。相当于 JDBC 背后的数据库。 */
    public static class FakeDatabase {
        final Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();

        public List<Map<String, Object>> table(String name) {
            return tables.computeIfAbsent(name, k -> new ArrayList<>());
        }
    }

    /**
     * 迷你执行器：解析 SQL 模板、绑定 #{param}、在假 DB 上执行。
     * queryCount 只统计真正打到 DB 的查询次数，单测靠它断言一级缓存命中。
     */
    static class MiniExecutor {
        private final FakeDatabase db;
        int queryCount;
        int updateCount;

        MiniExecutor(FakeDatabase db) {
            this.db = db;
        }

        private static final Pattern PLACEHOLDER = Pattern.compile("#\\{(\\w+)}");

        /** 把 #{name} 换成 ? 并按出现顺序收集参数值——这就是预编译参数绑定的模拟。 */
        record BoundSql(String sql, List<Object> params) {
        }

        BoundSql bind(String template, Map<String, Object> args) {
            Matcher m = PLACEHOLDER.matcher(template);
            StringBuilder sql = new StringBuilder();
            List<Object> params = new ArrayList<>();
            while (m.find()) {
                String name = m.group(1);
                if (!args.containsKey(name)) {
                    throw new IllegalArgumentException("参数未绑定: #{" + name + "}，可用参数 " + args.keySet());
                }
                params.add(args.get(name));
                m.appendReplacement(sql, "?");
            }
            m.appendTail(sql);
            return new BoundSql(sql.toString(), params);
        }

        List<Map<String, Object>> query(String template, Map<String, Object> args) {
            queryCount++;
            BoundSql bound = bind(template, args);
            // SELECT ... FROM t [WHERE col = ?]
            Matcher m = Pattern.compile("(?i)FROM\\s+(\\w+)(?:\\s+WHERE\\s+(\\w+)\\s*=\\s*\\?)?")
                    .matcher(bound.sql());
            if (!m.find()) throw new IllegalArgumentException("不支持的 SELECT: " + bound.sql());
            String table = m.group(1);
            String whereCol = m.group(2);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> row : db.table(table)) {
                if (whereCol == null || equalsLoose(row.get(whereCol), bound.params().get(0))) {
                    rows.add(new LinkedHashMap<>(row));
                }
            }
            return rows;
        }

        int update(String template, Map<String, Object> args) {
            updateCount++;
            BoundSql bound = bind(template, args);
            String sql = bound.sql().trim();
            String upper = sql.toUpperCase();
            if (upper.startsWith("INSERT")) {
                Matcher m = Pattern.compile("(?i)INSERT\\s+INTO\\s+(\\w+)\\s*\\(([^)]+)\\)")
                        .matcher(sql);
                if (!m.find()) throw new IllegalArgumentException("不支持的 INSERT: " + sql);
                String[] cols = m.group(2).split(",");
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < cols.length; i++) {
                    row.put(cols[i].trim(), bound.params().get(i));
                }
                db.table(m.group(1)).add(row);
                return 1;
            }
            if (upper.startsWith("UPDATE")) {
                Matcher m = Pattern.compile("(?i)UPDATE\\s+(\\w+)\\s+SET\\s+(\\w+)\\s*=\\s*\\?\\s+WHERE\\s+(\\w+)\\s*=\\s*\\?")
                        .matcher(sql);
                if (!m.find()) throw new IllegalArgumentException("不支持的 UPDATE: " + sql);
                int affected = 0;
                for (Map<String, Object> row : db.table(m.group(1))) {
                    if (equalsLoose(row.get(m.group(3)), bound.params().get(1))) {
                        row.put(m.group(2), bound.params().get(0));
                        affected++;
                    }
                }
                return affected;
            }
            if (upper.startsWith("DELETE")) {
                Matcher m = Pattern.compile("(?i)DELETE\\s+FROM\\s+(\\w+)\\s+WHERE\\s+(\\w+)\\s*=\\s*\\?")
                        .matcher(sql);
                if (!m.find()) throw new IllegalArgumentException("不支持的 DELETE: " + sql);
                int before = db.table(m.group(1)).size();
                db.table(m.group(1)).removeIf(row -> equalsLoose(row.get(m.group(2)), bound.params().get(0)));
                return before - db.table(m.group(1)).size();
            }
            throw new IllegalArgumentException("不支持的 SQL: " + sql);
        }

        private static boolean equalsLoose(Object a, Object b) {
            if (a == null || b == null) return a == b;
            if (a instanceof Number na && b instanceof Number nb) {
                return na.longValue() == nb.longValue();
            }
            return a.equals(b);
        }
    }

    /**
     * SqlSession：一次会话 = 一个一级缓存的生命周期。
     * 真实 MyBatis 里 SqlSession 非线程安全（内部缓存是普通 HashMap），
     * Spring 集成靠 SqlSessionTemplate + 事务同步让每线程用自己的会话。
     */
    public static class SqlSession implements AutoCloseable {
        private final MiniExecutor executor;
        /** 一级缓存：key = statementId + 参数，value = 查询结果（同一个对象引用！） */
        private final Map<String, Object> localCache = new LinkedHashMap<>();
        private boolean closed;

        SqlSession(FakeDatabase db) {
            this.executor = new MiniExecutor(db);
        }

        @SuppressWarnings("unchecked")
        public <T> T getMapper(Class<T> mapperInterface) {
            InvocationHandler handler = (proxy, method, args) -> invoke(mapperInterface, method, args);
            return (T) Proxy.newProxyInstance(mapperInterface.getClassLoader(),
                    new Class<?>[]{mapperInterface}, handler);
        }

        private Object invoke(Class<?> mapperInterface, Method method, Object[] args) {
            if (closed) throw new IllegalStateException("SqlSession 已关闭");
            String statementId = mapperInterface.getName() + "." + method.getName();
            Map<String, Object> paramMap = buildParamMap(method, args);

            Select select = method.getAnnotation(Select.class);
            if (select != null) {
                String cacheKey = statementId + paramMap;
                if (localCache.containsKey(cacheKey)) {
                    return localCache.get(cacheKey); // 一级缓存命中，不打 DB
                }
                List<Map<String, Object>> rows = executor.query(select.value(), paramMap);
                Object result = mapResult(method, rows);
                localCache.put(cacheKey, result);
                return result;
            }
            String sql = null;
            if (method.isAnnotationPresent(Insert.class)) sql = method.getAnnotation(Insert.class).value();
            if (method.isAnnotationPresent(Update.class)) sql = method.getAnnotation(Update.class).value();
            if (method.isAnnotationPresent(Delete.class)) sql = method.getAnnotation(Delete.class).value();
            if (sql != null) {
                int affected = executor.update(sql, paramMap);
                localCache.clear(); // 增删改清一级缓存：宁可多查一次，不读旧数据
                return affected;
            }
            throw new IllegalStateException("方法没有 SQL 注解: " + statementId);
        }

        /** 参数绑定规则：@Param 命名 / 单个 POJO 展开字段 / 单个简单参数任意名。 */
        private Map<String, Object> buildParamMap(Method method, Object[] args) {
            Map<String, Object> map = new LinkedHashMap<>();
            if (args == null) return map;
            var params = method.getParameters();
            for (int i = 0; i < args.length; i++) {
                Param p = params[i].getAnnotation(Param.class);
                if (p != null) {
                    map.put(p.value(), args[i]);
                } else if (args.length == 1 && !isSimple(args[i])) {
                    // 单个 POJO：字段名即参数名（#{name} 取 getName/字段）
                    for (Field f : args[i].getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        try {
                            map.put(f.getName(), f.get(args[i]));
                        } catch (IllegalAccessException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                } else {
                    map.put("param" + (i + 1), args[i]);
                    map.put("arg" + i, args[i]);
                }
            }
            return map;
        }

        private boolean isSimple(Object o) {
            return o instanceof Number || o instanceof String || o instanceof Boolean;
        }

        /** 结果映射：行 → 对象，列名下划线转驼峰匹配字段；返回 List 或单个对象。 */
        private Object mapResult(Method method, List<Map<String, Object>> rows) {
            Class<?> returnType = method.getReturnType();
            if (List.class.isAssignableFrom(returnType)) {
                Class<?> elementType = (Class<?>) ((java.lang.reflect.ParameterizedType)
                        method.getGenericReturnType()).getActualTypeArguments()[0];
                List<Object> list = new ArrayList<>();
                for (Map<String, Object> row : rows) list.add(rowToObject(row, elementType));
                return list;
            }
            if (rows.isEmpty()) return null;
            if (rows.size() > 1) throw new IllegalStateException("期望单行却查到 " + rows.size() + " 行");
            return rowToObject(rows.get(0), returnType);
        }

        private Object rowToObject(Map<String, Object> row, Class<?> type) {
            try {
                Object obj = type.getDeclaredConstructor().newInstance();
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    String fieldName = snakeToCamel(e.getKey());
                    try {
                        Field f = type.getDeclaredField(fieldName);
                        f.setAccessible(true);
                        f.set(obj, convert(e.getValue(), f.getType()));
                    } catch (NoSuchFieldException ignored) {
                        // 列没有对应字段就跳过，真实 MyBatis 默认也是忽略（autoMapping 行为）
                    }
                }
                return obj;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("结果映射失败: " + type, e);
            }
        }

        private Object convert(Object value, Class<?> target) {
            if (value == null || target.isInstance(value)) return value;
            if (value instanceof Number n) {
                if (target == int.class || target == Integer.class) return n.intValue();
                if (target == long.class || target == Long.class) return n.longValue();
            }
            return value;
        }

        private String snakeToCamel(String s) {
            StringBuilder sb = new StringBuilder();
            boolean upper = false;
            for (char c : s.toCharArray()) {
                if (c == '_') upper = true;
                else {
                    sb.append(upper ? Character.toUpperCase(c) : c);
                    upper = false;
                }
            }
            return sb.toString();
        }

        /** 手动清一级缓存，对应 sqlSession.clearCache()。 */
        public void clearCache() {
            localCache.clear();
        }

        public int queryCount() {
            return executor.queryCount;
        }

        @Override
        public void close() {
            closed = true;
            localCache.clear();
        }
    }

    /** 工厂：持有共享的"数据库"，每次 openSession 给一个新会话（新一级缓存）。 */
    public static class SqlSessionFactory {
        private final FakeDatabase db = new FakeDatabase();

        public SqlSession openSession() {
            return new SqlSession(db);
        }

        public FakeDatabase database() {
            return db;
        }
    }

    // ---------------------------------------------------------------- 演示 Mapper

    public static class Dish {
        public long id;
        public String dishName;   // 列 dish_name → 驼峰映射
        public int price;

        @Override
        public String toString() {
            return "Dish{id=" + id + ", dishName=" + dishName + ", price=" + price + "}";
        }
    }

    public interface DishMapper {
        @Select("SELECT * FROM dish WHERE id = #{id}")
        Dish findById(@Param("id") long id);

        @Select("SELECT * FROM dish")
        List<Dish> findAll();

        @Insert("INSERT INTO dish (id, dish_name, price) VALUES (#{id}, #{dishName}, #{price})")
        int insert(Dish dish);

        @Update("UPDATE dish SET price = #{price} WHERE id = #{id}")
        int updatePrice(@Param("id") long id, @Param("price") int price);
    }

    public static void main(String[] args) {
        SqlSessionFactory factory = new SqlSessionFactory();
        try (SqlSession session = factory.openSession()) {
            DishMapper mapper = session.getMapper(DishMapper.class);
            Dish ramen = new Dish();
            ramen.id = 1;
            ramen.dishName = "味噌拉面";
            ramen.price = 980;
            mapper.insert(ramen);

            System.out.println("第一次查: " + mapper.findById(1) + "，打 DB 次数=" + session.queryCount());
            System.out.println("第二次查: " + mapper.findById(1) + "，打 DB 次数=" + session.queryCount()
                    + "（一级缓存命中）");
            mapper.updatePrice(1, 1080);
            System.out.println("改价后再查: " + mapper.findById(1) + "，打 DB 次数=" + session.queryCount()
                    + "（增删改已清缓存）");
        }
    }
}
