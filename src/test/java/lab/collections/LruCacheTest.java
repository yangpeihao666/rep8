package lab.collections;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 两版 LRU 跑同一套断言，验证语义一致。 */
class LruCacheTest {

    private final List<Function<Integer, LruCache<String, Integer>>> factories = List.of(
            LinkedHashMapLruCache::new,
            ManualLruCache::new
    );

    @Test
    void evictsLeastRecentlyUsed() {
        for (var factory : factories) {
            LruCache<String, Integer> cache = factory.apply(3);
            cache.put("a", 1);
            cache.put("b", 2);
            cache.put("c", 3);
            cache.put("d", 4); // 满，淘汰最久未用的 a
            assertNull(cache.get("a"));
            assertEquals(2, cache.get("b"));
            assertEquals(3, cache.size());
        }
    }

    @Test
    void getRefreshesRecency() {
        for (var factory : factories) {
            LruCache<String, Integer> cache = factory.apply(3);
            cache.put("a", 1);
            cache.put("b", 2);
            cache.put("c", 3);
            assertEquals(1, cache.get("a")); // a 被刷新，b 变成最久未用
            cache.put("d", 4);
            assertNull(cache.get("b"), "应淘汰 b 而非刚用过的 a");
            assertEquals(1, cache.get("a"));
        }
    }

    @Test
    void putExistingRefreshesAndUpdates() {
        for (var factory : factories) {
            LruCache<String, Integer> cache = factory.apply(2);
            cache.put("a", 1);
            cache.put("b", 2);
            cache.put("a", 10); // 更新 a 并刷新，b 变最久未用
            cache.put("c", 3);
            assertNull(cache.get("b"));
            assertEquals(10, cache.get("a"));
            assertEquals(2, cache.size());
        }
    }

    @Test
    void capacityOneAndInvalidCapacity() {
        for (var factory : factories) {
            LruCache<String, Integer> cache = factory.apply(1);
            cache.put("a", 1);
            cache.put("b", 2);
            assertNull(cache.get("a"));
            assertEquals(2, cache.get("b"));
            assertThrows(IllegalArgumentException.class, () -> factory.apply(0));
        }
    }
}
