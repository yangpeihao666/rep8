package lab.concurrency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class BoundedBlockingQueueTest {

    @Test
    void fifoOrderAndCapacity() throws Exception {
        BoundedBlockingQueue<Integer> q = new BoundedBlockingQueue<>(3);
        q.put(1);
        q.put(2);
        q.put(3);
        assertEquals(3, q.size());
        assertEquals(0, q.remainingCapacity());
        assertFalse(q.offer(4), "满时非阻塞 offer 返回 false");
        assertEquals(1, q.take());
        assertEquals(2, q.take());
        assertTrue(q.offer(4));
        assertEquals(3, q.take());
        assertEquals(4, q.take(), "环形数组回绕后顺序仍应 FIFO");
        assertNull(q.poll(), "空时非阻塞 poll 返回 null");
        assertThrows(NullPointerException.class, () -> q.put(null));
        assertThrows(IllegalArgumentException.class, () -> new BoundedBlockingQueue<>(0));
    }

    @Test
    void takeBlocksUntilPut() throws Exception {
        BoundedBlockingQueue<String> q = new BoundedBlockingQueue<>(1);
        AtomicReference<String> got = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            try {
                got.set(q.take());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        consumer.start();
        Thread.sleep(200);
        assertTrue(consumer.isAlive(), "队列空时 take 应阻塞");
        assertNull(got.get());
        q.put("hello");
        consumer.join(5000);
        assertFalse(consumer.isAlive(), "put 后消费者应被唤醒");
        assertEquals("hello", got.get());
    }

    @Test
    void putBlocksWhenFull() throws Exception {
        BoundedBlockingQueue<Integer> q = new BoundedBlockingQueue<>(1);
        q.put(1);
        Thread producer = new Thread(() -> {
            try {
                q.put(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        Thread.sleep(200);
        assertTrue(producer.isAlive(), "队列满时 put 应阻塞（背压）");
        assertEquals(1, q.take());
        producer.join(5000);
        assertFalse(producer.isAlive(), "腾出位置后生产者应被唤醒");
        assertEquals(2, q.take());
    }

    @Test
    void offerAndPollTimeout() throws Exception {
        BoundedBlockingQueue<Integer> q = new BoundedBlockingQueue<>(1);
        long start = System.nanoTime();
        assertNull(q.poll(300, TimeUnit.MILLISECONDS), "空队列 poll 超时返回 null");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs >= 250 && elapsedMs < 5000, "应等满超时时长，实际 " + elapsedMs + "ms");

        q.put(1);
        assertFalse(q.offer(2, 300, TimeUnit.MILLISECONDS), "满队列 offer 超时返回 false");
        assertEquals(1, q.poll(1, TimeUnit.SECONDS), "有数据时 poll 立即返回");
        assertTrue(q.offer(2, 1, TimeUnit.SECONDS));
        assertEquals(2, q.take());
    }
}
