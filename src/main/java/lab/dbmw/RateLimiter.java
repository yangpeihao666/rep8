package lab.dbmw;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * 限流三算法。为什么限流：保护下游（数据库/第三方接口）不被突发流量打垮，
 * 本质是"用拒绝一部分请求，换系统整体可用"。
 *
 * <p>时钟可注入（LongSupplier 毫秒），测试推进假时钟即可，不用真 sleep。
 * 三个实现都 synchronized：限流计数必须原子，否则并发下会超发；
 * 生产分布式限流把计数放 Redis 用 Lua 脚本保证原子，原理一样。
 */
public interface RateLimiter {

    /** 尝试放行一个请求，放行返回 true。 */
    boolean tryAcquire();

    // ---------- 固定窗口 ----------
    /**
     * 固定窗口：每个时间窗（如每分钟）最多 limit 个，窗口按自然时间对齐。
     * 缺点是窗口边界双倍突发：59 秒来 limit 个、下一分钟 0 秒再来 limit 个，
     * 1 秒内实际通过 2*limit——下游若按 limit 做的容量规划就会被打穿。
     * 优点是实现极简（一个计数器），Redis INCR+EXPIRE 两条命令搞定。
     */
    final class FixedWindow implements RateLimiter {
        private final int limit;
        private final long windowMillis;
        private final LongSupplier clock;
        private long currentWindow = Long.MIN_VALUE;
        private int count;

        public FixedWindow(int limit, long windowMillis, LongSupplier clock) {
            this.limit = limit;
            this.windowMillis = windowMillis;
            this.clock = clock;
        }

        public FixedWindow(int limit, long windowMillis) {
            this(limit, windowMillis, System::currentTimeMillis);
        }

        @Override
        public synchronized boolean tryAcquire() {
            long window = clock.getAsLong() / windowMillis;
            if (window != currentWindow) {
                currentWindow = window;
                count = 0;
            }
            if (count >= limit) return false;
            count++;
            return true;
        }
    }

    // ---------- 滑动窗口 ----------
    /**
     * 滑动窗口（日志版）：记住每个通过请求的时间戳，判断"过去 windowMillis 内"有几个。
     * 没有边界双倍问题，任意时刻的窗口都严格 <= limit；代价是存每个时间戳，内存 O(limit)。
     * 生产常用滑动窗口计数版（把窗口切成小格子计数）折中精度与内存。
     */
    final class SlidingWindow implements RateLimiter {
        private final int limit;
        private final long windowMillis;
        private final LongSupplier clock;
        private final Deque<Long> timestamps = new ArrayDeque<>();

        public SlidingWindow(int limit, long windowMillis, LongSupplier clock) {
            this.limit = limit;
            this.windowMillis = windowMillis;
            this.clock = clock;
        }

        public SlidingWindow(int limit, long windowMillis) {
            this(limit, windowMillis, System::currentTimeMillis);
        }

        @Override
        public synchronized boolean tryAcquire() {
            long now = clock.getAsLong();
            // 滑出窗口的旧时间戳全部清掉，剩下的就是"最近一个窗口内通过数"
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= now - windowMillis) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= limit) return false;
            timestamps.addLast(now);
            return true;
        }
    }

    // ---------- 令牌桶 ----------
    /**
     * 令牌桶：以恒定速率往桶里放令牌（上限 capacity），请求拿走一个令牌才放行。
     * 和前两者最大的区别：<b>允许突发</b>——攒满的桶可以瞬间放行 capacity 个，
     * 之后按补充速率匀速放行。适合"平时低频、偶尔突发"的接口（如门店批量导入菜单）。
     * 漏桶则是严格匀速出水、不允许突发；限流选型先问一句：要不要允许突发？
     */
    final class TokenBucket implements RateLimiter {
        private final int capacity;
        private final double refillPerMillis;
        private final LongSupplier clock;
        private double tokens;
        private long lastRefillMillis;

        /** @param refillPerSecond 每秒补充的令牌数（长期平均速率） */
        public TokenBucket(int capacity, double refillPerSecond, LongSupplier clock) {
            this.capacity = capacity;
            this.refillPerMillis = refillPerSecond / 1000.0;
            this.clock = clock;
            this.tokens = capacity; // 初始满桶：上线瞬间允许一次突发，符合令牌桶语义
            this.lastRefillMillis = clock.getAsLong();
        }

        public TokenBucket(int capacity, double refillPerSecond) {
            this(capacity, refillPerSecond, System::currentTimeMillis);
        }

        @Override
        public synchronized boolean tryAcquire() {
            long now = clock.getAsLong();
            // 惰性补充：不用后台线程定时放令牌，按流逝时间一次算清（少一个线程、少竞态）
            tokens = Math.min(capacity, tokens + (now - lastRefillMillis) * refillPerMillis);
            lastRefillMillis = now;
            if (tokens < 1.0) return false;
            tokens -= 1.0;
            return true;
        }

        public synchronized double availableTokens() {
            long now = clock.getAsLong();
            return Math.min(capacity, tokens + (now - lastRefillMillis) * refillPerMillis);
        }
    }

    static void main(String[] args) {
        long[] now = {0};
        LongSupplier clock = () -> now[0];

        RateLimiter fixed = new FixedWindow(3, 1000, clock);
        System.out.println("固定窗口 limit=3/秒, t=0 连发4: "
                + fixed.tryAcquire() + "," + fixed.tryAcquire() + ","
                + fixed.tryAcquire() + "," + fixed.tryAcquire());
        now[0] = 1000;
        System.out.println("固定窗口 t=1000 新窗口: " + fixed.tryAcquire());

        now[0] = 0;
        RateLimiter sliding = new SlidingWindow(3, 1000, clock);
        sliding.tryAcquire();
        now[0] = 500; sliding.tryAcquire(); sliding.tryAcquire();
        now[0] = 900;
        System.out.println("滑动窗口 t=900（窗口内已有3）: " + sliding.tryAcquire());
        now[0] = 1001;
        System.out.println("滑动窗口 t=1001（最早一个滑出）: " + sliding.tryAcquire());

        now[0] = 0;
        TokenBucket bucket = new TokenBucket(5, 10, clock); // 桶5, 每秒补10
        int burst = 0;
        while (bucket.tryAcquire()) burst++;
        System.out.println("令牌桶 初始突发放行: " + burst);
        now[0] = 200; // 200ms 补 2 个
        System.out.println("令牌桶 200ms后可用令牌: " + bucket.availableTokens());
    }
}
