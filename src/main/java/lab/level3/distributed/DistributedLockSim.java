package lab.level3.distributed;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 分布式锁三方案内存模拟（L3）：Redis / DB 唯一键 / ZooKeeper 对照。
 *
 * <p>分布式锁四要素（面试框架）：互斥、防死锁（过期）、防误删（只能删自己的）、
 * 可重入/续期。三种实现各有取舍：
 * <pre>
 * 方案        加锁原子操作                       过期/防死锁        误删防护          公平性
 * Redis      SET key token NX PX ttl           TTL 自动过期       Lua 脚本比对 token  无（抢）
 * DB 唯一键   INSERT 唯一索引行                  靠定时清理过期行    WHERE owner=token   无
 * ZK         创建临时顺序节点，看自己是否最小    会话断开节点自动删  节点即身份          有（排队）
 * </pre>
 * Redis 细节（Redisson 的做法）：value 存唯一 token（UUID+线程id），
 * 解锁用 Lua 脚本"比对 token 再删"保证原子——直接 DEL 会删掉别人刚抢到的锁
 * （自己锁过期后别人已加锁，你 DEL 把人家的删了）。看门狗：业务没执行完时
 * 后台线程每 ttl/3 续期，所以 Redisson 默认不设过期时间、靠看门狗；
 * 一旦自己显式设了 leaseTime，看门狗就不工作了——高频面试坑。
 * 本模拟用假时钟驱动过期与看门狗，单测确定性验证，不真 sleep。
 */
public class DistributedLockSim {

    /** 假时钟：手动推进，模拟 TTL 到期。 */
    public static class FakeClock {
        private final AtomicLong now = new AtomicLong(0);

        public long now() {
            return now.get();
        }

        public void advance(long ms) {
            now.addAndGet(ms);
        }
    }

    // ---------------------------------------------------------------- Redis 方案

    /** 模拟 Redis：key → (token, 过期时刻)。SET NX PX 与 Lua 解锁的语义。 */
    public static class RedisLock {
        private record Entry(String token, long expireAt) {
        }

        private final Map<String, Entry> store = new HashMap<>();
        private final FakeClock clock;

        public RedisLock(FakeClock clock) {
            this.clock = clock;
        }

        /** SET key token NX PX ttl：不存在（或已过期）才成功。返回 token，失败返回 null。 */
        public synchronized String tryLock(String key, long ttlMs) {
            Entry e = store.get(key);
            if (e != null && e.expireAt() > clock.now()) return null; // 还活着，抢不到
            String token = UUID.randomUUID().toString();
            store.put(key, new Entry(token, clock.now() + ttlMs));
            return token;
        }

        /** Lua 解锁：token 对得上才删。防误删别人的锁。 */
        public synchronized boolean unlock(String key, String token) {
            Entry e = store.get(key);
            if (e == null || !e.token().equals(token)) return false;
            store.remove(key);
            return true;
        }

        /** 看门狗续期：还是自己的锁才续（Redisson 每 ttl/3 调一次）。 */
        public synchronized boolean renew(String key, String token, long ttlMs) {
            Entry e = store.get(key);
            if (e == null || !e.token().equals(token)) return false;
            store.put(key, new Entry(token, clock.now() + ttlMs));
            return true;
        }

        public synchronized boolean isLocked(String key) {
            Entry e = store.get(key);
            return e != null && e.expireAt() > clock.now();
        }
    }

    // ---------------------------------------------------------------- DB 唯一键方案

    /**
     * 模拟 DB 锁表：lock_name 唯一索引，INSERT 成功即加锁。
     * 缺点：无过期自动释放（要定时任务清过期行）、性能差、DB 单点；
     * 优点：不用引入新中间件、强一致。适合低频任务锁（如定时任务防重跑）。
     */
    public static class DbLock {
        private record Row(String owner, long expireAt) {
        }

        private final Map<String, Row> table = new HashMap<>(); // 唯一键 = lock_name
        private final FakeClock clock;

        public DbLock(FakeClock clock) {
            this.clock = clock;
        }

        public synchronized boolean tryLock(String name, String owner, long ttlMs) {
            Row row = table.get(name);
            if (row != null && row.expireAt() > clock.now()) return false; // 唯一键冲突
            table.put(name, new Row(owner, clock.now() + ttlMs));
            return true;
        }

        /** DELETE WHERE lock_name=? AND owner=? —— 带 owner 条件防误删。 */
        public synchronized boolean unlock(String name, String owner) {
            Row row = table.get(name);
            if (row == null || !row.owner().equals(owner)) return false;
            table.remove(name);
            return true;
        }

        /** 定时清理过期行（DB 方案防死锁靠这个，没有自动过期）。 */
        public synchronized int purgeExpired() {
            int before = table.size();
            table.values().removeIf(r -> r.expireAt() <= clock.now());
            return before - table.size();
        }
    }

    // ---------------------------------------------------------------- ZK 方案

    /**
     * 模拟 ZK 临时顺序节点：每个竞争者在 /locks 下建临时顺序节点，
     * 序号最小者持锁，其余监听前一个节点（避免羊群效应）。
     * 会话断开 → 临时节点自动删除 → 锁自动释放；天然公平（按排队顺序）。
     */
    public static class ZkLock {
        private final Deque<String> queue = new ArrayDeque<>(); // 顺序节点队列
        private int seq;

        /** 建临时顺序节点排队，返回节点名；队首即持锁。 */
        public synchronized String enqueue(String client) {
            String node = client + "-" + String.format("%010d", seq++);
            queue.addLast(node);
            return node;
        }

        public synchronized boolean isHolder(String node) {
            return node.equals(queue.peekFirst());
        }

        /** 主动释放或会话断开：删自己的节点，下一个自动成为队首。 */
        public synchronized void release(String node) {
            queue.remove(node);
        }

        public synchronized int waitingCount() {
            return queue.size();
        }
    }

    public static void main(String[] args) {
        FakeClock clock = new FakeClock();
        RedisLock redis = new RedisLock(clock);
        String tokenA = redis.tryLock("order:1", 30_000);
        System.out.println("A 加锁: " + (tokenA != null) + "，B 抢锁: " + (redis.tryLock("order:1", 30_000) != null));
        clock.advance(20_000);
        redis.renew("order:1", tokenA, 30_000); // 看门狗续期
        clock.advance(20_000); // 若没续期此时已过期
        System.out.println("续期后锁仍在: " + redis.isLocked("order:1"));
        System.out.println("别人 token 解锁: " + redis.unlock("order:1", "fake-token")
                + "，自己解锁: " + redis.unlock("order:1", tokenA));

        ZkLock zk = new ZkLock();
        String n1 = zk.enqueue("clientA");
        String n2 = zk.enqueue("clientB");
        System.out.println("ZK 公平队列: A持锁=" + zk.isHolder(n1) + " B持锁=" + zk.isHolder(n2));
        zk.release(n1);
        System.out.println("A 释放后 B 持锁=" + zk.isHolder(n2));
    }
}
