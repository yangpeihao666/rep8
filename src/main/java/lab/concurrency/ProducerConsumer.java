package lab.concurrency;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 生产者-消费者 demo：用自写的 {@link BoundedBlockingQueue} 解耦生产与消费速度。
 *
 * <p>为什么需要中间队列：生产者和消费者速度不一致时直接调用会互相拖住；
 * 队列是缓冲带，生产快了在队列满时被背压阻塞，消费快了在队列空时等待，
 * 两边各自按自己的节奏跑。这正是消息队列、线程池任务队列的原型。</p>
 *
 * <p>结束协议用毒丸（poison pill）：生产者全部结束后往队列放与消费者数等量的
 * 特殊值 -1，消费者取到毒丸就退出。为什么不用 volatile boolean 标志：
 * 标志位无法保证队列里剩余数据先被消费完，且消费者阻塞在 take() 上时
 * 根本看不到标志变化。毒丸排在真实数据之后，天然保证"先消费完再退出"。</p>
 */
public class ProducerConsumer {

    private static final int POISON = -1;

    /** 运行结果：消费总数与数值总和，便于测试断言"一个没丢、一个没重"。 */
    public record Result(int consumedCount, long consumedSum) {
    }

    /**
     * 启动 producers 个生产者（每个生产 itemsPerProducer 个数，值 1..itemsPerProducer）
     * 与 consumers 个消费者，全部结束后返回统计。阻塞直到完成。
     */
    public static Result run(int producers, int consumers, int itemsPerProducer, int queueCapacity)
            throws InterruptedException {
        BoundedBlockingQueue<Integer> queue = new BoundedBlockingQueue<>(queueCapacity);
        AtomicInteger consumedCount = new AtomicInteger();
        AtomicLong consumedSum = new AtomicLong();

        List<Thread> consumerThreads = new ArrayList<>();
        for (int i = 0; i < consumers; i++) {
            Thread consumer = new Thread(() -> {
                try {
                    for (;;) {
                        int value = queue.take();
                        if (value == POISON) {
                            return;
                        }
                        consumedCount.incrementAndGet();
                        consumedSum.addAndGet(value);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "consumer-" + i);
            consumer.start();
            consumerThreads.add(consumer);
        }

        List<Thread> producerThreads = new ArrayList<>();
        for (int i = 0; i < producers; i++) {
            Thread producer = new Thread(() -> {
                try {
                    for (int v = 1; v <= itemsPerProducer; v++) {
                        queue.put(v); // 队列满时在此阻塞：背压传导到生产者
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "producer-" + i);
            producer.start();
            producerThreads.add(producer);
        }

        for (Thread p : producerThreads) {
            p.join();
        }
        // 生产全部完成才发毒丸，且每个消费者一颗：少了会有消费者永远阻塞在 take()
        for (int i = 0; i < consumers; i++) {
            queue.put(POISON);
        }
        for (Thread c : consumerThreads) {
            c.join();
        }
        return new Result(consumedCount.get(), consumedSum.get());
    }

    public static void main(String[] args) throws InterruptedException {
        int producers = 3, consumers = 2, items = 1000;
        Result result = run(producers, consumers, items, 16);
        long expectedSum = (long) producers * items * (items + 1) / 2;
        System.out.printf("生产者 %d × 每人 %d 个，消费者 %d 个，队列容量 16%n", producers, items, consumers);
        System.out.printf("消费总数=%d（期望 %d），总和=%d（期望 %d），%s%n",
                result.consumedCount(), producers * items,
                result.consumedSum(), expectedSum,
                result.consumedSum() == expectedSum ? "一个没丢" : "数据对不上！");
    }
}
