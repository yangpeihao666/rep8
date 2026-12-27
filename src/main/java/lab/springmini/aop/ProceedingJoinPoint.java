package lab.springmini.aop;

import java.lang.reflect.Method;

/**
 * 连接点：一次被拦截的方法调用。环绕通知拿到它后，
 * 调用 {@link #proceed()} 才真正往下走（下一个切面或目标方法），
 * 不调用就等于拦截掉这次调用；调用多次则相当于重试。
 * 这就是「拦截链」的本质：一串通知像洋葱一样层层包裹目标方法。
 */
public interface ProceedingJoinPoint {

    /** 执行链条的下一环，返回其结果。 */
    Object proceed() throws Throwable;

    /** 被拦截的方法（接口方法）。 */
    Method getMethod();

    /** 调用参数。 */
    Object[] getArgs();

    /** 目标对象（代理背后的真实 Bean）。 */
    Object getTarget();
}
