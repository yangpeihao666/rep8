package lab.level2.future;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * CompletableFuture 编排（L2）：把"下单后并行查库存/算价/查会员，再串行落单"
 * 这种五系统日常编排写对。四个要点，面试全是坑：
 *
 * <ol>
 *   <li><b>串行用 thenCompose，不要 thenApply 套 Future</b>：thenApply 返回
 *       CompletableFuture&lt;CompletableFuture&lt;T&gt;&gt; 嵌套娃；thenCompose 相当于
 *       flatMap，自动摊平。thenApply 用于同步变换，thenCompose 用于下一步也是异步。</li>
 *   <li><b>并行用 allOf / anyOf</b>：allOf 等全部完成（结果要自己从各 future 取），
 *       anyOf 任一完成即完成（竞速多渠道查价）。allOf 本身不聚合结果、也不短路：
 *       一个失败，allOf 要等其余都结束才以异常完成。</li>
 *   <li><b>异常三件套区别</b>（本类有对照演示）：
 *       exceptionally——只在异常时触发，能给兜底值，相当于 catch；
 *       handle——成功失败都触发，能改结果也能改异常，相当于 try-catch 二合一；
 *       whenComplete——成功失败都触发，但<b>不能改结果</b>，只适合打日志/埋点，
 *       且它自己抛异常会被原异常盖住（原异常优先）。</li>
 *   <li><b>超时</b>：orTimeout 到时以 TimeoutException 异常完成（Java 9+）；
 *       completeOnTimeout 到时给默认值正常完成。注意 orTimeout 只让 Future
 *       完成，<b>不中断</b>底层任务——任务还在线程池里跑，治理靠任务自己感知。</li>
 * </ol>
 * 还有一个生产大坑：supplyAsync 不传线程池就用 ForkJoinPool.commonPool，
 * 它是全 JVM 共享的，阻塞 IO 塞进去会饿死其他并行流/异步任务。业务代码必须传自己的池。
 */
public class FutureOrchestration {

    /** 业务线程池：显式传入，绝不蹭 commonPool（理由见类注释）。 */
    private final ExecutorService pool;

    public FutureOrchestration(ExecutorService pool) {
        this.pool = pool;
    }

    public static ExecutorService newBusinessPool() {
        return Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "future-lab");
            t.setDaemon(true);
            return t;
        });
    }

    /** 串行：查会员等级 →（依赖上一步）按等级算折扣价。thenCompose 摊平嵌套。 */
    public CompletableFuture<Integer> serialPrice(String memberId, int basePrice) {
        return CompletableFuture.supplyAsync(() -> memberLevel(memberId), pool)
                .thenCompose(level -> CompletableFuture.supplyAsync(
                        () -> basePrice * (100 - level * 5) / 100, pool));
    }

    private int memberLevel(String memberId) {
        return memberId.startsWith("VIP") ? 3 : 1; // 模拟远程查询
    }

    /** 并行：库存、价格、优惠券三路并发，allOf 汇合后组装。 */
    public CompletableFuture<String> parallelCheck(List<Supplier<String>> checks) {
        List<CompletableFuture<String>> futures = checks.stream()
                .map(c -> CompletableFuture.supplyAsync(c, pool))
                .toList();
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(v -> String.join(" | ",
                        futures.stream().map(CompletableFuture::join).toList()));
    }

    /** 任一完成：多渠道查价竞速，谁先回用谁（anyOf）。 */
    public CompletableFuture<Object> fastestQuote(List<Supplier<String>> channels) {
        CompletableFuture<?>[] futures = channels.stream()
                .map(c -> CompletableFuture.supplyAsync(c, pool))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.anyOf(futures);
    }

    /**
     * 异常三件套对照：同一个失败源，分别挂三种处理，返回值语义完全不同。
     * 返回 [exceptionally结果, handle结果, whenComplete结果或异常标记]。
     */
    public List<String> exceptionTrio() {
        Supplier<CompletableFuture<String>> failing = () ->
                CompletableFuture.supplyAsync(() -> {
                    throw new IllegalStateException("库存服务超时");
                }, pool);

        String byExceptionally = failing.get()
                .exceptionally(ex -> "兜底:默认库存") // 只在异常时走，给兜底值
                .join();

        String byHandle = failing.get()
                .handle((ok, ex) -> ex == null ? ok : "handle兜底:" + rootCause(ex).getMessage())
                .join(); // 成功失败都走，能改结果

        String byWhenComplete;
        try {
            byWhenComplete = failing.get()
                    .whenComplete((ok, ex) -> { /* 只观察：打日志/埋点，改不了结果 */ })
                    .join();
        } catch (Exception e) {
            byWhenComplete = "whenComplete不兜底,异常照常抛出:" + rootCause(e).getMessage();
        }
        return List.of(byExceptionally, byHandle, byWhenComplete);
    }

    /** 超时异常完成：orTimeout。底层任务不会被中断，只是 Future 先以异常结束。 */
    public CompletableFuture<String> withTimeout(Supplier<String> slow, long timeoutMs) {
        return CompletableFuture.supplyAsync(slow, pool)
                .orTimeout(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** 超时给默认值：completeOnTimeout，适合"查不到推荐就给默认推荐"这类降级。 */
    public CompletableFuture<String> withTimeoutDefault(Supplier<String> slow, long timeoutMs, String fallback) {
        return CompletableFuture.supplyAsync(slow, pool)
                .completeOnTimeout(fallback, timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** CompletableFuture 会把异常包成 CompletionException，取根因要解包。 */
    static Throwable rootCause(Throwable t) {
        while ((t instanceof java.util.concurrent.CompletionException
                || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    public static void main(String[] args) throws Exception {
        ExecutorService pool = newBusinessPool();
        FutureOrchestration orch = new FutureOrchestration(pool);
        System.out.println("串行算价 VIP 100元 -> " + orch.serialPrice("VIP-001", 100).join());
        System.out.println("并行检查 -> " + orch.parallelCheck(List.of(
                () -> "库存充足", () -> "价格已锁", () -> "券可用")).join());
        System.out.println("异常三件套 -> " + orch.exceptionTrio());
        try {
            orch.withTimeout(() -> {
                sleep(500);
                return "慢结果";
            }, 100).join();
        } catch (Exception e) {
            System.out.println("orTimeout -> " + rootCause(e).getClass().getSimpleName()
                    + "（底层任务仍在跑，只是 Future 先结束了）");
        }
        System.out.println("completeOnTimeout -> " + orch.withTimeoutDefault(() -> {
            sleep(500);
            return "慢结果";
        }, 100, "默认推荐").join());
        pool.shutdownNow();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
