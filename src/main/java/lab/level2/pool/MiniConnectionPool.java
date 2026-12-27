package lab.level2.pool;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 连接池迷你版（L2）：HikariCP 的骨架。为什么要池化？建一条 DB 连接要
 * TCP 握手 + 认证 + 会话初始化，毫秒到几十毫秒级；请求本身可能只要 1ms。
 * 池子就是"预建好、借了还"：close() 不真关，而是归还——这是连接池最核心的
 * 一层包装（真实实现靠动态代理拦截 Connection.close）。
 *
 * <p>五个必备机制（本类全部实现并单测）：
 * <ol>
 *   <li><b>借还</b>：空闲队列 + 活跃登记；归还时唤醒等待者。</li>
 *   <li><b>最大连接数</b>：活跃+空闲不超过上限，保护 DB 不被连接打爆
 *       （DB 每条连接都占内存和线程，池子不是越大越好，Hikari 官方公式
 *       connections = 核数×2 + 磁盘数，量级是个位数到几十）。</li>
 *   <li><b>等待超时</b>：借不到不能无限等，超时抛错让上层快速失败/降级，
 *       否则线程全堵在借连接上，故障从 DB 蔓延到整个应用（级联雪崩）。</li>
 *   <li><b>有效性校验</b>：借出前验活（Hikari 用 isValid / connectionTestQuery），
 *       死连接（DB 重启、防火墙掐空闲）直接丢弃重建，不把坏连接递给业务。</li>
 *   <li><b>泄漏检测</b>：借出超过阈值未还就告警并记录借出堆栈
 *       （Hikari 的 leakDetectionThreshold），定位"忘了 close"的代码。
 *       注意它只告警不强制回收——强制回收可能把正在用的连接抽走。</li>
 * </ol>
 * Hikari 快在哪（面试加分）：ConcurrentBag 无锁借还（ThreadLocal 缓存 +
 * CAS 抢占）、字节码级优化、省掉不必要的校验。本类用 Lock+Condition 写
 * 清楚语义，讲义里对照说明。
 */
public class MiniConnectionPool implements AutoCloseable {

    /** 模拟物理连接：真实场景是 JDBC Connection，这里只有 id 和存活标记。 */
    static class PhysicalConnection {
        final int id;
        volatile boolean alive = true;

        PhysicalConnection(int id) {
            this.id = id;
        }
    }

    /** 借出的连接句柄：close() = 归还池子（幂等，重复 close 无副作用）。 */
    public class PooledConnection implements AutoCloseable {
        private final PhysicalConnection physical;
        private boolean returned;

        private PooledConnection(PhysicalConnection physical) {
            this.physical = physical;
        }

        public int id() {
            if (returned) throw new IllegalStateException("连接已归还，不能再用");
            return physical.id;
        }

        /** 模拟执行一条 SQL：连接死了就抛错（业务层看到的典型症状）。 */
        public String execute(String sql) {
            if (returned) throw new IllegalStateException("连接已归还");
            if (!physical.alive) throw new IllegalStateException("连接已断开: " + physical.id);
            return "OK(" + physical.id + "): " + sql;
        }

        @Override
        public void close() {
            synchronized (this) {
                if (returned) return; // 幂等：try-with-resources + 手动 close 不会 double-free
                returned = true;
            }
            release(physical);
        }
    }

    public record Config(int maxSize, long borrowTimeoutMs, long leakThresholdMs) {
        public static Config defaults() {
            return new Config(10, 30_000, 60_000);
        }
    }

    /** 泄漏告警记录：哪条连接、借了多久、谁借的（堆栈）。 */
    public record LeakWarning(int connectionId, long heldMs, String borrowStack) {
    }

    private final Config config;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition available = lock.newCondition();
    private final Deque<PhysicalConnection> idle = new ArrayDeque<>();
    private final Map<Integer, Long> borrowedAt = new HashMap<>();      // id → 借出时刻
    private final Map<Integer, String> borrowStacks = new HashMap<>();  // id → 借出堆栈
    private final List<LeakWarning> leakWarnings = new ArrayList<>();
    private int totalCreated;
    private int nextId = 1;
    private boolean closed;

    public MiniConnectionPool(Config config) {
        this.config = config;
    }

    /**
     * 借连接：优先复用空闲 → 没到上限就新建 → 到上限就等（带超时）。
     * 借出前验活，死连接丢弃并补建。
     */
    public PooledConnection borrow() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.borrowTimeoutMs());
        lock.lock();
        try {
            while (true) {
                if (closed) throw new IllegalStateException("连接池已关闭");
                PhysicalConnection conn = idle.pollFirst();
                if (conn != null) {
                    if (!conn.alive) {
                        totalCreated--; // 死连接丢弃，腾出名额走新建分支
                        continue;
                    }
                    return checkout(conn);
                }
                if (totalCreated < config.maxSize()) {
                    totalCreated++;
                    return checkout(new PhysicalConnection(nextId++));
                }
                long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remainMs <= 0) {
                    throw new IllegalStateException(
                            "借连接超时 " + config.borrowTimeoutMs() + "ms：池子已满（max=" + config.maxSize()
                                    + "），检查是否有连接泄漏或慢 SQL 占着不放");
                }
                available.await(remainMs, TimeUnit.MILLISECONDS);
            }
        } finally {
            lock.unlock();
        }
    }

    private PooledConnection checkout(PhysicalConnection conn) {
        borrowedAt.put(conn.id, System.currentTimeMillis());
        borrowStacks.put(conn.id, captureStack());
        return new PooledConnection(conn);
    }

    private void release(PhysicalConnection conn) {
        lock.lock();
        try {
            borrowedAt.remove(conn.id);
            borrowStacks.remove(conn.id);
            if (closed || !conn.alive) {
                totalCreated--; // 池已关或连接已死：真销毁，不回池
            } else {
                idle.addLast(conn);
            }
            available.signal(); // 唤醒一个等待者
        } finally {
            lock.unlock();
        }
    }

    /**
     * 泄漏检测扫描：借出超过阈值未还 → 记录告警（每条连接只报一次）。
     * 真实 Hikari 是借出时排一个定时任务；这里做成显式扫描便于单测确定性验证，
     * 生产可由后台线程周期调用。
     */
    public List<LeakWarning> checkLeaks() {
        lock.lock();
        try {
            long now = System.currentTimeMillis();
            List<LeakWarning> fresh = new ArrayList<>();
            for (Map.Entry<Integer, Long> e : borrowedAt.entrySet()) {
                long held = now - e.getValue();
                boolean alreadyWarned = leakWarnings.stream()
                        .anyMatch(w -> w.connectionId() == e.getKey());
                if (held > config.leakThresholdMs() && !alreadyWarned) {
                    LeakWarning w = new LeakWarning(e.getKey(), held, borrowStacks.get(e.getKey()));
                    leakWarnings.add(w);
                    fresh.add(w);
                }
            }
            return fresh;
        } finally {
            lock.unlock();
        }
    }

    /** 模拟 DB 重启/网络掐断：把某条空闲连接弄死，下次借出时应被校验发现并替换。 */
    public void killIdleConnectionForTest() {
        lock.lock();
        try {
            PhysicalConnection conn = idle.peekFirst();
            if (conn != null) conn.alive = false;
        } finally {
            lock.unlock();
        }
    }

    public int idleCount() {
        lock.lock();
        try {
            return idle.size();
        } finally {
            lock.unlock();
        }
    }

    public int activeCount() {
        lock.lock();
        try {
            return borrowedAt.size();
        } finally {
            lock.unlock();
        }
    }

    public List<LeakWarning> leakWarnings() {
        lock.lock();
        try {
            return List.copyOf(leakWarnings);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            closed = true;
            idle.clear();
            available.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private String captureStack() {
        StringBuilder sb = new StringBuilder();
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        for (int i = 3; i < Math.min(trace.length, 8); i++) {
            sb.append(trace[i]).append('\n');
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        try (MiniConnectionPool pool = new MiniConnectionPool(new Config(2, 500, 200))) {
            PooledConnection c1 = pool.borrow();
            PooledConnection c2 = pool.borrow();
            System.out.println(c1.execute("SELECT 1"));
            try {
                pool.borrow(); // 池满且无人归还 → 超时
            } catch (IllegalStateException e) {
                System.out.println("借满后: " + e.getMessage());
            }
            Thread.sleep(250);
            pool.checkLeaks().forEach(w ->
                    System.out.println("泄漏告警: 连接" + w.connectionId() + " 已借出 " + w.heldMs() + "ms 未还"));
            c1.close();
            c2.close();
            System.out.println("归还后空闲=" + pool.idleCount() + " 活跃=" + pool.activeCount());
        }
    }
}
