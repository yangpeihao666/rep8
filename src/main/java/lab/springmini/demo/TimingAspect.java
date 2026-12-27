package lab.springmini.demo;

import lab.springmini.annotation.Around;
import lab.springmini.annotation.Aspect;
import lab.springmini.annotation.Component;
import lab.springmini.annotation.Order;
import lab.springmini.aop.ProceedingJoinPoint;

/**
 * 耗时切面：@Order(2) 在日志切面内层，量到的更接近目标方法本身的耗时。
 * 两个切面织入同一方法时，执行顺序就是「外层进入 -&gt; 内层进入 -&gt; 目标 -&gt;
 * 内层退出 -&gt; 外层退出」，像洋葱一样。
 */
@Aspect
@Component
@Order(2)
public class TimingAspect {

    @Around("*Service.*")
    public Object time(ProceedingJoinPoint pjp) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();
        } finally {
            long micros = (System.nanoTime() - start) / 1_000;
            System.out.println("[TIME] " + pjp.getTarget().getClass().getSimpleName()
                    + "." + pjp.getMethod().getName() + " 耗时 " + micros + "us");
        }
    }
}
