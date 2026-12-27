package lab.concurrency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class ProducerConsumerTest {

    @Test
    void totalCountAndSumExact() throws Exception {
        int producers = 4, consumers = 3, items = 5000;
        ProducerConsumer.Result result = ProducerConsumer.run(producers, consumers, items, 8);
        assertEquals(producers * items, result.consumedCount(), "消费总数必须等于生产总数");
        long expectedSum = (long) producers * items * (items + 1) / 2;
        assertEquals(expectedSum, result.consumedSum(), "总和对不上说明丢了或重复消费了");
    }

    @Test
    void singleProducerSingleConsumerTinyQueue() throws Exception {
        ProducerConsumer.Result result = ProducerConsumer.run(1, 1, 100, 1);
        assertEquals(100, result.consumedCount());
        assertEquals(5050, result.consumedSum());
    }

    @Test
    void dclSingletonSameInstance() throws Exception {
        DclSingleton a = DclSingleton.getInstance();
        assertSame(a, DclSingleton.getInstance());
        assertEquals(42, a.value(), "拿到的不应是半成品对象");
        // 并发首次获取的竞态窗口已过（单例已建），这里验证并发下引用一致
        DclSingleton[] seen = new DclSingleton[16];
        Thread[] ts = new Thread[16];
        for (int i = 0; i < ts.length; i++) {
            int idx = i;
            ts[i] = new Thread(() -> seen[idx] = DclSingleton.getInstance());
            ts[i].start();
        }
        for (Thread t : ts) {
            t.join(5000);
        }
        for (DclSingleton s : seen) {
            assertSame(a, s);
        }
    }

    @Test
    void volatileFlagIsVisible() throws Exception {
        assertTrue(VolatileDemo.runDemo(true),
                "volatile 标志的修改必须被自旋线程看见并退出（带 2 秒超时保护）");
    }

    @Test
    void threadLocalIsolationAndRemove() throws Exception {
        ThreadLocalDemo.setCurrentUser("alice");
        try {
            String[] childSeen = new String[1];
            Thread child = new Thread(() -> childSeen[0] = ThreadLocalDemo.getCurrentUser());
            child.start();
            child.join(5000);
            assertEquals(null, childSeen[0], "子线程不应看到主线程的 ThreadLocal 值");
            assertEquals("alice", ThreadLocalDemo.getCurrentUser());
        } finally {
            ThreadLocalDemo.clearCurrentUser();
        }
        assertEquals(null, ThreadLocalDemo.getCurrentUser(), "remove 后应为 null");
    }
}
