package lab.concurrency;

/**
 * volatile 可见性演示：一个线程改标志，另一个线程能不能"看见"。
 *
 * <p>为什么普通变量可能看不见：每个 CPU 核有自己的缓存，JIT 还可能把
 * 循环里读变量优化成"只读一次存寄存器"（它假设单线程语义下值不变）。
 * 于是主线程把 plainFlag 改成 false，工作线程却可能永远读到旧的 true，
 * 死循环。volatile 禁止这种优化并强制读写走主内存（配合内存屏障），
 * 保证一个线程的写对其他线程的后续读可见。</p>
 *
 * <p>volatile 只保证可见性与有序性，不保证原子性：
 * volatile int count; count++ 仍是读-改-写三步，多线程下照样丢更新，
 * 要用 AtomicInteger 或加锁。这是面试最常见的追问点。</p>
 *
 * <p>开关设计：{@link #runDemo(boolean)} 带超时等待，普通变量版即使死循环
 * 也只等 2 秒就返回 false，且工作线程是守护线程，不会拖死测试/JVM。
 * main 默认只跑 volatile 版（必停）；传参 plain 可体验普通版的"可能不停"
 * （是否复现取决于 JIT 是否恰好做了优化，不保证每次都死循环——
 * 这正是并发 bug 最阴险的地方：测不出来不等于不存在）。</p>
 */
public class VolatileDemo {

    private static volatile boolean volatileRunning = true;
    private static boolean plainRunning = true;

    /**
     * 启动自旋线程读标志，100ms 后主线程把标志置 false，观察它能否停下。
     *
     * @param useVolatile true 用 volatile 标志，false 用普通标志
     * @return 工作线程是否在超时内观察到变化并退出
     */
    public static boolean runDemo(boolean useVolatile) throws InterruptedException {
        if (useVolatile) {
            volatileRunning = true;
        } else {
            plainRunning = true;
        }
        Thread worker = new Thread(() -> {
            if (useVolatile) {
                while (volatileRunning) {
                    // 自旋等待：故意什么都不做，纯看标志可见性
                }
            } else {
                while (plainRunning) {
                    // JIT 可能把 plainRunning 提升到寄存器，循环里再也不回内存读
                }
            }
        }, "volatile-demo-worker");
        worker.setDaemon(true); // 守护线程：普通版万一死循环，JVM/测试也能正常退出
        worker.start();

        Thread.sleep(100);
        if (useVolatile) {
            volatileRunning = false;
        } else {
            plainRunning = false;
        }
        worker.join(2000); // 超时保护：最多等 2 秒，绝不无限挂死
        return !worker.isAlive();
    }

    public static void main(String[] args) throws InterruptedException {
        boolean plain = args.length > 0 && "plain".equals(args[0]);
        boolean stopped = runDemo(!plain);
        System.out.println((plain ? "普通变量" : "volatile 变量")
                + "：工作线程" + (stopped ? "观察到标志变化，正常退出" : "2 秒内没看见变化（仍在自旋，守护线程随 JVM 退出）"));
    }
}
