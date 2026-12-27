package lab.concurrency;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 手写线程池（ThreadPoolExecutor 简化版）：核心/最大线程 + 有界队列 + 拒绝策略 + 状态机。
 *
 * <p>为什么用线程池：线程创建/销毁有成本（栈内存、内核调度），任务又通常短小，
 * 池化复用摊薄成本；同时把并发度钉死在可控范围，避免突发流量创建上万线程
 * 把 CPU 花在上下文切换上甚至 OOM。阿里规范禁止 Executors 快捷工厂，
 * 正是因为它默认无界队列/无界线程数，问题全被藏起来直到爆炸；
 * 显式给出 core/max/队列容量/拒绝策略，等于把过载时怎么办提前想清楚。</p>
 *
 * <p>execute 的四步（与 JDK 一致，顺序是面试高频题）：</p>
 * <ol>
 *   <li>工作线程数 &lt; core：直接新建核心线程执行（哪怕有空闲线程也不复用判断，简化处理）。</li>
 *   <li>否则先入队等待：队列是缓冲，吸收突发。</li>
 *   <li>队列满且线程数 &lt; max：新建非核心线程执行（扩容救火）。</li>
 *   <li>队列满且已达 max：触发拒绝策略。</li>
 * </ol>
 * <p>注意这个顺序的反直觉之处：max 线程要等队列满了才创建，
 * 所以 core=5、max=10、队列=100 时，并发长时间只会是 5，
 * 队列积压 100 个之后才扩到 10。参数调优必须理解这一点。</p>
 *
 * <p>状态机：RUNNING -&gt; SHUTDOWN（shutdown：不再收新任务，队列里已有的执行完）
 * 或 -&gt; STOP（shutdownNow：不再收新任务，队列任务丢弃并返回，正在执行的发中断）。
 * 状态只向前不回退，保证关闭语义可推理。</p>
 */
public class MyThreadPool {

    /** 拒绝策略：池与队列都满（或已关闭）时怎么办。没有万能选项，取决于任务能否丢、调用方能否等。 */
    public enum RejectionPolicy {
        /** 抛 RejectedExecutionException：让调用方立刻知道失败，适合不能丢任务、要快速失败的场景。 */
        ABORT,
        /** 调用方线程亲自执行：相当于对提交方限流（它忙着执行就没法继续提交），适合不能丢又能接受变慢的场景。 */
        CALLER_RUNS,
        /** 静默丢弃：适合可丢的日志/埋点类任务，但丢了无声无息，排查时最坑，慎用。 */
        DISCARD
    }

    public enum State { RUNNING, SHUTDOWN, STOP }

    private final int corePoolSize;
    private final int maximumPoolSize;
    private final long keepAliveMillis;
    private final BoundedBlockingQueue<Runnable> workQueue;
    private final RejectionPolicy rejectionPolicy;

    private volatile State state = State.RUNNING;
    private final AtomicInteger workerCount = new AtomicInteger(0);
    private final AtomicLong completedTaskCount = new AtomicLong(0);
    private final Set<Thread> workers = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicInteger threadSeq = new AtomicInteger(0);

    public MyThreadPool(int corePoolSize, int maximumPoolSize, int queueCapacity,
                        long keepAliveMillis, RejectionPolicy rejectionPolicy) {
        if (corePoolSize < 0 || maximumPoolSize <= 0 || maximumPoolSize < corePoolSize
                || queueCapacity <= 0 || keepAliveMillis < 0) {
            throw new IllegalArgumentException("参数非法: core=" + corePoolSize
                    + " max=" + maximumPoolSize + " queue=" + queueCapacity);
        }
        this.corePoolSize = corePoolSize;
        this.maximumPoolSize = maximumPoolSize;
        this.keepAliveMillis = keepAliveMillis;
        this.workQueue = new BoundedBlockingQueue<>(queueCapacity);
        this.rejectionPolicy = rejectionPolicy;
    }

    /** 提交任务（无返回值版）。 */
    public void execute(Runnable task) {
        if (task == null) {
            throw new NullPointerException("task 不能为 null");
        }
        if (state != State.RUNNING) {
            reject(task);
            return;
        }
        // 第一步：未达核心数，直接开新线程
        if (workerCount.get() < corePoolSize && addWorker(task)) {
            return;
        }
        // 第二步：入队。入队后要复查状态——可能刚入队池就 shutdown 了，
        // 且若此时一个工作线程都没有（如 core=0），要补一个来消费
        if (workQueue.offer(task)) {
            if (state != State.RUNNING && workQueue.poll() == task) {
                reject(task); // 已关闭且任务还没被取走：撤回并按策略处理
            } else if (workerCount.get() == 0) {
                addWorker(null);
            }
            return;
        }
        // 第三步：队列满，未达最大数则扩容
        if (workerCount.get() < maximumPoolSize && addWorker(task)) {
            return;
        }
        // 第四步：拒绝
        reject(task);
    }

    /** 提交任务（有返回值版）：用 FutureTask 包装，异常也封在 Future 里而非丢在工作线程。 */
    public <T> Future<T> submit(Callable<T> task) {
        FutureTask<T> future = new FutureTask<>(task);
        execute(future);
        return future;
    }

    public Future<?> submit(Runnable task) {
        FutureTask<Void> future = new FutureTask<>(task, null);
        execute(future);
        return future;
    }

    private void reject(Runnable task) {
        switch (rejectionPolicy) {
            case ABORT -> throw new RejectedExecutionException(
                    "线程池已满或已关闭: state=" + state + " workers=" + workerCount.get()
                            + " queueSize=" + workQueue.size());
            case CALLER_RUNS -> {
                // 已关闭时不能再在调用方执行（违背关闭语义），与 JDK 一致直接丢弃
                if (state == State.RUNNING) {
                    task.run();
                }
            }
            case DISCARD -> {
                // 静默丢弃：什么都不做，这正是它危险的地方
            }
        }
    }

    /** 新建工作线程。先 CAS 占名额再启动，避免并发 execute 时超发线程。 */
    private boolean addWorker(Runnable firstTask) {
        for (;;) {
            int count = workerCount.get();
            if (count >= maximumPoolSize) {
                return false;
            }
            if (workerCount.compareAndSet(count, count + 1)) {
                break;
            }
        }
        Thread worker = new Thread(() -> runWorker(firstTask),
                "my-pool-" + threadSeq.incrementAndGet());
        workers.add(worker);
        worker.start();
        return true;
    }

    private void runWorker(Runnable firstTask) {
        Runnable task = firstTask;
        try {
            while (task != null || (task = getTask()) != null) {
                try {
                    task.run();
                } catch (Throwable t) {
                    // 任务异常不能杀死工作线程：吞掉并继续（submit 的异常已封进 Future，
                    // execute 的异常在这里被吞正是它"无声失败"的来源，生产代码应打日志/上报）
                } finally {
                    completedTaskCount.incrementAndGet();
                    task = null;
                }
            }
        } finally {
            workers.remove(Thread.currentThread());
            workerCount.decrementAndGet();
        }
    }

    /**
     * 取下一个任务；返回 null 表示本线程应退出：
     * STOP 立即退出；SHUTDOWN 且队列排空后退出；
     * 非核心线程空闲超过 keepAlive 退出（核心线程默认常驻）。
     * 用 poll 超时而非 take 死等，是为了周期性醒来复查状态——
     * 否则 shutdown 后空闲线程永远等不到任务也退不掉。
     */
    private Runnable getTask() {
        for (;;) {
            if (state == State.STOP) {
                return null;
            }
            boolean excess = workerCount.get() > corePoolSize;
            try {
                Runnable task = workQueue.poll(excess ? keepAliveMillis : 100, TimeUnit.MILLISECONDS);
                if (task != null) {
                    return task;
                }
                if (state == State.SHUTDOWN && workQueue.size() == 0) {
                    return null;
                }
                if (excess && workerCount.get() > corePoolSize) {
                    return null; // 空闲超时且仍超编：回收这个非核心线程
                }
            } catch (InterruptedException e) {
                // shutdownNow 用中断叫醒等任务的线程；醒来后回到循环头按状态决定去留
                if (state == State.STOP) {
                    return null;
                }
            }
        }
    }

    /** 优雅关闭：不再接收新任务，已入队的执行完，工作线程随后退出。 */
    public void shutdown() {
        if (state == State.RUNNING) {
            state = State.SHUTDOWN;
        }
    }

    /** 立即关闭：丢弃队列中未执行的任务并返回它们，正在执行的线程收到中断（任务需配合响应中断）。 */
    public List<Runnable> shutdownNow() {
        state = State.STOP;
        List<Runnable> drained = new ArrayList<>();
        Runnable r;
        while ((r = workQueue.poll()) != null) {
            drained.add(r);
        }
        for (Thread w : workers) {
            w.interrupt();
        }
        return drained;
    }

    /** 等待池完全终止（已关闭且所有工作线程退出），超时返回 false。 */
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            if (state != State.RUNNING && workerCount.get() == 0) {
                return true;
            }
            Thread.sleep(5);
        }
        return state != State.RUNNING && workerCount.get() == 0;
    }

    public State getState() {
        return state;
    }

    public boolean isShutdown() {
        return state != State.RUNNING;
    }

    public int getPoolSize() {
        return workerCount.get();
    }

    public int getQueueSize() {
        return workQueue.size();
    }

    public long getCompletedTaskCount() {
        return completedTaskCount.get();
    }
}
