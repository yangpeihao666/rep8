package lab.dbmw;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 缓存淘汰策略模拟：LRU / LFU / 随机 + TTL 过期。
 *
 * <p>为什么要淘汰：缓存容量有限，必须在"留谁"上做取舍，三种策略是三种假设——
 * LRU 假设"最近用过的还会用"（时间局部性），LFU 假设"用得多的还会用"（频率），
 * 随机什么都不假设（实现最简单，Redis 的 allkeys-random 就是它，命中率意外地不差）。
 *
 * <p>TTL 过期为什么要两种清理：惰性删除（访问时才查过期）省 CPU 但过期 key 占着内存；
 * 定期清理（后台线程扫）费一点 CPU 但内存及时回收。Redis 两者都做（惰性 + 定期抽样），
 * 本演示同理：get 时惰性删，purgeExpired() 供定期任务调用。
 *
 * <p>时钟可注入（LongSupplier），测试才能不 sleep 就推进时间。
 */
public final class CacheEviction {

    private CacheEviction() {}

    public interface Cache<K, V> {
        V get(K key);
        void put(K key, V value);
        int size();
        long evictions();
    }

    // ---------- LRU ----------
    /**
     * LRU：LinkedHashMap(accessOrder=true) 每次 get/put 把节点挪到尾部，
     * 队头就是最久未用的。为什么不用手写双向链表+HashMap：JDK 的 LinkedHashMap
     * 就是这个结构；面试要能讲清"HashMap 定位 O(1) + 链表维护顺序 O(1)"即可。
     */
    public static final class LruCache<K, V> implements Cache<K, V> {
        private final int capacity;
        private long evictions;
        private final LinkedHashMap<K, V> map;

        public LruCache(int capacity) {
            this.capacity = capacity;
            this.map = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                    boolean evict = size() > LruCache.this.capacity;
                    if (evict) evictions++;
                    return evict;
                }
            };
        }

        @Override public synchronized V get(K key) { return map.get(key); }
        @Override public synchronized void put(K key, V value) { map.put(key, value); }
        @Override public synchronized int size() { return map.size(); }
        @Override public synchronized long evictions() { return evictions; }
        public synchronized boolean contains(K key) { return map.containsKey(key); }
    }

    // ---------- LFU ----------
    /**
     * LFU：淘汰访问次数最少的；次数相同淘汰最久没动的（避免新 key 刚进来就被踢）。
     * 这里淘汰时线性扫描找最小频率 O(n)——演示够用；生产实现（Redis LFU 是近似计数器，
     * Caffeine 用 TinyLFU 草图）都不会精确维护，因为精确 LFU 的维护成本比收益大。
     * LFU 的坑：曾经热门、现在冷了的 key 频率降不下来（"缓存污染"），所以要做频率衰减。
     */
    public static final class LfuCache<K, V> implements Cache<K, V> {
        private final int capacity;
        private long evictions;
        private final LinkedHashMap<K, V> values = new LinkedHashMap<>(16, 0.75f, true);
        private final Map<K, Integer> freq = new HashMap<>();

        public LfuCache(int capacity) { this.capacity = capacity; }

        @Override public synchronized V get(K key) {
            V v = values.get(key);
            if (v != null) freq.merge(key, 1, Integer::sum);
            return v;
        }

        @Override public synchronized void put(K key, V value) {
            if (!values.containsKey(key) && values.size() >= capacity) {
                evictOne();
            }
            values.put(key, value);
            freq.merge(key, 1, Integer::sum);
        }

        private void evictOne() {
            K victim = null;
            int minFreq = Integer.MAX_VALUE;
            // values 按访问顺序迭代（队头最久未用），同频时先遇到的就是最久未用的
            for (K k : values.keySet()) {
                int f = freq.getOrDefault(k, 0);
                if (f < minFreq) {
                    minFreq = f;
                    victim = k;
                }
            }
            if (victim != null) {
                values.remove(victim);
                freq.remove(victim);
                evictions++;
            }
        }

        @Override public synchronized int size() { return values.size(); }
        @Override public synchronized long evictions() { return evictions; }
        public synchronized boolean contains(K key) { return values.containsKey(key); }
    }

    // ---------- 随机淘汰 ----------
    /** 随机淘汰：不维护任何顺序信息，put 满时随机踢一个。Random 可注入种子保证测试确定。 */
    public static final class RandomCache<K, V> implements Cache<K, V> {
        private final int capacity;
        private final Random random;
        private long evictions;
        private final Map<K, V> map = new HashMap<>();

        public RandomCache(int capacity, Random random) {
            this.capacity = capacity;
            this.random = random;
        }

        @Override public synchronized V get(K key) { return map.get(key); }

        @Override public synchronized void put(K key, V value) {
            if (!map.containsKey(key) && map.size() >= capacity) {
                List<K> keys = new ArrayList<>(map.keySet());
                map.remove(keys.get(random.nextInt(keys.size())));
                evictions++;
            }
            map.put(key, value);
        }

        @Override public synchronized int size() { return map.size(); }
        @Override public synchronized long evictions() { return evictions; }
        public synchronized boolean contains(K key) { return map.containsKey(key); }
    }

    // ---------- TTL ----------
    /**
     * 带 TTL 的缓存：惰性删除 + 定期清理。
     * 惰性：get 时发现过期就删并当未命中——保证读不到过期数据（正确性靠它）。
     * 定期：purgeExpired() 全量扫一遍删过期（内存回收靠它），可挂到定时线程上。
     */
    public static final class TtlCache<K, V> {
        private record Entry<V>(V value, long expireAtMillis) {}
        private final Map<K, Entry<V>> map = new HashMap<>();
        private final LongSupplier clockMillis;

        public TtlCache(LongSupplier clockMillis) {
            this.clockMillis = clockMillis;
        }

        public TtlCache() {
            this(System::currentTimeMillis);
        }

        public synchronized void put(K key, V value, long ttlMillis) {
            map.put(key, new Entry<>(value, clockMillis.getAsLong() + ttlMillis));
        }

        /** 惰性删除：过期即删、返回 null。 */
        public synchronized V get(K key) {
            Entry<V> e = map.get(key);
            if (e == null) return null;
            if (clockMillis.getAsLong() >= e.expireAtMillis()) {
                map.remove(key);
                return null;
            }
            return e.value();
        }

        /** 定期清理一轮：删除全部过期 key，返回删除数。生产上由定时线程周期调用。 */
        public synchronized int purgeExpired() {
            long now = clockMillis.getAsLong();
            int before = map.size();
            map.entrySet().removeIf(e -> now >= e.getValue().expireAtMillis());
            return before - map.size();
        }

        /**
         * 启动后台定期清理（守护线程，不阻止 JVM 退出）。返回的句柄 close() 即停。
         * 为什么用守护线程：清理线程不该成为进程退不出的理由。
         */
        public AutoCloseable startPeriodicCleanup(long periodMillis) {
            ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ttl-purge");
                t.setDaemon(true);
                return t;
            });
            exec.scheduleAtFixedRate(this::purgeExpired, periodMillis, periodMillis, TimeUnit.MILLISECONDS);
            return exec::shutdownNow;
        }

        public synchronized int size() { return map.size(); }
    }

    public static void main(String[] args) {
        LruCache<String, Integer> lru = new LruCache<>(3);
        lru.put("a", 1); lru.put("b", 2); lru.put("c", 3);
        lru.get("a");           // a 变最新，b 成最久未用
        lru.put("d", 4);        // 淘汰 b
        System.out.println("LRU 容量3, 访问a后放入d: b在? " + lru.contains("b")
                + " a在? " + lru.contains("a") + " 淘汰数=" + lru.evictions());

        LfuCache<String, Integer> lfu = new LfuCache<>(3);
        lfu.put("a", 1); lfu.put("b", 2); lfu.put("c", 3);
        lfu.get("a"); lfu.get("a"); lfu.get("b"); // 频率 a>b>c
        lfu.put("d", 4);                          // 淘汰频率最低的 c
        System.out.println("LFU 容量3, 频率a>b>c后放入d: c在? " + lfu.contains("c")
                + " a在? " + lfu.contains("a"));

        long[] now = {0};
        TtlCache<String, String> ttl = new TtlCache<>(() -> now[0]);
        ttl.put("session", "token", 1000);
        now[0] = 500;
        System.out.println("TTL t=500 get=" + ttl.get("session"));
        now[0] = 1500;
        System.out.println("TTL t=1500 get=" + ttl.get("session") + "（惰性删除） size=" + ttl.size());
    }
}
