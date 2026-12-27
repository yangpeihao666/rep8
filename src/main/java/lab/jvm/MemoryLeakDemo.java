package lab.jvm;

import java.util.ArrayList;
import java.util.List;

/**
 * 内存泄漏 / OOM 演示。默认不跑，必须显式传参才泄漏：
 * <pre>
 *   java -Xmx64m lab.jvm.MemoryLeakDemo            # 只打印说明，不分配
 *   java -Xmx64m lab.jvm.MemoryLeakDemo --leak     # 真泄漏直至 OutOfMemoryError
 * </pre>
 *
 * <p>Java 有 GC 为什么还会泄漏：GC 只能回收"不可达"对象。静态集合是 GC Root，
 * 往里塞东西又永不删除，对象永远可达——这叫逻辑泄漏，GC 无能为力。
 * 常见形态：静态 Map 当缓存无上限、监听器注册不注销、ThreadLocal 不 remove
 * （线程池线程长寿，值就一直挂着）、连接/流不关闭。
 *
 * <p>排查路径：jmap -histo 看哪类对象最多 → dump 堆用 MAT 看 GC Root 引用链
 * → 找到"谁还抓着它不放"。开启 -XX:+HeapDumpOnOutOfMemoryError 可在 OOM 时自动留现场。
 */
public final class MemoryLeakDemo {

    private MemoryLeakDemo() {}

    /** 泄漏源头：静态集合，生命周期 = 整个 JVM，只进不出。 */
    private static final List<byte[]> LEAK = new ArrayList<>();

    /** 往静态集合塞一块内存（演示/测试用小块，测试后须 clear）。 */
    public static synchronized void leakOne(int bytes) {
        LEAK.add(new byte[bytes]);
    }

    public static synchronized int leakedChunks() {
        return LEAK.size();
    }

    public static synchronized long leakedBytes() {
        long total = 0;
        for (byte[] chunk : LEAK) total += chunk.length;
        return total;
    }

    /** 清理（真实泄漏代码恰恰缺这一步；这里提供是为了测试不污染进程）。 */
    public static synchronized void clear() {
        LEAK.clear();
    }

    public static void main(String[] args) {
        boolean leak = args.length > 0 && "--leak".equals(args[0]);
        if (!leak) {
            System.out.println("内存泄漏演示默认关闭。加 --leak 参数并配合 -Xmx64m 才会真的泄漏到 OOM。");
            System.out.println("原理：静态集合是 GC Root，只进不出时对象永远可达，GC 回收不了。");
            return;
        }
        System.out.println("开始泄漏：每块 1MB 塞入静态集合，直到 OutOfMemoryError...");
        int chunk = 1024 * 1024;
        try {
            while (true) {
                leakOne(chunk);
                if (leakedChunks() % 10 == 0) {
                    System.out.println("已泄漏 " + leakedBytes() / chunk + " MB");
                }
            }
        } catch (OutOfMemoryError e) {
            System.out.println("OOM！共泄漏约 " + leakedBytes() / chunk + " MB 后堆耗尽: " + e.getMessage());
        }
    }
}
