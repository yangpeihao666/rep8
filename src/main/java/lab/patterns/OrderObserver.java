package lab.patterns;

import java.util.ArrayList;
import java.util.List;

/**
 * 观察者模式。场景：订货系统订单创建后，ERP 要扣库存、财务要记应收、门户要发通知——
 * 订货系统不该逐个调用它们（耦合 + 新增下游要改订货代码），而是发一个事件，谁关心谁订阅。
 *
 * <p>这正是五系统间"事件驱动"的雏形：进程内观察者 → 跨系统就升级为消息队列
 * （Kafka 的订单事件 topic），模式不变、媒介变了。Spring 的 ApplicationEvent 也是它。
 *
 * <p>设计要点：单个监听器抛异常不能拖垮其他监听器和发布者（隔离失败、收集后报告）；
 * 事件对象不可变（record），避免监听器之间互相改数据。
 *
 * <p><b>何时不用</b>：下游只有一个且流程是强顺序的（必须扣完库存才能下一步），
 * 直接调用更清楚，事件反而让流程"看不见"、难追踪。观察者适合"一对多、弱耦合、
 * 下游增减频繁"；强一致性流程不要用它（要用事务/编排）。
 */
public final class OrderObserver {

    private OrderObserver() {}

    public enum OrderEventType { CREATED, PAID, CANCELLED }

    /** 订单事件（不可变）。金额用分。 */
    public record OrderEvent(OrderEventType type, String orderNo, long amountCents) {}

    @FunctionalInterface
    public interface OrderListener {
        void onEvent(OrderEvent event);
        default String name() { return getClass().getSimpleName(); }
    }

    /** 事件总线（进程内版）：注册 + 发布。 */
    public static final class OrderEventBus {
        private final List<OrderListener> listeners = new ArrayList<>();

        public OrderEventBus register(OrderListener listener) {
            listeners.add(listener);
            return this;
        }

        /** 发布事件；返回失败的监听器名单（成功的不受影响）。 */
        public List<String> publish(OrderEvent event) {
            List<String> failures = new ArrayList<>();
            for (OrderListener listener : listeners) {
                try {
                    listener.onEvent(event);
                } catch (RuntimeException e) {
                    // 隔离：财务记账失败不该阻止库存扣减；失败要暴露出来而不是吞掉
                    failures.add(listener.name() + ": " + e.getMessage());
                }
            }
            return failures;
        }

        public int listenerCount() { return listeners.size(); }
    }

    // 三个下游监听器（真实系统里分别在 ERP/财务/门户进程中，靠 MQ 接收）
    public static final class InventoryListener implements OrderListener {
        private int deductedOrders;
        public void onEvent(OrderEvent e) {
            if (e.type() == OrderEventType.CREATED) deductedOrders++;
        }
        public int deductedOrders() { return deductedOrders; }
    }

    public static final class FinanceListener implements OrderListener {
        private long receivableCents;
        public void onEvent(OrderEvent e) {
            if (e.type() == OrderEventType.CREATED) receivableCents += e.amountCents();
            if (e.type() == OrderEventType.CANCELLED) receivableCents -= e.amountCents();
        }
        public long receivableCents() { return receivableCents; }
    }

    public static final class NotificationListener implements OrderListener {
        private final List<String> messages = new ArrayList<>();
        public void onEvent(OrderEvent e) {
            messages.add("订单 " + e.orderNo() + " 状态: " + e.type());
        }
        public List<String> messages() { return List.copyOf(messages); }
    }

    public static void main(String[] args) {
        InventoryListener inventory = new InventoryListener();
        FinanceListener finance = new FinanceListener();
        NotificationListener notify = new NotificationListener();
        OrderEventBus bus = new OrderEventBus()
                .register(inventory).register(finance).register(notify);
        bus.publish(new OrderEvent(OrderEventType.CREATED, "ORD-1001", 125_00));
        bus.publish(new OrderEvent(OrderEventType.PAID, "ORD-1001", 125_00));
        System.out.println("ERP扣库存订单数=" + inventory.deductedOrders()
                + " 财务应收(分)=" + finance.receivableCents());
        System.out.println("门户通知: " + notify.messages());
    }
}
