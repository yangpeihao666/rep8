package lab.concurrency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class MiniAqsLockTest {

    /** 互斥正确性：10 线程各对普通 int 自增 10000 次，有锁则总数精确。 */
    @Test
    void mutualExclusionUnderContention() throws Exception {
        MiniAqsLock lock = new MiniAqsLock();
        int[] counter = {0}; // 故意用非原子 int：正确性完全靠锁
        int threads = 10, perThread = 10_000;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int j = 0; j < perThread; j++) {
                    lock.lock();
                    try {
                        counter[0]++;
                    } finally {
                        lock.unlock();
                    }
                }
            });
            t.start();
            ts.add(t);
        }
        start.countDown();
        for (Thread t : ts) {
            t.join(15_000);
            assertFalse(t.isAlive(), "线程不应死锁卡住");
        }
        assertEquals(threads * perThread, counter[0], "互斥失效会丢更新，总数对不上");
        assertFalse(lock.isLocked());
    }

    @Test
    void reentrancy() {
        MiniAqsLock lock = new MiniAqsLock();
        lock.lock();
        lock.lock();
        lock.lock();
        assertEquals(3, lock.getHoldCount());
        assertTrue(lock.isHeldByCurrentThread());
        lock.unlock();
        lock.unlock();
        assertTrue(lock.isLocked(), "重入未全部退出前锁仍被持有");
        lock.unlock();
        assertFalse(lock.isLocked());
        assertEquals(0, lock.getHoldCount());
    }

    @Test
    void tryLockFailsWhenHeldByOther() throws Exception {
        MiniAqsLock lock = new MiniAqsLock();
        lock.lock();
        try {
            assertTrue(lock.tryLock(), "自己持有时 tryLock 是重入，应成功");
            lock.unlock(); // 退掉 tryLock 的一层
            boolean[] otherResult = {true};
            Thread other = new Thread(() -> otherResult[0] = lock.tryLock());
            other.start();
            other.join(5000);
            assertFalse(otherResult[0], "他人持有时 tryLock 应立即失败而非阻塞");
        } finally {
            lock.unlock();
        }
        assertTrue(lock.tryLock(), "释放后 tryLock 应成功");
        lock.unlock();
    }

    @Test
    void unlockByNonOwnerThrows() throws Exception {
        MiniAqsLock lock = new MiniAqsLock();
        assertThrows(IllegalMonitorStateException.class, lock::unlock, "没持锁就 unlock 应抛异常");
        lock.lock();
        AtomicReferenceHolder<Throwable> error = new AtomicReferenceHolder<>();
        Thread other = new Thread(() -> {
            try {
                lock.unlock();
            } catch (Throwable t) {
                error.value = t;
            }
        });
        other.start();
        other.join(5000);
        assertTrue(error.value instanceof IllegalMonitorStateException,
                "非 owner 线程 unlock 应抛 IllegalMonitorStateException");
        lock.unlock();
    }

    /** 等待者被唤醒：主线程持锁，子线程 lock() 排队 park；释放后子线程应拿到锁。 */
    @Test
    void waiterWakesUpAfterUnlock() throws Exception {
        MiniAqsLock lock = new MiniAqsLock();
        lock.lock();
        CountDownLatch acquired = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            lock.lock();
            try {
                acquired.countDown();
            } finally {
                lock.unlock();
            }
        });
        waiter.start();
        Thread.sleep(200);
        assertEquals(1, acquired.getCount(), "主线程持锁期间等待者不应拿到锁");
        lock.unlock();
        assertTrue(acquired.await(5, TimeUnit.SECONDS), "unlock 后等待者应被 unpark 并拿到锁");
        waiter.join(5000);
    }

    private static class AtomicReferenceHolder<T> {
        volatile T value;
    }
}
