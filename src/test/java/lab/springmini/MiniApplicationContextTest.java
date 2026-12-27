package lab.springmini;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import lab.springmini.annotation.Component;
import lab.springmini.demo.CircularA;
import lab.springmini.demo.OrderService;

/** 容器基础：包扫描、注入、单例、循环依赖的两种结局。 */
@Timeout(10)
class MiniApplicationContextTest {

    @Test
    void scanPackageRegistersComponentsAndInjectsDependencies() {
        try (MiniApplicationContext ctx = MiniApplicationContext.scanPackage("lab.springmini.demo")) {
            assertTrue(ctx.containsBean("orderServiceImpl"));
            assertTrue(ctx.containsBean("defaultPricingService"));
            assertTrue(ctx.containsBean("loggingAspect"));

            OrderService orderService = ctx.getBean(OrderService.class);
            OrderService.OrderResult result = orderService.placeOrder("SKU-TEA", 2);
            assertTrue(result.success());
            assertEquals(2598, result.totalPriceCents()); // 1299 * 2，定价与库存都注入成功才有此结果
            // @Transactional 生效：事务提交事件应出现
            assertTrue(ctx.txManager().events().stream().anyMatch(e -> e.startsWith("COMMIT")));
        }
    }

    @Test
    void beansAreSingletons() {
        try (MiniApplicationContext ctx = MiniApplicationContext.scanPackage("lab.springmini.demo")) {
            assertSame(ctx.getBean(OrderService.class), ctx.getBean(OrderService.class));
            assertSame(ctx.getBean("orderServiceImpl"), ctx.getBean(OrderService.class));
        }
    }

    @Test
    void fieldInjectionCircularDependencyIsResolvedByThreeLevelCache() {
        try (MiniApplicationContext ctx = MiniApplicationContext.scanPackage("lab.springmini.demo")) {
            CircularA a = ctx.getBean(CircularA.class);
            // A -> B -> A 必须指回同一个 A，单例语义没有被早期暴露破坏
            assertSame(a, a.b().a());
            assertEquals("B", a.b().whoAmI());
        }
    }

    /** 构造器循环依赖的一对：对象还没造出来就互相索要，无解。 */
    @Component
    static class CtorA {
        CtorA(CtorB b) {
        }
    }

    @Component
    static class CtorB {
        CtorB(CtorA a) {
        }
    }

    @Test
    void constructorCircularDependencyFailsFastWithChain() {
        MiniApplicationContext.BeanCurrentlyInCreationException e = assertThrows(
                MiniApplicationContext.BeanCurrentlyInCreationException.class,
                () -> new MiniApplicationContext(CtorA.class, CtorB.class));
        assertTrue(e.getMessage().contains("ctorA -> ctorB -> ctorA"), e.getMessage());
    }

    @Test
    void unknownBeanThrows() {
        try (MiniApplicationContext ctx = new MiniApplicationContext()) {
            assertThrows(MiniApplicationContext.NoSuchBeanException.class,
                    () -> ctx.getBean("不存在的Bean"));
            assertThrows(MiniApplicationContext.NoSuchBeanException.class,
                    () -> ctx.getBean(StringBuilder.class));
        }
    }

    @Test
    void transactionalMethodRollsBackOnException() {
        try (MiniApplicationContext ctx = MiniApplicationContext.scanPackage("lab.springmini.demo")) {
            OrderService orderService = ctx.getBean(OrderService.class);
            assertThrows(IllegalArgumentException.class,
                    () -> orderService.placeOrder("SKU-UNKNOWN", 1));
            assertTrue(ctx.txManager().events().stream().anyMatch(e -> e.startsWith("ROLLBACK")),
                    ctx.txManager().events().toString());
        }
    }
}
