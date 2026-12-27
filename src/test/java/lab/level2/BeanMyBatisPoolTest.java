package lab.level2;

import lab.level2.bean.BeanLifecycle;
import lab.level2.mybatis.MiniMyBatis;
import lab.level2.pool.MiniConnectionPool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Bean 生命周期流水 / MyBatis 一级缓存 / 连接池五机制。 */
class BeanMyBatisPoolTest {

    @Test
    void Bean生命周期顺序流水() {
        BeanLifecycle ctx = new BeanLifecycle();
        ctx.addPostProcessor(new BeanLifecycle.BeanPostProcessor() { });
        ctx.register("inventoryService", BeanLifecycle.BeanDefinition.of(BeanLifecycle.InventoryService.class));
        ctx.register("orderService", BeanLifecycle.BeanDefinition.of(BeanLifecycle.OrderService.class)
                .withProperties(Map.of("shopName", "赤羽台店",
                        "inventory", new BeanLifecycle.Ref("inventoryService")))
                .withInitDestroy("init", "cleanup"));
        BeanLifecycle.OrderService svc = (BeanLifecycle.OrderService) ctx.getBean("orderService");
        assertTrue(svc.isReady());
        // 单例：第二次 getBean 不重走生命周期
        assertSame(svc, ctx.getBean("orderService"));
        ctx.close();
        // 注意顺序：orderService 先实例化，属性填充时才递归创建依赖 inventoryService
        assertEquals(List.of(
                "orderService:1-实例化",
                "inventoryService:1-实例化",
                "inventoryService:4-BPP前置",
                "inventoryService:6-BPP后置",
                "orderService:2-属性填充",
                "orderService:3-BeanNameAware",
                "orderService:3-BeanFactoryAware",
                "orderService:4-BPP前置",
                "orderService:5-afterPropertiesSet",
                "orderService:5-init-method",
                "orderService:6-BPP后置",
                "orderService:8-DisposableBean.destroy",
                "orderService:8-destroy-method"), ctx.events());
    }

    @Test
    void prototype每次新建且容器不销毁() {
        BeanLifecycle ctx = new BeanLifecycle();
        ctx.register("inv", BeanLifecycle.BeanDefinition.of(BeanLifecycle.InventoryService.class).asPrototype());
        assertNotSame(ctx.getBean("inv"), ctx.getBean("inv"));
        ctx.close(); // 不抛错即可：prototype 销毁归调用方
    }

    @Test
    void MyBatis代理参数绑定与结果映射() {
        MiniMyBatis.SqlSessionFactory factory = new MiniMyBatis.SqlSessionFactory();
        try (MiniMyBatis.SqlSession session = factory.openSession()) {
            MiniMyBatis.DishMapper mapper = session.getMapper(MiniMyBatis.DishMapper.class);
            MiniMyBatis.Dish dish = new MiniMyBatis.Dish();
            dish.id = 1; dish.dishName = "味噌拉面"; dish.price = 980;
            assertEquals(1, mapper.insert(dish));
            MiniMyBatis.Dish found = mapper.findById(1);
            assertEquals("味噌拉面", found.dishName); // dish_name 列 → dishName 字段
            assertEquals(980, found.price);
            assertEquals(1, mapper.findAll().size());
            assertNull(mapper.findById(999));
        }
    }

    @Test
    void 一级缓存命中与增删改清缓存() {
        MiniMyBatis.SqlSessionFactory factory = new MiniMyBatis.SqlSessionFactory();
        try (MiniMyBatis.SqlSession session = factory.openSession()) {
            MiniMyBatis.DishMapper mapper = session.getMapper(MiniMyBatis.DishMapper.class);
            MiniMyBatis.Dish dish = new MiniMyBatis.Dish();
            dish.id = 1; dish.dishName = "拉面"; dish.price = 980;
            mapper.insert(dish);

            MiniMyBatis.Dish first = mapper.findById(1);
            int afterFirst = session.queryCount();
            MiniMyBatis.Dish second = mapper.findById(1);
            assertEquals(afterFirst, session.queryCount(), "同会话同查询应命中一级缓存");
            assertSame(first, second, "一级缓存返回同一对象引用");

            mapper.updatePrice(1, 1080); // 增删改清缓存
            MiniMyBatis.Dish third = mapper.findById(1);
            assertEquals(afterFirst + 1, session.queryCount(), "更新后应重新打 DB");
            assertEquals(1080, third.price);
        }
        // 新会话 = 新一级缓存，查不到旧会话的缓存
        try (MiniMyBatis.SqlSession session2 = factory.openSession()) {
            assertEquals(1080, session2.getMapper(MiniMyBatis.DishMapper.class).findById(1).price);
            assertEquals(1, session2.queryCount());
        }
    }

    @Test
    void 连接池借还与上限超时() throws Exception {
        try (MiniConnectionPool pool = new MiniConnectionPool(new MiniConnectionPool.Config(2, 200, 60_000))) {
            MiniConnectionPool.PooledConnection c1 = pool.borrow();
            MiniConnectionPool.PooledConnection c2 = pool.borrow();
            assertEquals(2, pool.activeCount());
            assertThrows(IllegalStateException.class, pool::borrow); // 满 + 超时
            int c1Id = c1.id();
            c1.close();
            c1.close(); // 幂等
            assertEquals(1, pool.idleCount());
            MiniConnectionPool.PooledConnection c3 = pool.borrow(); // 复用归还的那条
            assertEquals(c1Id, c3.id());
            c2.close();
            c3.close();
            assertEquals(0, pool.activeCount());
        }
    }

    @Test
    void 归还唤醒等待者() throws Exception {
        try (MiniConnectionPool pool = new MiniConnectionPool(new MiniConnectionPool.Config(1, 5_000, 60_000))) {
            MiniConnectionPool.PooledConnection c1 = pool.borrow();
            ExecutorService exec = Executors.newSingleThreadExecutor();
            AtomicReference<String> result = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            exec.submit(() -> {
                try (MiniConnectionPool.PooledConnection c = pool.borrow()) {
                    result.set(c.execute("SELECT 1"));
                } catch (Exception e) {
                    result.set("ERR:" + e.getMessage());
                } finally {
                    done.countDown();
                }
            });
            Thread.sleep(150); // 让等待者先堵上
            c1.close();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(result.get().startsWith("OK"), result.get());
            exec.shutdown();
        }
    }

    @Test
    void 死连接借出前校验丢弃重建() throws Exception {
        try (MiniConnectionPool pool = new MiniConnectionPool(new MiniConnectionPool.Config(2, 1_000, 60_000))) {
            MiniConnectionPool.PooledConnection c1 = pool.borrow();
            int deadId = c1.id();
            c1.close();
            pool.killIdleConnectionForTest(); // 模拟 DB 重启掐断空闲连接
            MiniConnectionPool.PooledConnection c2 = pool.borrow();
            assertNotEquals(deadId, c2.id(), "死连接应被丢弃并补建新连接");
            assertTrue(c2.execute("SELECT 1").startsWith("OK"));
            c2.close();
        }
    }

    @Test
    void 泄漏检测告警() throws Exception {
        try (MiniConnectionPool pool = new MiniConnectionPool(new MiniConnectionPool.Config(2, 1_000, 100))) {
            MiniConnectionPool.PooledConnection leaked = pool.borrow();
            Thread.sleep(180);
            List<MiniConnectionPool.LeakWarning> warnings = pool.checkLeaks();
            assertEquals(1, warnings.size());
            assertEquals(leaked.id(), warnings.get(0).connectionId());
            assertFalse(warnings.get(0).borrowStack().isBlank(), "告警应带借出堆栈定位代码");
            assertTrue(pool.checkLeaks().isEmpty(), "同一条连接只报一次");
            leaked.close();
        }
    }
}
