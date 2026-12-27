package lab.concurrency;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * AQS 简版独占锁：state CAS + CLH 等待队列 + park/unpark + 重入计数。
 * 这是 ReentrantLock（非公平版）的骨架，去掉了共享模式、Condition 等枝节。
 *
 * <p>核心思想（AQS 的本质）：</p>
 * <ul>
 *   <li>一个 volatile int state 表示锁状态：0 空闲，&gt;0 表示被持有（值即重入次数）。
 *       抢锁 = CAS 把 state 0-&gt;1，成功者进临界区，失败者不自旋浪费 CPU。</li>
 *   <li>抢不到的线程排进 CLH 队列：每个等待者是一个节点，靠原子操作挂到队尾，
 *       然后 park 挂起自己（让出 CPU）。CLH 的特点是节点只盯着前驱节点的状态，
 *       释放锁时只需 unpark 后继，唤醒是定向的、公平的（FIFO），没有惊群。</li>
 *   <li>unlock 时 state 减到 0 才真正释放，并 unpark 队首等待者；
 *       被唤醒者重新 CAS 抢锁，抢到后自己成为新的队首哨兵。</li>
 * </ul>
 *
 * <p>为什么不用 synchronized 就够了还要学 AQS：synchronized 是 JVM 内置的
 * 一把独占锁；AQS 是"造锁的框架"，ReentrantLock、Semaphore、CountDownLatch、
 * ReentrantReadWriteLock 全是它换个 state 语义的产物。理解 state+队列，
 * 就理解了 JUC 半壁江山。</p>
 *
 * <p>非公平：新来线程 tryLock/lock 先直接 CAS 抢一次（插队），
 * 抢不到才排队。好处是吞吐高（刚释放的锁大概率被还在 CPU 上的线程拿到，
 * 省一次上下文切换），代价是排队者可能被反复插队而饥饿。
 * 公平版只需在 CAS 前检查队列是否有人排队。</p>
 */
public class MiniAqsLock {

    /** 0=空闲；>0=被 owner 持有，值=重入次数。CAS 操作它，volatile 保证可见性。 */
    private final AtomicInteger state = new AtomicInteger(0);
    private volatile Thread owner;
    /** CLH 队列队首哨兵：head 的后继就是下一个该抢锁的等待者。 */
    private volatile Node head;
    private final AtomicReference<Node> tail;

    private static class Node {
        volatile Thread thread;
        volatile Node prev;
        volatile Node next;

        Node(Thread thread) {
            this.thread = thread;
        }
    }

    public MiniAqsLock() {
        Node sentinel = new Node(null);
        head = sentinel;
        tail = new AtomicReference<>(sentinel);
    }

    /** 加锁：先快速 CAS 抢一次（非公平插队），抢不到入队 park 等待。不可中断（同 ReentrantLock.lock）。 */
    public void lock() {
        Thread current = Thread.currentThread();
        if (tryAcquire(current)) {
            return;
        }
        Node node = enqueue(current);
        boolean interrupted = false;
        for (;;) {
            // 只有排在队首（前驱是哨兵 head）的等待者才有资格抢，
            // 这样保证 FIFO 公平唤醒，且只有一个线程在 CAS 竞争
            if (node.prev == head && tryAcquire(current)) {
                head = node;      // 自己成为新哨兵
                node.thread = null;
                node.prev = null;
                break;
            }
            // park 前先把 next 链好（enqueue 已做），unlock 才能找到我并 unpark；
            // 即使 unpark 先于 park 执行，LockSupport 的许可机制也会让 park 立即返回，不会丢唤醒
            LockSupport.park(this);
            if (Thread.interrupted()) {
                interrupted = true; // lock() 不响应中断，但要记住并在拿到锁后恢复中断标志
            }
            // 循环复检：park 可能虚假唤醒，也可能醒来时锁又被插队者抢走
        }
        if (interrupted) {
            current.interrupt();
        }
    }

    /** 尝试加锁，立即返回成功与否。非公平：不看队列，有空就抢。 */
    public boolean tryLock() {
        return tryAcquire(Thread.currentThread());
    }

    private boolean tryAcquire(Thread current) {
        if (state.get() == 0) {
            // 先 CAS 成功再设 owner：顺序反了会出现"owner 是我但 state 还是 0"的中间态被别人抢走
            if (state.compareAndSet(0, 1)) {
                owner = current;
                return true;
            }
        } else if (owner == current) {
            state.incrementAndGet(); // 重入：只有 owner 自己能走这条路，无需 CAS
            return true;
        }
        return false;
    }

    /** 解锁：重入次数减到 0 才真正释放并唤醒队首等待者。非 owner 调用抛异常（同 ReentrantLock）。 */
    public void unlock() {
        Thread current = Thread.currentThread();
        if (owner != current) {
            throw new IllegalMonitorStateException("只有持锁线程能 unlock，当前 owner=" + owner);
        }
        // 只有 owner 会改 state（重入/释放），所以这里读-改无需 CAS
        int c = state.get();
        if (c == 1) {
            owner = null; // 必须先清 owner 再把 state 放到 0：
                          // 反之新抢锁者 CAS 成功并设好 owner 后，会被这里的 null 覆盖
            state.set(0);
            // state 已由 AtomicInteger 的 volatile 写发布；下面定向唤醒队首等待者
            Node h = head;
            Node next = h.next;
            if (next != null) {
                LockSupport.unpark(next.thread);
            }
            // 若 next 为 null 可能是等待者已入队但还没链好 next：
            // 它链好后会先复检"前驱是 head 且能 CAS"再 park，所以不会睡死
        } else {
            state.set(c - 1); // 只是退出一层重入，锁仍归自己，不唤醒任何人
        }
    }

    /** 入队：原子地把自己挂到队尾。先换 tail 再链 prev/next，两步之间队列暂时"断开"，靠复检兜底。 */
    private Node enqueue(Thread current) {
        Node node = new Node(current);
        Node prev = tail.getAndSet(node);
        node.prev = prev;
        prev.next = node;
        return node;
    }

    public boolean isLocked() {
        return state.get() != 0;
    }

    public boolean isHeldByCurrentThread() {
        return owner == Thread.currentThread();
    }

    /** 当前线程的重入次数，未持锁返回 0。 */
    public int getHoldCount() {
        return owner == Thread.currentThread() ? state.get() : 0;
    }
}
