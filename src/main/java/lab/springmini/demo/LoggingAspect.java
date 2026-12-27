package lab.springmini.demo;

import java.util.Arrays;

import lab.springmini.annotation.Around;
import lab.springmini.annotation.Aspect;
import lab.springmini.annotation.Component;
import lab.springmini.annotation.Order;
import lab.springmini.aop.ProceedingJoinPoint;

/**
 * 日志切面：@Order(1) 表示它在外层——先打印进入，最后打印退出，
 * 把耗时切面和目标方法都包在里面。
 */
@Aspect
@Component
@Order(1)
public class LoggingAspect {

    @Around("*Service.*")
    public Object log(ProceedingJoinPoint pjp) throws Throwable {
        String name = pjp.getTarget().getClass().getSimpleName() + "." + pjp.getMethod().getName();
        System.out.println("[LOG] -> " + name + Arrays.toString(pjp.getArgs()));
        try {
            Object result = pjp.proceed();
            System.out.println("[LOG] <- " + name + " 返回 " + result);
            return result;
        } catch (Throwable e) {
            System.out.println("[LOG] <- " + name + " 抛出 " + e);
            throw e;
        }
    }
}
