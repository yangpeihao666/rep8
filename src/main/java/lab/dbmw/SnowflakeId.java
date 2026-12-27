package lab.dbmw;

import java.util.function.LongSupplier;

/**
 * 雪花算法 ID（Twitter Snowflake）：64 位 = 1 符号位(0) + 41 时间戳 + 10 机器号 + 12 序列号。
 *
 * <p>为什么不用数据库自增：分库分表后各库自增会撞；UUID 无序，作主键插入 B+ 树会
 * 到处分裂、页利用率低。雪花 ID 趋势递增（时间在高位），对索引友好，且本地生成无网络开销。
 * 41 位毫秒约 69 年（从自定义纪元起），12 位序列 = 同一毫秒同机器最多 4096 个。
 *
 * <p>时钟回拨是雪花最大的坑（NTP 校时、虚拟机漂移都会让系统时钟往回跳）：
 * 回拨后可能生成与之前相同的时间戳+序列 → 重复 ID。本实现策略：
 * 小回拨（<= toleranceMillis，默认 5ms）等时钟追上来再发；
 * 大回拨直接抛错——宁可报错也不能悄悄发重复 ID（重复主键是数据事故，报错只是可用性事故）。
 */
public class SnowflakeId {

    /** 自定义纪元 2024-01-01T00:00:00Z，41 位从这里算能用到 2093 年。 */
    public static final long EPOCH = 1704067200000L;
    private static final int WORKER_BITS = 10;
    private static final int SEQUENCE_BITS = 12;
    private static final long MAX_WORKER = (1L << WORKER_BITS) - 1;     // 1023
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1; // 4095

    private final long workerId;
    private final LongSupplier clockMillis;
    private final long toleranceMillis;
    private long lastTimestamp = -1;
    private long sequence = 0;

    public SnowflakeId(long workerId) {
        this(workerId, System::currentTimeMillis, 5);
    }

    /** 时钟与容忍度可注入：测试用假时钟模拟回拨，不用真改系统时间。 */
    public SnowflakeId(long workerId, LongSupplier clockMillis, long toleranceMillis) {
        if (workerId < 0 || workerId > MAX_WORKER) {
            throw new IllegalArgumentException("workerId 必须在 0.." + MAX_WORKER + "（10 位）");
        }
        this.workerId = workerId;
        this.clockMillis = clockMillis;
        this.toleranceMillis = toleranceMillis;
    }

    /**
     * 生成下一个 ID。synchronized 保证同进程并发不重复：
     * 序列号的读-改-写必须原子；单机每毫秒上限 4096 个，锁的开销远小于这个吞吐需求，
     * 所以这里用最简单的同步而不是 CAS 循环（可读性优先，够用）。
     */
    public synchronized long nextId() {
        long now = clockMillis.getAsLong();
        if (now < lastTimestamp) {
            long back = lastTimestamp - now;
            if (back > toleranceMillis) {
                throw new IllegalStateException(
                        "时钟回拨 " + back + "ms 超过容忍 " + toleranceMillis + "ms，拒绝发号防重复");
            }
            // 小回拨：等时钟追上 lastTimestamp 再继续，序列号逻辑不变
            now = waitUntil(lastTimestamp);
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                // 本毫秒 4096 个用完了，只能等下一毫秒——这是雪花的硬上限
                now = waitUntil(lastTimestamp + 1);
            }
        } else {
            sequence = 0;
        }
        lastTimestamp = now;
        return ((now - EPOCH) << (WORKER_BITS + SEQUENCE_BITS))
                | (workerId << SEQUENCE_BITS)
                | sequence;
    }

    private long waitUntil(long targetMillis) {
        long now = clockMillis.getAsLong();
        while (now < targetMillis) {
            try {
                Thread.sleep(Math.min(targetMillis - now, 2));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待时钟追赶被中断", e);
            }
            now = clockMillis.getAsLong();
        }
        return now;
    }

    // ---------- 反解（排查问题时从 ID 看出何时、哪台机器发的） ----------
    public static long timestampOf(long id) {
        return (id >>> (WORKER_BITS + SEQUENCE_BITS)) + EPOCH;
    }

    public static long workerOf(long id) {
        return (id >>> SEQUENCE_BITS) & MAX_WORKER;
    }

    public static long sequenceOf(long id) {
        return id & MAX_SEQUENCE;
    }

    public static void main(String[] args) {
        SnowflakeId gen = new SnowflakeId(7);
        for (int i = 0; i < 5; i++) {
            long id = gen.nextId();
            System.out.println(id + " -> 时间戳=" + timestampOf(id)
                    + " 机器=" + workerOf(id) + " 序列=" + sequenceOf(id));
        }
    }
}
