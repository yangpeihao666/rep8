package lab.dbmw;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Random;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

class CacheAndRateLimiterTest {

    @Test
    void lruEvictsLeastRecentlyUsed() {
        CacheEviction.LruCache<String, Integer> cache = new CacheEviction.LruCache<>(3);
        cache.put("a", 1); cache.put("b", 2); cache.put("c", 3);
        cache.get("a");            // a 刷新，b 变最久未用
        cache.put("d", 4);         // 应淘汰 b
        assertFalse(cache.contains("b"));
        assertTrue(cache.contains("a"));
        assertEquals(3, cache.size());
        assertEquals(1, cache.evictions());
    }

    @Test
    void lfuEvictsLeastFrequentlyUsed() {
        CacheEviction.LfuCache<String, Integer> cache = new CacheEviction.LfuCache<>(3);
        cache.put("a", 1); cache.put("b", 2); cache.put("c", 3);
        cache.get("a"); cache.get("a"); cache.get("b"); // 频率 a>b>c
        cache.put("d", 4);                              // 应淘汰 c
        assertFalse(cache.contains("c"));
        assertTrue(cache.contains("a"));
        assertTrue(cache.contains("b"));
    }

    @Test
    void randomCacheRespectsCapacity() {
        CacheEviction.RandomCache<Integer, Integer> cache =
                new CacheEviction.RandomCache<>(5, new Random(42));
        for (int i = 0; i < 20; i++) cache.put(i, i);
        assertEquals(5, cache.size());
        assertEquals(15, cache.evictions());
    }

    @Test
    void ttlLazyDeleteAndPeriodicPurge() throws Exception {
        long[] now = {0};
        CacheEviction.TtlCache<String, String> cache = new CacheEviction.TtlCache<>(() -> now[0]);
        cache.put("session", "token", 1000);
        cache.put("menu", "v1", 500);
        now[0] = 600;
        assertEquals("token", cache.get("session"));
        assertNull(cache.get("menu"), "过期后惰性删除，读不到");
        assertEquals(1, cache.size(), "惰性删除已移除 menu");

        cache.put("a", "1", 100);
        cache.put("b", "2", 100);
        now[0] = 2000; // 全部过期，但没人访问 a/b/session
        assertEquals(3, cache.size(), "未访问的过期 key 还占着内存");
        assertEquals(3, cache.purgeExpired(), "定期清理一轮删光过期 key");
        assertEquals(0, cache.size());

        try (AutoCloseable ignored = cache.startPeriodicCleanup(10_000)) {
            assertNotNull(ignored); // 能启动能关即可，不测时序避免 flaky
        }
    }

    @Test
    void fixedWindowResetsEachWindow() {
        long[] now = {0};
        LongSupplier clock = () -> now[0];
        RateLimiter limiter = new RateLimiter.FixedWindow(3, 1000, clock);
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire(), "窗口内第4个被拒");
        now[0] = 999;
        assertFalse(limiter.tryAcquire());
        now[0] = 1000;
        assertTrue(limiter.tryAcquire(), "新窗口计数清零");
    }

    @Test
    void slidingWindowHasNoBoundaryBurst() {
        long[] now = {0};
        LongSupplier clock = () -> now[0];
        RateLimiter limiter = new RateLimiter.SlidingWindow(3, 1000, clock);
        assertTrue(limiter.tryAcquire());          // t=0
        now[0] = 900;
        assertTrue(limiter.tryAcquire());          // t=900
        assertTrue(limiter.tryAcquire());          // t=900
        now[0] = 1001;                              // 固定窗口此时已清零，滑动窗口只滑出 t=0 一个
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire(), "过去1000ms内仍有3个，不能再放");
        now[0] = 1901;                              // t=900 的两个滑出
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
    }

    @Test
    void tokenBucketAllowsBurstThenRefills() {
        long[] now = {0};
        LongSupplier clock = () -> now[0];
        RateLimiter.TokenBucket bucket = new RateLimiter.TokenBucket(5, 10, clock); // 桶5, 10个/秒
        for (int i = 0; i < 5; i++) {
            assertTrue(bucket.tryAcquire(), "满桶允许突发");
        }
        assertFalse(bucket.tryAcquire(), "桶空后拒绝");
        now[0] = 200; // 200ms 补 2 个
        assertEquals(2.0, bucket.availableTokens(), 0.001);
        assertTrue(bucket.tryAcquire());
        assertTrue(bucket.tryAcquire());
        assertFalse(bucket.tryAcquire());
        now[0] = 100_000; // 长时间空闲令牌封顶容量，不无限攒
        assertEquals(5.0, bucket.availableTokens(), 0.001);
    }
}
