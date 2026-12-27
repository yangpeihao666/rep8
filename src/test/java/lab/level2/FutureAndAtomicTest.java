package lab.level2;

import lab.level2.atomic.AtomicLab;
import lab.level2.future.FutureOrchestration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

/** CompletableFuture 编排 + CAS/Atomic/LongAdder/StampedLock。 */
class FutureAndAtomicTest {

    @Test
    void 串行依赖与并行汇合() {
        ExecutorService pool = FutureOrchestration.newBusinessPool();
        try {
            FutureOrchestration orch = new FutureOrchestration(pool);
            assertEquals(85, orch.serialPrice("VIP-001", 100).join()); // 3级 → 15% off
            assertEquals(95, orch.serialPrice("NORMAL", 100).join());
            String joined = orch.parallelCheck(List.of(() -> "库存", () -> "价格", () -> "券")).join();
            assertEquals("库存 | 价格 | 券", joined);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 任一完成竞速() {
        ExecutorService pool = FutureOrchestration.newBusinessPool();
        try {
            FutureOrchestration orch = new FutureOrchestration(pool);
            CountDownLatch never = new CountDownLatch(1);
            Object winner = orch.fastestQuote(List.of(
                    () -> {
                        try { never.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { }
                        return "慢渠道";
                    },
                    () -> "快渠道")).join();
            assertEquals("快渠道", winner);
            never.countDown();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 异常三件套语义不同() {
        ExecutorService pool = FutureOrchestration.newBusinessPool();
        try {
            List<String> r = new FutureOrchestration(pool).exceptionTrio();
            assertEquals("兜底:默认库存", r.get(0));
            assertTrue(r.get(1).startsWith("handle兜底:"));
            assertTrue(r.get(2).contains("不兜底"), r.get(2));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 超时两种结局() {
        ExecutorService pool = FutureOrchestration.newBusinessPool();
        try {
            FutureOrchestration orch = new FutureOrchestration(pool);
            CompletableFuture<String> timedOut = orch.withTimeout(() -> {
                sleepQuiet(1000);
                return "慢";
            }, 50);
            Exception e = assertThrows(Exception.class, timedOut::join);
            assertTrue(hasCause(e, TimeoutException.class), String.valueOf(e));
            assertEquals("默认推荐", orch.withTimeoutDefault(() -> {
                sleepQuiet(1000);
                return "慢";
            }, 50, "默认推荐").join());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void CAS计数器并发不丢() throws Exception {
        AtomicLab.CasCounter counter = new AtomicLab.CasCounter();
        int threads = 8, per = 50_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                for (int j = 0; j < per; j++) counter.increment();
                done.countDown();
            });
        }
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(threads * per, counter.get());
    }

    @Test
    void ABA普通CAS被骗带戳识破() {
        boolean[] r = AtomicLab.abaDemo();
        assertTrue(r[0], "普通 AtomicReference 看不见 A→B→A");
        assertFalse(r[1], "AtomicStampedReference 靠版本号识破");
    }

    @Test
    void LongAdder与AtomicLong结果一致() throws Exception {
        long[][] r = AtomicLab.adderVsAtomic(8, 100_000);
        assertEquals(800_000, r[0][0]);
        assertEquals(800_000, r[1][0]);
        // 只断言结果正确，不断言谁快（CI 机器噪声大）；原理见讲义
    }

    @Test
    void StampedLock乐观读() throws Exception {
        AtomicLab.StampedPoint p = new AtomicLab.StampedPoint();
        p.move(3, 4);
        assertEquals(5.0, p.distanceFromOrigin(), 1e-9);
        assertTrue(p.optimisticHits() >= 1);
        // 并发读写下读到的一对坐标必须一致：距离只能是两个合法状态之一
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch done = new CountDownLatch(2);
        pool.submit(() -> {
            for (int i = 0; i < 20_000; i++) p.move(i % 2 == 0 ? 3 : 6, i % 2 == 0 ? 4 : 8);
            done.countDown();
        });
        pool.submit(() -> {
            for (int i = 0; i < 20_000; i++) {
                double d = p.distanceFromOrigin();
                assertTrue(Math.abs(d - 5.0) < 1e-9 || Math.abs(d - 10.0) < 1e-9,
                        "读到不一致的坐标对，距离=" + d);
            }
            done.countDown();
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();
    }

    private static boolean hasCause(Throwable t, Class<?> type) {
        while (t != null) {
            if (type.isInstance(t)) return true;
            t = t.getCause();
        }
        return false;
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
