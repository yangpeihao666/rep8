package lab.springmini;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import lab.springmini.annotation.Around;
import lab.springmini.annotation.Aspect;
import lab.springmini.annotation.Component;
import lab.springmini.annotation.Order;
import lab.springmini.aop.ProceedingJoinPoint;

/** AOP：JDK 代理生成、多切面洋葱顺序、切点只匹配目标类。 */
@Timeout(10)
class AopTest {

    static final List<String> TRACE = new ArrayList<>();

    interface GreeterService {
        String greet(String name);
    }

    @Component
    static class GreeterServiceImpl implements GreeterService {
        @Override
        public String greet(String name) {
            TRACE.add("target");
            return "你好，" + name;
        }
    }

    /** 不匹配切点的普通 Bean：不应被代理。 */
    @Component
    static class PlainBean {
        String ping() {
            return "pong";
        }
    }

    @Aspect
    @Component
    @Order(1)
    static class OuterAspect {
        @Around("*Service.*")
        public Object around(ProceedingJoinPoint pjp) throws Throwable {
            TRACE.add("outer-before");
            Object result = pjp.proceed();
            TRACE.add("outer-after");
            return result;
        }
    }

    @Aspect
    @Component
    @Order(2)
    static class InnerAspect {
        @Around("*Service.*")
        public Object around(ProceedingJoinPoint pjp) throws Throwable {
            TRACE.add("inner-before");
            Object result = pjp.proceed();
            TRACE.add("inner-after");
            return result;
        }
    }

    @BeforeEach
    void clearTrace() {
        TRACE.clear();
    }

    @Test
    void multipleAspectsWrapInOrder() {
        try (MiniApplicationContext ctx = new MiniApplicationContext(
                GreeterServiceImpl.class, OuterAspect.class, InnerAspect.class, PlainBean.class)) {
            GreeterService greeter = ctx.getBean(GreeterService.class);
            assertTrue(Proxy.isProxyClass(greeter.getClass()), "匹配切点的 Bean 应被 JDK 代理");

            assertEquals("你好，山下", greeter.greet("山下"));
            // order 小的在外层：先进后出，洋葱结构
            assertEquals(List.of("outer-before", "inner-before", "target", "inner-after", "outer-after"),
                    TRACE);
        }
    }

    @Test
    void nonMatchingBeanIsNotProxied() {
        try (MiniApplicationContext ctx = new MiniApplicationContext(
                GreeterServiceImpl.class, OuterAspect.class, PlainBean.class)) {
            Object plain = ctx.getBean(PlainBean.class);
            assertEquals(PlainBean.class, plain.getClass());
        }
    }
}
