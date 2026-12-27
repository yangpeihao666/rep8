package lab.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * 反射 vs 直接调用 vs 动态代理 性能小基准。
 *
 * <p>为什么反射慢：Method.invoke 要做参数装箱/拆箱、访问权限检查、无法被 JIT 内联
 * （调用目标运行时才知道）。JDK 内部有反射膨胀（inflation）优化：同一 Method
 * 反射调用超过 15 次后会生成字节码存取器，之后快很多——所以基准必须先预热，
 * 否则测的是"第一次反射"的冷启动成本，结论会夸张。
 *
 * <p>为什么加 MethodHandle 对照：它是反射的现代替代，invokeExact 可被 JIT 内联，
 * 性能接近直接调用；框架层（Spring/MyBatis）大量反射只在启动期，
 * 运行期热点路径会缓存 Method/改用句柄——理解这点就不会对反射一味恐惧。
 *
 * <p>基准方法论（粗糙版，严谨测量请用 JMH）：预热让 JIT 编译到稳态；
 * 结果累加校验和防止死代码消除（算了不用，JIT 会把调用整个优化掉，测出 0ns 的假象）；
 * 用 nanoTime 计时。单次运行数字只看数量级对比，不当精确结论。
 */
public final class ReflectionBenchmark {

    private ReflectionBenchmark() {}

    /** 被测服务：模拟订货系统的价格计算。 */
    public interface PriceService {
        long calc(long unitPriceCents, int quantity);
    }

    public static final class DefaultPriceService implements PriceService {
        @Override
        public long calc(long unitPriceCents, int quantity) {
            return unitPriceCents * quantity;
        }
    }

    /** 基准结果：各方式总耗时(ns) 与校验和（防死代码消除 + 验证结果一致）。 */
    public record Result(long directNanos, long reflectionNanos, long proxyNanos,
                         long methodHandleNanos, long checksum, int iterations) {
        public double directNsPerOp() { return (double) directNanos / iterations; }
        public double reflectionNsPerOp() { return (double) reflectionNanos / iterations; }
        public double proxyNsPerOp() { return (double) proxyNanos / iterations; }
        public double methodHandleNsPerOp() { return (double) methodHandleNanos / iterations; }
    }

    public static Result run(int iterations) throws Throwable {
        PriceService direct = new DefaultPriceService();
        Method method = DefaultPriceService.class.getMethod("calc", long.class, int.class);
        MethodHandle handle = MethodHandles.lookup()
                .findVirtual(DefaultPriceService.class, "calc",
                        java.lang.invoke.MethodType.methodType(long.class, long.class, int.class));
        PriceService proxy = (PriceService) Proxy.newProxyInstance(
                ReflectionBenchmark.class.getClassLoader(),
                new Class<?>[]{PriceService.class},
                (p, m, a) -> m.invoke(direct, a));

        // 预热：让 JIT 把四条路径都编译到稳态，含反射膨胀生成存取器
        long warmupChecksum = 0;
        int warmup = Math.min(iterations, 50_000);
        for (int i = 0; i < warmup; i++) {
            warmupChecksum += direct.calc(199, 3);
            warmupChecksum += (Long) method.invoke(direct, 199L, 3);
            warmupChecksum += proxy.calc(199, 3);
            warmupChecksum += (long) handle.invokeExact((DefaultPriceService) direct, 199L, 3);
        }
        if (warmupChecksum == Long.MIN_VALUE) System.out.println("防优化占位");

        long checksum = 0;

        long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) checksum += direct.calc(199, 3);
        long directNanos = System.nanoTime() - t0;

        t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) checksum += (Long) method.invoke(direct, 199L, 3);
        long reflectionNanos = System.nanoTime() - t0;

        t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) checksum += proxy.calc(199, 3);
        long proxyNanos = System.nanoTime() - t0;

        DefaultPriceService impl = (DefaultPriceService) direct;
        t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) checksum += (long) handle.invokeExact(impl, 199L, 3);
        long handleNanos = System.nanoTime() - t0;

        return new Result(directNanos, reflectionNanos, proxyNanos, handleNanos, checksum, iterations);
    }

    public static void main(String[] args) throws Throwable {
        int iterations = args.length > 0 ? Integer.parseInt(args[0]) : 1_000_000;
        Result r = run(iterations);
        System.out.printf("迭代 %,d 次（已预热）校验和=%d%n", r.iterations(), r.checksum());
        System.out.printf("直接调用     : %8.2f ns/op%n", r.directNsPerOp());
        System.out.printf("MethodHandle : %8.2f ns/op%n", r.methodHandleNsPerOp());
        System.out.printf("动态代理     : %8.2f ns/op%n", r.proxyNsPerOp());
        System.out.printf("反射 invoke  : %8.2f ns/op%n", r.reflectionNsPerOp());
    }
}
