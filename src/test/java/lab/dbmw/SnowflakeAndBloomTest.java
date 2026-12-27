package lab.dbmw;

import static org.junit.jupiter.api.Assertions.*;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SnowflakeAndBloomTest {

    @Test
    void idsAreUniqueMonotonicAndParseable() {
        SnowflakeId gen = new SnowflakeId(7);
        long prev = -1;
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            long id = gen.nextId();
            assertTrue(seen.add(id), "ID 重复: " + id);
            assertTrue(id > prev, "单机趋势递增");
            assertEquals(7, SnowflakeId.workerOf(id));
            assertTrue(SnowflakeId.timestampOf(id) >= SnowflakeId.EPOCH);
            prev = id;
        }
    }

    @Test
    void concurrentGenerationNeverDuplicates() throws Exception {
        SnowflakeId gen = new SnowflakeId(3);
        int threads = 8, perThread = 5_000;
        Set<Long> ids = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                for (int i = 0; i < perThread; i++) ids.add(gen.nextId());
                done.countDown();
            });
        }
        assertTrue(done.await(30, TimeUnit.SECONDS), "并发发号应在30秒内完成");
        pool.shutdownNow();
        assertEquals(threads * perThread, ids.size(), "并发下不许有重复 ID");
    }

    @Test
    void largeClockRollbackThrows() {
        long base = SnowflakeId.EPOCH + 1_000_000;
        AtomicInteger calls = new AtomicInteger();
        // 第一次正常，第二次回拨 100ms（>容忍5ms）
        SnowflakeId gen = new SnowflakeId(1,
                () -> calls.incrementAndGet() == 1 ? base : base - 100, 5);
        gen.nextId();
        assertThrows(IllegalStateException.class, gen::nextId,
                "大回拨宁可抛错也不能发重复 ID");
    }

    @Test
    void smallClockRollbackWaitsAndContinues() {
        long base = SnowflakeId.EPOCH + 1_000_000;
        AtomicInteger calls = new AtomicInteger();
        // 调用序列: base, base-2(小回拨), base(等待后追上)
        SnowflakeId gen = new SnowflakeId(1, () -> {
            int c = calls.incrementAndGet();
            return c == 2 ? base - 2 : base;
        }, 5);
        long first = gen.nextId();
        long second = gen.nextId();
        assertTrue(second > first, "小回拨等待后继续发号且不重复");
        assertEquals(1, SnowflakeId.sequenceOf(second), "同一毫秒序列递增");
    }

    @Test
    void sequenceOverflowWaitsNextMillis() {
        long base = SnowflakeId.EPOCH + 2_000_000;
        AtomicInteger calls = new AtomicInteger();
        // 前 4097 次时钟调用都停在 base（4096个ID用满序列+第4097个触发溢出），之后进到 base+1
        SnowflakeId gen = new SnowflakeId(1,
                () -> calls.incrementAndGet() <= 4097 ? base : base + 1, 5);
        long last = -1;
        for (int i = 0; i < 4097; i++) last = gen.nextId();
        assertEquals(base + 1, SnowflakeId.timestampOf(last), "序列用满后等到下一毫秒");
        assertEquals(0, SnowflakeId.sequenceOf(last));
    }

    @Test
    void invalidWorkerIdRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeId(1024));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeId(-1));
    }

    @Test
    void bloomFilterNoFalseNegativesAndBoundedFalsePositives() {
        BloomFilter<String> filter = BloomFilter.create(10_000, 0.01);
        for (int i = 0; i < 10_000; i++) filter.add("order-" + i);
        for (int i = 0; i < 10_000; i++) {
            assertTrue(filter.mightContain("order-" + i), "加入过的绝不能误判不存在");
        }
        int falsePositives = 0;
        for (int i = 0; i < 10_000; i++) {
            if (filter.mightContain("not-exist-" + i)) falsePositives++;
        }
        double rate = falsePositives / 10_000.0;
        assertTrue(rate < 0.03, "目标误判率1%，实测应在其附近，实际=" + rate);
        assertTrue(filter.fillRatio() > 0.3 && filter.fillRatio() < 0.7,
                "填充率应在0.5附近，实际=" + filter.fillRatio());
    }

    @Test
    void bloomFilterOverfillRaisesFalsePositiveRate() {
        BloomFilter<Integer> filter = BloomFilter.create(100, 0.01);
        for (int i = 0; i < 100; i++) filter.add(i);
        double before = filter.estimatedFalsePositiveRate();
        for (int i = 100; i < 2_000; i++) filter.add(i); // 严重超载
        assertTrue(filter.estimatedFalsePositiveRate() > before,
                "装得越满误判率越高——容量规划要按预计量留余量");
        assertTrue(filter.fillRatio() > 0.9);
    }
}
