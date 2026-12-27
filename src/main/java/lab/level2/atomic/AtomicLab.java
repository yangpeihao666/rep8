package lab.level2.atomic;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.StampedLock;

/**
 * CAS / Atomic 家族、LongAdder、StampedLock（L2）。
 *
 * <p>CAS（Compare And Swap）是无锁并发的基石：硬件指令保证"比较并交换"原子完成，
 * Java 里经 Unsafe/VarHandle 暴露。AtomicInteger.incrementAndGet 本质是自旋：
 * 读旧值 → CAS(旧, 旧+1) → 失败说明被人抢先，重读再试。无锁的好处是
 * 没有线程阻塞/唤醒开销、不会死锁；代价是高竞争下自旋烧 CPU。
 *
 * <p>三个经典问题：
 * <ul>
 *   <li><b>ABA</b>：值从 A 变 B 又变回 A，CAS 以为没人动过。计数器不在乎，
 *       但链表/栈的节点复用在乎。解法 AtomicStampedReference 给值配版本号。</li>
 *   <li><b>自旋开销</b>：竞争越激烈失败重试越多。LongAdder 的解法是分段：
 *       内部 Cell 数组（类似 ConcurrentHashMap 分桶思想），不同线程 CAS 不同 Cell，
 *       求和时再累加。写多读少（指标计数）快一个数量级；但 sum() 不是强一致快照，
 *       不能拿来做"余额"这类要精确读的场景。</li>
 *   <li><b>只能保证单变量原子</b>：两个 Atomic 各自原子，合起来不原子，
 *       多变量一致性仍要锁或把状态打包成一个不可变对象 CAS 整体替换。</li>
 * </ul>
 *
 * <p>StampedLock（Java 8）：在读写锁之上加"乐观读"——先不加锁读一遍，
 * 读完用 validate(stamp) 检查期间有没有写发生，没有就直接用（零锁开销），
 * 有就退化为悲观读锁重读。适合读多写极少的场景（坐标、配置快照）。
 * 坑：它不可重入、乐观读期间读到的数据可能不一致（所以必须校验后才用），
 * 且不能与 Condition 配合。ReentrantReadWriteLock 则可重入但读也要 CAS 改状态，
 * 高并发读时那个状态字本身就是热点——这正是 StampedLock 乐观读要绕开的。
 */
public class AtomicLab {

    /** 手写 CAS 自旋计数器：把 incrementAndGet 的循环摊开看。 */
    public static class CasCounter {
        private final AtomicInteger value = new AtomicInteger();
        private final AtomicInteger retries = new AtomicInteger();

        public int increment() {
            while (true) {
                int current = value.get();
                if (value.compareAndSet(current, current + 1)) {
                    return current + 1;
                }
                retries.incrementAndGet(); // CAS 失败 = 有人抢先，自旋重试
            }
        }

        public int get() {
            return value.get();
        }

        public int retries() {
            return retries.get();
        }
    }

    /**
     * ABA 演示：普通 AtomicReference 看不见 A→B→A 的往返，
     * AtomicStampedReference 用版本号识破。返回 [普通CAS是否成功, 带戳CAS是否成功]。
     */
    public static boolean[] abaDemo() {
        AtomicReference<String> plain = new AtomicReference<>("A");
        plain.compareAndSet("A", "B");
        plain.compareAndSet("B", "A"); // 值绕了一圈回到 A
        boolean plainCas = plain.compareAndSet("A", "C"); // 成功——它不知道中间发生过什么

        AtomicStampedReference<String> stamped = new AtomicStampedReference<>("A", 0);
        stamped.compareAndSet("A", "B", 0, 1);
        stamped.compareAndSet("B", "A", 1, 2); // 值回 A，但版本号已是 2
        boolean stampedCas = stamped.compareAndSet("A", "C", 0, 1); // 失败——戳对不上
        return new boolean[]{plainCas, stampedCas};
    }

    /** 高竞争计数对照：AtomicLong 全员抢一个变量 vs LongAdder 分段。返回 [两者最终值, 耗时ms]。 */
    public static long[][] adderVsAtomic(int threads, int perThread) throws InterruptedException {
        AtomicLong atomic = new AtomicLong();
        long atomicMs = runConcurrent(threads, () -> {
            for (int i = 0; i < perThread; i++) atomic.incrementAndGet();
        });

        LongAdder adder = new LongAdder();
        long adderMs = runConcurrent(threads, () -> {
            for (int i = 0; i < perThread; i++) adder.increment();
        });
        return new long[][]{{atomic.get(), atomicMs}, {adder.sum(), adderMs}};
    }

    private static long runConcurrent(int threads, Runnable task) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    task.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        long t0 = System.nanoTime();
        start.countDown();
        done.await();
        pool.shutdown();
        return (System.nanoTime() - t0) / 1_000_000;
    }

    /**
     * StampedLock 乐观读演示：二维坐标点，读多写少。
     * distanceFromOrigin 先乐观读，validate 失败才退化悲观读锁。
     */
    public static class StampedPoint {
        private final StampedLock lock = new StampedLock();
        private double x, y;
        private final AtomicInteger optimisticHits = new AtomicInteger();
        private final AtomicInteger fallbacks = new AtomicInteger();

        public void move(double newX, double newY) {
            long stamp = lock.writeLock();
            try {
                x = newX;
                y = newY;
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        public double distanceFromOrigin() {
            long stamp = lock.tryOptimisticRead(); // 不加锁，只拿一个版本号
            double currentX = x;
            double currentY = y;
            if (!lock.validate(stamp)) {
                // 读的期间有人写过，刚才读到的一对 (x,y) 可能不一致，悲观重读
                fallbacks.incrementAndGet();
                stamp = lock.readLock();
                try {
                    currentX = x;
                    currentY = y;
                } finally {
                    lock.unlockRead(stamp);
                }
            } else {
                optimisticHits.incrementAndGet();
            }
            return Math.hypot(currentX, currentY);
        }

        public int optimisticHits() {
            return optimisticHits.get();
        }

        public int fallbacks() {
            return fallbacks.get();
        }
    }

    public static void main(String[] args) throws Exception {
        boolean[] aba = abaDemo();
        System.out.println("ABA: 普通CAS被骗=" + aba[0] + "，带戳CAS被骗=" + aba[1]);
        long[][] r = adderVsAtomic(8, 200_000);
        System.out.printf("AtomicLong=%d (%dms)  LongAdder=%d (%dms)%n", r[0][0], r[0][1], r[1][0], r[1][1]);
        StampedPoint p = new StampedPoint();
        p.move(3, 4);
        System.out.println("乐观读距离=" + p.distanceFromOrigin() + "（3-4-5），乐观命中=" + p.optimisticHits());
    }
}
