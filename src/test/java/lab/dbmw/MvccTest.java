package lab.dbmw;

import static org.junit.jupiter.api.Assertions.*;
import lab.dbmw.MvccDemo.Isolation;
import lab.dbmw.MvccDemo.Row;
import lab.dbmw.MvccDemo.Transaction;
import org.junit.jupiter.api.Test;

class MvccTest {

    @Test
    void uncommittedVersionInvisibleToSnapshotRead() {
        MvccDemo db = new MvccDemo();
        Row row = db.insertRow("库存=100");
        Transaction writer = db.begin(Isolation.READ_COMMITTED);
        writer.update(row, "库存=80");
        Transaction reader = db.begin(Isolation.READ_COMMITTED);
        assertEquals("库存=100", reader.snapshotRead(row), "未提交版本不能被别人读到（脏读）");
        writer.commit();
        assertEquals("库存=80", reader.snapshotRead(row), "RC 每条语句新视图，提交后可见");
        reader.commit();
    }

    @Test
    void repeatableReadReusesReadView() {
        MvccDemo db = new MvccDemo();
        Row row = db.insertRow("库存=100");
        Transaction rr = db.begin(Isolation.REPEATABLE_READ);
        assertEquals("库存=100", rr.snapshotRead(row)); // 此刻生成并固定 ReadView
        Transaction writer = db.begin(Isolation.READ_COMMITTED);
        writer.update(row, "库存=80");
        writer.commit();
        assertEquals("库存=100", rr.snapshotRead(row), "RR 复用旧视图，防不可重复读");
        assertEquals("库存=80", rr.currentRead(row), "当前读无视视图，永远读最新");
        rr.commit();
    }

    @Test
    void ownWritesVisibleToSelf() {
        MvccDemo db = new MvccDemo();
        Row row = db.insertRow("a");
        Transaction tx = db.begin(Isolation.REPEATABLE_READ);
        tx.update(row, "b");
        assertEquals("b", tx.snapshotRead(row));
        tx.commit();
    }

    @Test
    void currentReadAndUpdateBlockOnUncommittedWriter() {
        MvccDemo db = new MvccDemo();
        Row row = db.insertRow("a");
        Transaction writer = db.begin(Isolation.READ_COMMITTED);
        writer.update(row, "b");
        Transaction other = db.begin(Isolation.READ_COMMITTED);
        // 真实 InnoDB 在此等锁；演示抛异常把阻塞显式化
        assertThrows(IllegalStateException.class, () -> other.currentRead(row));
        assertThrows(IllegalStateException.class, () -> other.update(row, "c"));
        writer.rollback();
        assertEquals("a", other.currentRead(row), "回滚后链头恢复旧版本");
        other.commit();
    }

    @Test
    void rollbackRemovesVersionAndDeleteIsSnapshotVisible() {
        MvccDemo db = new MvccDemo();
        Row row = db.insertRow("a");
        Transaction tx = db.begin(Isolation.READ_COMMITTED);
        tx.update(row, "b");
        assertEquals(2, row.chainLength());
        tx.rollback();
        assertEquals(1, row.chainLength());

        Transaction rr = db.begin(Isolation.REPEATABLE_READ);
        assertEquals("a", rr.snapshotRead(row));
        Transaction deleter = db.begin(Isolation.READ_COMMITTED);
        deleter.delete(row);
        deleter.commit();
        assertEquals("a", rr.snapshotRead(row), "RR 旧视图仍能看到删除前的版本");
        assertNull(rr.currentRead(row), "当前读看到删除标记");
        rr.commit();
    }

    @Test
    void readViewVisibilityRules() {
        // 视图：创建者=10，活跃={8,10}，下一个事务号=12
        MvccDemo.ReadView view = new MvccDemo.ReadView(10, java.util.Set.of(8L, 10L), 12);
        assertTrue(view.isVisible(10), "自己写的可见");
        assertTrue(view.isVisible(5), "视图前已提交的可见");
        assertTrue(view.isVisible(9), "区间内已提交（不在活跃集）可见");
        assertFalse(view.isVisible(8), "视图生成时未提交的不可见");
        assertFalse(view.isVisible(12), "视图后才开启的事务不可见");
        assertFalse(view.isVisible(99), "未来事务不可见");
    }
}
