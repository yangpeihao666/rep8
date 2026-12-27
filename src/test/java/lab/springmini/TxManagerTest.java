package lab.springmini;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import lab.springmini.tx.Propagation;
import lab.springmini.tx.TxManager;
import lab.springmini.tx.UnexpectedRollbackException;

/** 事务传播：REQUIRED 加入与 rollbackOnly、REQUIRES_NEW 挂起与独立提交/回滚。 */
@Timeout(10)
class TxManagerTest {

    @Test
    void requiredJoinsExistingTransactionAndCommitsOnce() {
        TxManager tx = new TxManager();
        tx.execute(Propagation.REQUIRED, () -> {
            String outerId = tx.current().id();
            tx.execute(Propagation.REQUIRED, () ->
                    assertEquals(outerId, tx.current().id(), "REQUIRED 内层应加入同一事务"));
        });
        assertEquals(List.of("BEGIN tx-1", "JOIN tx-1", "COMMIT tx-1"), tx.events());
        assertFalse(tx.isActive());
    }

    @Test
    void requiredInnerFailureMarksRollbackOnlyEvenIfOuterCatches() {
        TxManager tx = new TxManager();
        // 经典坑：内层抛异常被外层吞掉，外层以为能提交，实际整体回滚
        assertThrows(UnexpectedRollbackException.class, () ->
                tx.execute(Propagation.REQUIRED, () -> {
                    try {
                        tx.execute(Propagation.REQUIRED, () -> {
                            throw new IllegalStateException("内层失败");
                        });
                    } catch (IllegalStateException swallowed) {
                        // 外层吞掉异常，继续正常返回
                    }
                }));
        assertEquals(List.of("BEGIN tx-1", "JOIN tx-1", "MARK_ROLLBACK_ONLY tx-1", "ROLLBACK tx-1"),
                tx.events());
    }

    @Test
    void requiresNewSuspendsOuterAndCommitsIndependently() {
        TxManager tx = new TxManager();
        assertThrows(IllegalStateException.class, () ->
                tx.execute(Propagation.REQUIRED, () -> {
                    String outerId = tx.current().id();
                    tx.execute(Propagation.REQUIRES_NEW, () ->
                            assertTrue(!outerId.equals(tx.current().id()), "REQUIRES_NEW 应是新事务"));
                    assertEquals(outerId, tx.current().id(), "内层结束后应恢复被挂起的外层事务");
                    throw new IllegalStateException("外层回滚");
                }));
        // 内层已独立提交，不受外层回滚影响——这正是 REQUIRES_NEW 的用途（如写日志）
        assertEquals(List.of("BEGIN tx-1", "SUSPEND tx-1", "BEGIN tx-2", "COMMIT tx-2",
                "RESUME tx-1", "ROLLBACK tx-1"), tx.events());
    }

    @Test
    void requiresNewInnerRollbackDoesNotPoisonOuter() {
        TxManager tx = new TxManager();
        tx.execute(Propagation.REQUIRED, () -> {
            assertThrows(IllegalArgumentException.class, () ->
                    tx.execute(Propagation.REQUIRES_NEW, () -> {
                        throw new IllegalArgumentException("内层独立事务失败");
                    }));
            assertFalse(tx.current().isRollbackOnly(), "内层独立回滚不应标记外层");
        });
        assertEquals(List.of("BEGIN tx-1", "SUSPEND tx-1", "BEGIN tx-2", "ROLLBACK tx-2",
                "RESUME tx-1", "COMMIT tx-1"), tx.events());
    }

    @Test
    void manualSetRollbackOnlyTurnsCommitIntoRollback() {
        TxManager tx = new TxManager();
        assertThrows(UnexpectedRollbackException.class, () ->
                tx.execute(Propagation.REQUIRED, tx::setRollbackOnly));
        assertTrue(tx.events().contains("ROLLBACK tx-1"));
    }
}
