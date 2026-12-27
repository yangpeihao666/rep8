package lab.springmini.aop;

import java.lang.reflect.Method;

/**
 * 一条已解析的通知：哪个切面实例的哪个方法、切点是什么、顺序多少。
 * 容器启动时把所有 @Aspect 类里的 @Around 方法收集成 AspectAdvice 列表，
 * 之后每次创建 Bean 时拿它来判断「这个 Bean 要不要被代理、被哪些通知织入」。
 */
public record AspectAdvice(Object aspect, Method method, String pointcut, int order) {
}
