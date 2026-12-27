package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 环绕通知：通知方法拿到 ProceedingJoinPoint，自己决定何时（甚至是否）
 * 调用 proceed() 执行目标方法，因此它能同时做前置、后置、异常处理，
 * 是五种通知里最强的一种（Spring 的 @Around 同理）。
 * <p>
 * 切点表达式用简化语法「类名模式.方法名模式」，* 是通配符，
 * 例如 "*Service.*" 表示所有以 Service 结尾的类（或其实现的接口）的全部方法。
 * 真实 Spring 用 AspectJ 表达式 execution(...)，原理相同：都是模式匹配。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Around {
    String value();
}
