package lab.patterns;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 单例：全局只有一个实例。场景：门户系统的全局配置、订货系统的单号生成器。
 *
 * <p>两种写法对照：
 * <ul>
 *   <li><b>枚举单例</b>（《Effective Java》推荐）：JVM 保证枚举实例只创建一次，
 *       天然防反射攻击、防反序列化重复创建，代码最短。缺点：不能懒加载传参、不能继承。</li>
 *   <li><b>DCL 双重检查锁</b>：懒加载 + 高并发下只在首次创建时加锁。
 *       关键是 instance 必须 volatile——没有 volatile，指令重排可能让别的线程
 *       拿到"引用已赋值但构造未完成"的半成品对象，这是 DCL 经典面试坑。</li>
 * </ul>
 *
 * <p><b>何时不用</b>：单例本质是全局状态，会让单元测试难以隔离（状态跨测试残留）、
 * 隐藏依赖关系（谁在用看构造器看不出来）。有 Spring 的项目里，
 * 用容器管理的单例 bean（依赖注入）代替手写单例——可替换、可 mock。
 * 手写单例只适合无框架的工具类/配置类。
 */
public final class SingletonDemo {

    private SingletonDemo() {}

    /** 枚举单例：门户全局配置。 */
    public enum PortalConfig {
        INSTANCE;

        private final String systemName = "餐饮集团统一门户";
        private final int sessionTimeoutMinutes = 30;

        public String systemName() { return systemName; }
        public int sessionTimeoutMinutes() { return sessionTimeoutMinutes; }
    }

    /** DCL 单例：订货单号生成器（懒加载演示）。 */
    public static final class OrderNoGenerator {
        // volatile 不可省：禁止"分配内存→赋引用→构造"重排成"赋引用→构造"
        private static volatile OrderNoGenerator instance;
        private final AtomicLong sequence = new AtomicLong(1000);

        private OrderNoGenerator() {}

        public static OrderNoGenerator getInstance() {
            OrderNoGenerator local = instance; // 读一次 volatile 到局部变量，少一次内存屏障
            if (local == null) {
                synchronized (OrderNoGenerator.class) {
                    local = instance;
                    if (local == null) {
                        local = new OrderNoGenerator();
                        instance = local;
                    }
                }
            }
            return local;
        }

        public String nextOrderNo() {
            return "ORD-" + sequence.incrementAndGet();
        }

        /** 仅测试用：重置单例（生产代码不该有这个方法，这正是单例难测的证据）。 */
        static void resetForTest() {
            synchronized (OrderNoGenerator.class) {
                instance = null;
            }
        }
    }

    public static void main(String[] args) {
        System.out.println(PortalConfig.INSTANCE.systemName()
                + " 会话超时=" + PortalConfig.INSTANCE.sessionTimeoutMinutes() + "分钟");
        System.out.println("单号: " + OrderNoGenerator.getInstance().nextOrderNo()
                + ", " + OrderNoGenerator.getInstance().nextOrderNo()
                + " 同一实例? " + (OrderNoGenerator.getInstance() == OrderNoGenerator.getInstance()));
    }
}
