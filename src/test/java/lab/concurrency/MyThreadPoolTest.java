package lab.concurrency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 全部测试带 @Timeout：并发测试写错最常见的下场是挂死，必须有超时保护。 */
@Timeout(15)
class MyThreadPoolTest {

    @Test
    void executesAllTasksAndSubmitReturnsValue() throws Exception {
        MyThreadPool pool = new MyThreadPool(2, 4, 100, 1000, MyThreadPool.RejectionPolicy.ABORT);
        AtomicInteger counter = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(50);
        for (int i = 0; i < 50; i++) {
            pool.execute(() -> {
                counter.incrementAndGet();
                done.countDown();
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS), "50 个任务应在超时前全部执行");
        assertEquals(50, counter.get());
        Future<Integer> future = pool.submit(() -> 21 * 2);
        assertEquals(42, future.get(5, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(MyThreadPool.State.SHUTDOWN, pool.getState());
    }

    /**
     * 拒绝场景：core=max=1、队列=1。任务1占住唯一线程（闩锁堵住），
     * 任务2进队列，任务3 无处可去 -> 按策略处理。
     */
    @Test
    void abortPolicyThrowsWhenFull() throws Exception {
        MyThreadPool pool = new MyThreadPool(1, 1, 1, 1000, MyThreadPool.RejectionPolicy.ABORT);
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        pool.execute(() -> {
            started.countDown();
            awaitQuietly(block);
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        pool.execute(() -> {
        }); // 进队列
        assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {
        }), "线程与队列都满时 ABORT 应抛异常");
        block.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void callerRunsPolicyRunsInSubmittingThread() throws Exception {
        MyThreadPool pool = new MyThreadPool(1, 1, 1, 1000, MyThreadPool.RejectionPolicy.CALLER_RUNS);
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        pool.execute(() -> {
            started.countDown();
            awaitQuietly(block);
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        pool.execute(() -> {
        }); // 进队列
        AtomicInteger ranOn = new AtomicInteger();
        String caller = Thread.currentThread().getName();
        pool.execute(() -> ranOn.set(Thread.currentThread().getName().equals(caller) ? 1 : 0));
        assertEquals(1, ranOn.get(), "CALLER_RUNS 应在提交线程同步执行（返回时已跑完）");
        block.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void discardPolicySilentlyDrops() throws Exception {
        MyThreadPool pool = new MyThreadPool(1, 1, 1, 1000, MyThreadPool.RejectionPolicy.DISCARD);
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger executed = new AtomicInteger();
        pool.execute(() -> {
            started.countDown();
            awaitQuietly(block);
            executed.incrementAndGet();
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        pool.execute(executed::incrementAndGet); // 队列
        pool.execute(executed::incrementAndGet); // 被 DISCARD，不抛异常也不执行
        block.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(2, executed.get(), "被丢弃的任务不应执行");
    }

    @Test
    void shutdownDrainsQueueButRejectsNew() throws Exception {
        MyThreadPool pool = new MyThreadPool(1, 1, 10, 1000, MyThreadPool.RejectionPolicy.ABORT);
        AtomicInteger counter = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            pool.execute(counter::incrementAndGet);
        }
        pool.shutdown();
        assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {
        }), "shutdown 后不应再收新任务");
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(5, counter.get(), "shutdown 前入队的任务应全部执行完");
    }

    @Test
    void shutdownNowReturnsQueuedTasks() throws Exception {
        MyThreadPool pool = new MyThreadPool(1, 1, 10, 1000, MyThreadPool.RejectionPolicy.ABORT);
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        pool.execute(() -> {
            started.countDown();
            awaitQuietly(block);
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        pool.execute(() -> {
        });
        pool.execute(() -> {
        });
        List<Runnable> drained = pool.shutdownNow();
        assertEquals(2, drained.size(), "shutdownNow 应返回队列中未执行的任务");
        assertEquals(MyThreadPool.State.STOP, pool.getState());
        block.countDown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
