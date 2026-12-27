package lab.springmini.aop;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import lab.springmini.annotation.Aspect;
import lab.springmini.annotation.Transactional;
import lab.springmini.tx.TxManager;

/**
 * 迷你 AOP 代理工厂，基于 JDK 动态代理。
 * <p>
 * 为什么用 JDK 动态代理：它能在运行期生成一个实现指定接口的代理类，
 * 所有方法调用都先进 InvocationHandler，我们就能在里面织入切面逻辑。
 * 代价是目标类必须有接口——这也是 Spring 在无接口时改用 CGLIB
 * （生成目标类的子类）的原因。本实验室只做 JDK 代理这一条路。
 * <p>
 * 声明式事务也在这里接入：目标方法带 @Transactional 时，
 * 整个拦截链被包进 TxManager.execute(...)，相当于一个最外层的事务切面。
 */
public class AopProxyFactory {

    private final List<AspectAdvice> advices;
    private final TxManager txManager;

    public AopProxyFactory(List<AspectAdvice> advices, TxManager txManager) {
        // 顺序在收集时就排好：order 小的在外层。每次调用再排是浪费。
        this.advices = advices.stream()
                .sorted(Comparator.comparingInt(AspectAdvice::order))
                .toList();
        this.txManager = txManager;
    }

    /**
     * 需要代理就返回代理，否则原样返回。
     * 判断标准：有切面切点匹配它的某个方法，或它有 @Transactional 方法。
     */
    public Object wrapIfNeeded(Object bean) {
        Class<?> beanClass = bean.getClass();
        if (beanClass.isAnnotationPresent(Aspect.class)) {
            return bean; // 切面自己不被织入，否则日志切面会给自己打日志，无限套娃
        }
        Class<?>[] interfaces = allInterfaces(beanClass);
        boolean matched = advices.stream().anyMatch(a -> matchesAnyMethod(a, beanClass, interfaces))
                || hasTransactionalMethod(beanClass);
        if (!matched) {
            return bean;
        }
        if (interfaces.length == 0) {
            // JDK 代理的硬限制：没接口就没法代理。真实 Spring 此时切换 CGLIB 子类代理。
            System.out.println("[AOP] 警告：" + beanClass.getSimpleName()
                    + " 没有接口，JDK 动态代理无法织入（真实 Spring 会改用 CGLIB）");
            return bean;
        }
        return Proxy.newProxyInstance(beanClass.getClassLoader(), interfaces,
                new InterceptingHandler(bean, interfaces));
    }

    /** 切点「类名模式.方法名模式」是否匹配该 Bean 的任一接口方法。 */
    private boolean matchesAnyMethod(AspectAdvice advice, Class<?> beanClass, Class<?>[] interfaces) {
        for (Class<?> iface : interfaces) {
            for (Method m : iface.getMethods()) {
                if (matches(advice.pointcut(), beanClass, interfaces, m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean matches(String pointcut, Class<?> beanClass, Class<?>[] interfaces, Method method) {
        int dot = pointcut.lastIndexOf('.');
        if (dot < 0) {
            throw new IllegalArgumentException("切点格式应为 类名模式.方法名模式，实际：" + pointcut);
        }
        String classPattern = pointcut.substring(0, dot);
        String methodPattern = pointcut.substring(dot + 1);
        if (!globMatches(methodPattern, method.getName())) {
            return false;
        }
        // 类名模式既可匹配实现类名，也可匹配它实现的接口名：
        // 写 "*Service.*" 时，OrderServiceImpl（接口 OrderService）也应该命中。
        if (globMatches(classPattern, beanClass.getSimpleName())) {
            return true;
        }
        for (Class<?> iface : interfaces) {
            if (globMatches(classPattern, iface.getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    /** 简易 glob：只有 * 通配，其余字符按字面匹配（逐字转义，避免 * 被 quote 吞掉）。 */
    private boolean globMatches(String pattern, String text) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            regex.append(c == '*' ? ".*" : Pattern.quote(String.valueOf(c)));
        }
        return text.matches(regex.toString());
    }

    private boolean hasTransactionalMethod(Class<?> beanClass) {
        for (Method m : beanClass.getMethods()) {
            if (m.isAnnotationPresent(Transactional.class)) {
                return true;
            }
        }
        return false;
    }

    /** 收集类实现的所有接口（含父类、接口继承），去重保序。 */
    static Class<?>[] allInterfaces(Class<?> clazz) {
        Set<Class<?>> result = new LinkedHashSet<>();
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Class<?> iface : c.getInterfaces()) {
                collectInterface(iface, result);
            }
        }
        return result.toArray(new Class<?>[0]);
    }

    private static void collectInterface(Class<?> iface, Set<Class<?>> out) {
        if (out.add(iface)) {
            for (Class<?> parent : iface.getInterfaces()) {
                collectInterface(parent, out);
            }
        }
    }

    /**
     * 拦截处理器：每次方法调用进来，先算出匹配的通知链，
     * 再用递归的 proceed() 一层层往下走，最后落到目标方法。
     */
    private class InterceptingHandler implements InvocationHandler {
        private final Object target;
        private final Class<?>[] interfaces;

        InterceptingHandler(Object target, Class<?>[] interfaces) {
            this.target = target;
            this.interfaces = interfaces;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object[] safeArgs = args == null ? new Object[0] : args;
            if (method.getDeclaringClass() == Object.class) {
                // toString/hashCode/equals 不进切面，否则打日志时又触发日志
                return method.invoke(target, safeArgs);
            }
            List<AspectAdvice> chain = advices.stream()
                    .filter(a -> matches(a.pointcut(), target.getClass(), interfaces, method))
                    .toList();
            Transactional tx = findTransactional(method);
            if (tx != null) {
                // 事务包住整个拦截链（最外层）：切面里抛的异常同样触发回滚
                try {
                    return txManager.execute(tx.propagation(), () -> {
                        try {
                            return invokeChain(chain, 0, method, safeArgs);
                        } catch (RuntimeException | Error e) {
                            throw e;
                        } catch (Throwable e) {
                            throw new IllegalStateException("目标方法抛出受检异常", e);
                        }
                    });
                } catch (IllegalStateException e) {
                    if (e.getCause() != null && !(e.getCause() instanceof RuntimeException)) {
                        throw e.getCause(); // 还原受检异常，别让调用方看到包装层
                    }
                    throw e;
                }
            }
            return invokeChain(chain, 0, method, safeArgs);
        }

        /** 递归推进拦截链：第 index 个通知的 proceed() 就是调用第 index+1 环。 */
        private Object invokeChain(List<AspectAdvice> chain, int index, Method method, Object[] args)
                throws Throwable {
            if (index == chain.size()) {
                return invokeTarget(method, args);
            }
            AspectAdvice advice = chain.get(index);
            ProceedingJoinPoint pjp = new ProceedingJoinPoint() {
                @Override
                public Object proceed() throws Throwable {
                    return invokeChain(chain, index + 1, method, args);
                }

                @Override
                public Method getMethod() {
                    return method;
                }

                @Override
                public Object[] getArgs() {
                    return args;
                }

                @Override
                public Object getTarget() {
                    return target;
                }
            };
            try {
                advice.method().setAccessible(true);
                return advice.method().invoke(advice.aspect(), pjp);
            } catch (InvocationTargetException e) {
                throw e.getTargetException();
            }
        }

        private Object invokeTarget(Method method, Object[] args) throws Throwable {
            try {
                method.setAccessible(true);
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                // 反射调用会把目标异常包一层，必须拆开，
                // 否则调用方 catch 不到业务异常，事务回滚判断也会失真
                throw e.getTargetException();
            }
        }

        /** @Transactional 一般标在实现方法上，也允许标在接口方法上。 */
        private Transactional findTransactional(Method interfaceMethod) {
            try {
                Method impl = target.getClass()
                        .getMethod(interfaceMethod.getName(), interfaceMethod.getParameterTypes());
                Transactional tx = impl.getAnnotation(Transactional.class);
                if (tx != null) {
                    return tx;
                }
            } catch (NoSuchMethodException ignored) {
                // 找不到实现方法就退回看接口上的注解
            }
            return interfaceMethod.getAnnotation(Transactional.class);
        }
    }
}
