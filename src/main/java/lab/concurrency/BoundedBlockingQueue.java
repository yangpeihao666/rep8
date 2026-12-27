package lab.concurrency;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 有界阻塞队列：Lock + 双 Condition 实现（ArrayBlockingQueue 的简化版）。
 *
 * <p>为什么用两个 Condition 而不是一个：生产者等"不满"、消费者等"不空"，
 * 是两个不同的等待条件。分开后 put 只唤醒消费者、take 只唤醒生产者，
 * 精准唤醒；若共用一个条件只能 signalAll 把所有人叫醒再竞争，
 * 大量无效唤醒（惊群）且容易写错。synchronized + wait/notify 只有一个等待集，
 * 这正是显式 Lock/Condition 相对 synchronized 的核心优势之一。</p>
 *
 * <p>为什么必须有界：无界队列在生产快于消费时无限堆积，最终 OOM，
 * 且掩盖了下游处理不过来的事实。有界队列把背压（backpressure）传导回生产者，
 * 逼系统在入口处限流/拒绝，而不是在内存里爆炸。</p>
 *
 * <p>底层用环形数组：head/tail 指针取模回绕，入队出队都是 O(1) 且无节点分配。</p>
 */
public class BoundedBlockingQueue<E> {

    private final Object[] items;
    private int head;  // 下一个出队位置
    private int tail;  // 下一个入队位置
    private int count;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition(); // 消费者在此等"有货"
    private final Condition notFull = lock.newCondition();  // 生产者在此等"有位"

    public BoundedBlockingQueue(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity 必须为正数: " + capacity);
        }
        this.items = new Object[capacity];
    }

    /** 入队，满时阻塞等待；可被中断。null 被禁止：poll 返回 null 表示超时/为空，存 null 会产生歧义。 */
    public void put(E e) throws InterruptedException {
        if (e == null) {
            throw new NullPointerException("不允许放入 null");
        }
        lock.lockInterruptibly();
        try {
            // 必须用 while 而非 if：被唤醒不代表条件一定成立（虚假唤醒、
            // 或多个生产者竞争同一空位时先到者已占走），醒来必须复检
            while (count == items.length) {
                notFull.await();
            }
            enqueue(e);
        } finally {
            lock.unlock();
        }
    }

    /** 出队，空时阻塞等待；可被中断。 */
    public E take() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (count == 0) {
                notEmpty.await();
            }
            return dequeue();
        } finally {
            lock.unlock();
        }
    }

    /** 带超时入队：满时最多等 timeout，成功 true、超时 false。线程池/限流场景用它避免无限阻塞。 */
    public boolean offer(E e, long timeout, TimeUnit unit) throws InterruptedException {
        if (e == null) {
            throw new NullPointerException("不允许放入 null");
        }
        long nanos = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (count == items.length) {
                if (nanos <= 0) {
                    return false;
                }
                // awaitNanos 返回剩余时间：被唤醒后要用剩余预算继续等，
                // 而不是重新等满一个 timeout，否则总等待会超支
                nanos = notFull.awaitNanos(nanos);
            }
            enqueue(e);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** 带超时出队：空时最多等 timeout，超时返回 null。线程池工作线程靠它周期性醒来检查状态。 */
    public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (count == 0) {
                if (nanos <= 0) {
                    return null;
                }
                nanos = notEmpty.awaitNanos(nanos);
            }
            return dequeue();
        } finally {
            lock.unlock();
        }
    }

    /** 非阻塞入队：满立即返回 false。线程池 execute 用它判断"队列还能不能收"。 */
    public boolean offer(E e) {
        if (e == null) {
            throw new NullPointerException("不允许放入 null");
        }
        lock.lock();
        try {
            if (count == items.length) {
                return false;
            }
            enqueue(e);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** 非阻塞出队：空立即返回 null。 */
    public E poll() {
        lock.lock();
        try {
            return count == 0 ? null : dequeue();
        } finally {
            lock.unlock();
        }
    }

    /** 调用前须持锁且确认不满。入队后唤醒一个等货的消费者。 */
    private void enqueue(E e) {
        items[tail] = e;
        tail = (tail + 1) % items.length;
        count++;
        notEmpty.signal();
    }

    /** 调用前须持锁且确认不空。出队后唤醒一个等位的生产者。 */
    @SuppressWarnings("unchecked")
    private E dequeue() {
        E e = (E) items[head];
        items[head] = null; // 置 null 让 GC 能回收，否则数组引用会让对象"假存活"（内存泄漏）
        head = (head + 1) % items.length;
        count--;
        notFull.signal();
        return e;
    }

    public int size() {
        lock.lock();
        try {
            return count;
        } finally {
            lock.unlock();
        }
    }

    public int capacity() {
        return items.length;
    }

    public int remainingCapacity() {
        lock.lock();
        try {
            return items.length - count;
        } finally {
            lock.unlock();
        }
    }
}
