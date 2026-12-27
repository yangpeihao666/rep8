package lab.springmini.tx;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 迷你事务管理器：不接真实数据库，只演示传播行为的状态机。
 * <p>
 * 核心思想和真实 Spring 一致：<b>事务上下文绑定在当前线程上</b>
 * （Spring 用 TransactionSynchronizationManager 里的 ThreadLocal，
 * 数据库连接也是这样绑定的）。所以同一线程内的嵌套调用能「看见」外层事务，
 * REQUIRED 才能加入；换个线程就看不见了——这也是 @Async 方法里事务不传递的原因。
 * <p>
 * REQUIRES_NEW 的「挂起」在这里用栈实现：把当前上下文压栈、新建一个，
 * 内层结束后再弹栈恢复。真实实现挂起的是数据库连接等资源，原理相同。
 * <p>
 * 所有状态变化都记进 {@link #events()}，方便打印观察和测试断言。
 */
public class TxManager {

    /** 一次物理事务的上下文。 */
    public static final class TxContext {
        private final String id;
        private boolean rollbackOnly;

        private TxContext(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public boolean isRollbackOnly() {
            return rollbackOnly;
        }
    }

    /** 线程绑定的事务栈：栈顶是当前事务，栈里下面的是被 REQUIRES_NEW 挂起的。 */
    private final ThreadLocal<Deque<TxContext>> stack = ThreadLocal.withInitial(ArrayDeque::new);
    private final AtomicInteger sequence = new AtomicInteger();
    private final List<String> events = Collections.synchronizedList(new ArrayList<>());

    /** 当前线程正在执行的事务，没有则返回 null。 */
    public TxContext current() {
        return stack.get().peek();
    }

    public boolean isActive() {
        return current() != null;
    }

    /** 状态事件流水，如 BEGIN tx-1 / JOIN tx-1 / SUSPEND tx-1 / COMMIT tx-1。 */
    public List<String> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    /** 手动把当前事务标记为只能回滚（对应 Spring 的 setRollbackOnly）。 */
    public void setRollbackOnly() {
        TxContext ctx = current();
        if (ctx == null) {
            throw new IllegalStateException("当前线程没有活动事务，无法标记 rollbackOnly");
        }
        if (!ctx.rollbackOnly) {
            ctx.rollbackOnly = true;
            events.add("MARK_ROLLBACK_ONLY " + ctx.id);
        }
    }

    public void execute(Propagation propagation, Runnable work) {
        execute(propagation, () -> {
            work.run();
            return null;
        });
    }

    /**
     * 按传播行为执行一段工作，相当于 Spring 事务拦截器做的事：
     * 决定加入/新建/挂起，正常返回则提交（或参与者正常退出），抛异常则回滚（或标记）。
     */
    public <T> T execute(Propagation propagation, Supplier<T> work) {
        TxContext existing = current();
        if (propagation == Propagation.REQUIRED && existing != null) {
            // 加入现有事务：不新建、不提交，成败与外层绑在一起。
            events.add("JOIN " + existing.id);
            try {
                return work.get();
            } catch (RuntimeException | Error e) {
                // 关键细节：参与者抛异常时不直接回滚（它没这个权力），
                // 而是把整个事务标记 rollbackOnly。哪怕外层 catch 吞掉异常想提交，
                // 提交时也会发现标记而回滚——这是 REQUIRED 最容易踩的坑。
                setRollbackOnly();
                throw e;
            }
        }
        if (propagation == Propagation.REQUIRES_NEW && existing != null) {
            events.add("SUSPEND " + existing.id);
        }
        // 走到这里：REQUIRED 且无现有事务（新建），或 REQUIRES_NEW（挂起后新建）。
        TxContext ctx = new TxContext("tx-" + sequence.incrementAndGet());
        stack.get().push(ctx);
        events.add("BEGIN " + ctx.id);
        boolean finished = false; // 本事务是否已记录 COMMIT/ROLLBACK，避免重复记
        try {
            T result = work.get();
            if (ctx.rollbackOnly) {
                events.add("ROLLBACK " + ctx.id);
                finished = true;
                throw new UnexpectedRollbackException(
                        "事务 " + ctx.id + " 已被标记 rollbackOnly，提交改为回滚");
            }
            events.add("COMMIT " + ctx.id);
            finished = true;
            return result;
        } catch (RuntimeException | Error e) {
            if (!finished) {
                events.add("ROLLBACK " + ctx.id);
            }
            throw e;
        } finally {
            stack.get().pop();
            if (propagation == Propagation.REQUIRES_NEW && existing != null) {
                events.add("RESUME " + existing.id);
            }
            if (stack.get().isEmpty()) {
                stack.remove(); // 避免线程池复用时 ThreadLocal 残留
            }
        }
    }
}
