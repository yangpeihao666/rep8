package lab.dbmw;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * MVCC（多版本并发控制）最小演示，模型照 InnoDB 的简化版：
 *
 * <p>每行数据是一条<b>版本链</b>：最新版本在链头，每个版本记着
 * 「哪个事务写的（trxId）」和「回滚指针（rollPtr）指向上一版本」
 * （InnoDB 里 rollPtr 指向 undo log，本演示直接指向旧版本对象，原理相同）。
 *
 * <p>读分两种，这是面试必考的区别：
 * <ul>
 *   <li><b>快照读</b>（普通 SELECT）：生成一个 ReadView（视图），沿版本链找
 *       「对这个视图可见」的第一个版本。不加锁，所以读不阻塞写——代价是可能读到旧值。</li>
 *   <li><b>当前读</b>（SELECT ... FOR UPDATE / UPDATE / DELETE）：读最新版本并加锁，
 *       若最新版本被别的未提交事务改过，就要等锁（本演示抛异常模拟等待）。
 *       为什么必须读最新：更新库存这种操作基于旧值算会算错。</li>
 * </ul>
 *
 * <p>隔离级别差异只在 ReadView 何时生成：RC 每条语句生成新视图（能读到别人刚提交的），
 * RR 事务内第一次快照读生成后复用（同一事务多次读结果一致，防不可重复读）。
 */
public class MvccDemo {

    public enum Isolation { READ_COMMITTED, REPEATABLE_READ }

    /** 一行数据的版本。deleted=true 表示删除标记版本（InnoDB 也是打标记、等 purge 清理）。 */
    public static final class Version {
        final String value;
        final long trxId;
        final Version rollPtr; // 回滚指针：指向上一版本
        final boolean deleted;

        Version(String value, long trxId, Version rollPtr, boolean deleted) {
            this.value = value;
            this.trxId = trxId;
            this.rollPtr = rollPtr;
            this.deleted = deleted;
        }
    }

    /** 一行：只有链头指针，历史都在 rollPtr 链上。 */
    public static final class Row {
        Version head;
        Row(String initialValue, long trxId) {
            this.head = new Version(initialValue, trxId, null, false);
        }
        /** 版本链长度（最新到最旧），测试/演示用。 */
        public int chainLength() {
            int n = 0;
            for (Version v = head; v != null; v = v.rollPtr) n++;
            return n;
        }
    }

    /**
     * ReadView：快照读的"可见性标尺"。四个字段照 InnoDB：
     * creatorTrxId 本事务、activeIds 生成视图时未提交的事务集合、
     * minActiveId 活跃集合最小值、nextTrxId 下一个将分配的事务号（>= 它的版本都还没出生）。
     */
    public static final class ReadView {
        final long creatorTrxId;
        final Set<Long> activeIds;
        final long minActiveId;
        final long nextTrxId;

        ReadView(long creatorTrxId, Set<Long> activeIds, long nextTrxId) {
            this.creatorTrxId = creatorTrxId;
            this.activeIds = Set.copyOf(activeIds);
            this.minActiveId = activeIds.stream().mapToLong(Long::longValue).min().orElse(nextTrxId);
            this.nextTrxId = nextTrxId;
        }

        /**
         * 版本 trxId 对本视图是否可见——MVCC 的核心判断，逐条对应 InnoDB 逻辑：
         * 自己写的可见；视图生成前已提交的可见；视图生成时未提交的不可见；
         * 视图生成后才开始的事务写的不可见。
         */
        public boolean isVisible(long versionTrxId) {
            if (versionTrxId == creatorTrxId) {
                return true; // 自己改的当然看得见
            }
            if (versionTrxId < minActiveId) {
                return true; // 视图生成前就结束了（且版本还在，说明是提交而非回滚）
            }
            if (versionTrxId >= nextTrxId) {
                return false; // 视图生成之后才开启的事务，写的版本"来自未来"
            }
            return !activeIds.contains(versionTrxId); // 区间内：生成视图时已提交才可见
        }
    }

    private long nextTrxId = 1;
    private final Set<Long> active = new HashSet<>();
    private final Map<Row, Set<Long>> rowWriters = new HashMap<>(); // 每行被哪些事务改过（回滚清理用）

    /** 建一行初始数据，视为事务 0（系统事务）已提交写入。 */
    public Row insertRow(String initialValue) {
        return new Row(initialValue, 0);
    }

    public Transaction begin(Isolation isolation) {
        long id = nextTrxId++;
        active.add(id);
        return new Transaction(id, isolation);
    }

    public final class Transaction {
        private final long id;
        private final Isolation isolation;
        private ReadView readView; // RR 复用；RC 每次快照读重建
        private boolean finished;

        private Transaction(long id, Isolation isolation) {
            this.id = id;
            this.isolation = isolation;
        }

        public long id() { return id; }

        /** 快照读：沿版本链找第一个可见版本；找不到或该版本是删除标记则返回 null。 */
        public String snapshotRead(Row row) {
            ensureOpen();
            if (isolation == Isolation.READ_COMMITTED || readView == null) {
                readView = new ReadView(id, active, nextTrxId);
            }
            for (Version v = row.head; v != null; v = v.rollPtr) {
                if (readView.isVisible(v.trxId)) {
                    return v.deleted ? null : v.value;
                }
            }
            return null;
        }

        /**
         * 当前读：读最新版本（无视 ReadView）。
         * 若最新版本是别的未提交事务写的，真实 InnoDB 会加锁等待其提交/回滚；
         * 这里抛异常把"会阻塞"显式化，方便断言。
         */
        public String currentRead(Row row) {
            ensureOpen();
            Version head = row.head;
            if (head.trxId != id && active.contains(head.trxId)) {
                throw new IllegalStateException(
                        "当前读需等待事务 " + head.trxId + " 释放行锁（真实 InnoDB 在此阻塞）");
            }
            return head.deleted ? null : head.value;
        }

        /** 更新 = 在链头挂一个新版本，旧版本保留给快照读（这就是"多版本"的来源）。 */
        public void update(Row row, String newValue) {
            ensureOpen();
            Version head = row.head;
            if (head.trxId != id && active.contains(head.trxId)) {
                throw new IllegalStateException(
                        "行被事务 " + head.trxId + " 锁定，更新需等待（写写冲突靠锁，不靠 MVCC）");
            }
            row.head = new Version(newValue, id, head, false);
            rowWriters.computeIfAbsent(row, r -> new HashSet<>()).add(id);
        }

        public void delete(Row row) {
            ensureOpen();
            Version head = row.head;
            if (head.trxId != id && active.contains(head.trxId)) {
                throw new IllegalStateException("行被事务 " + head.trxId + " 锁定，删除需等待");
            }
            row.head = new Version(null, id, head, true);
            rowWriters.computeIfAbsent(row, r -> new HashSet<>()).add(id);
        }

        public void commit() {
            ensureOpen();
            finished = true;
            active.remove(id);
            // 提交什么都不用改版本链：可见性靠 ReadView 判断，这正是 MVCC 轻量的原因
        }

        public void rollback() {
            ensureOpen();
            finished = true;
            active.remove(id);
            // 回滚：把本事务挂上的版本从链头摘掉（真实 InnoDB 靠 undo log 逆操作）
            for (Map.Entry<Row, Set<Long>> e : rowWriters.entrySet()) {
                if (e.getValue().contains(id)) {
                    Row row = e.getKey();
                    while (row.head != null && row.head.trxId == id) {
                        row.head = row.head.rollPtr;
                    }
                }
            }
        }

        private void ensureOpen() {
            if (finished) throw new IllegalStateException("事务 " + id + " 已结束");
        }
    }

    public static void main(String[] args) {
        MvccDemo db = new MvccDemo();
        Row stock = db.insertRow("库存=100");
        Transaction t1 = db.begin(Isolation.REPEATABLE_READ);
        System.out.println("T1 快照读: " + t1.snapshotRead(stock));
        Transaction t2 = db.begin(Isolation.READ_COMMITTED);
        t2.update(stock, "库存=80");
        System.out.println("T2 未提交时 T1 快照读: " + t1.snapshotRead(stock) + "（读不到未提交）");
        t2.commit();
        System.out.println("T2 提交后 T1 快照读(RR复用旧视图): " + t1.snapshotRead(stock));
        System.out.println("T1 当前读: " + t1.currentRead(stock) + "（当前读永远读最新）");
        t1.commit();
        System.out.println("版本链长度: " + stock.chainLength());
    }
}
