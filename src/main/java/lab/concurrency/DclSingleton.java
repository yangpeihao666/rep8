package lab.concurrency;

/**
 * 双重检查锁定（Double-Checked Locking）单例：volatile + 两次判空 + synchronized。
 *
 * <p>为什么需要双重检查：只在 synchronized 外判空，多线程可能同时看到 null
 * 然后排队依次各创建一个；只在锁内判空（每次 getInstance 都加锁），
 * 单例建好后每次调用还要抢锁，高并发下纯属浪费。双重检查让"已创建"
 * 成为无锁快路径，只在首次创建的竞争窗口里加锁。</p>
 *
 * <p>为什么 instance 必须 volatile（本题眼）：new DclSingleton() 不是原子操作，
 * 编译后大致三步：①分配内存 ②执行构造器初始化 ③把引用赋给 instance。
 * JVM 允许指令重排，可能变成 ①③②：引用先非空、对象却还没初始化完。
 * 此时另一个线程走快路径看到 instance != null，直接拿走一个半成品对象，
 * 字段全是默认值。volatile 禁止这种重排（写屏障保证构造完成先于引用发布），
 * 且保证引用写入对其他线程可见。少了 volatile，DCL 在 Java 5 之前的内存模型下
 * 甚至根本不成立——这是当年著名的"双重检查锁定失效"问题。</p>
 *
 * <p>替代方案：静态内部类（Holder）靠类加载锁保证单例，写法更简单且天然线程安全；
 * 枚举单例还能防反射/反序列化破坏。DCL 的价值在于可传参懒加载，面试主要考 volatile 那一问。</p>
 */
public class DclSingleton {

    private static volatile DclSingleton instance;

    /** 模拟一个需要在构造中初始化的字段：半成品对象上它会是 0。 */
    private final int value;

    private DclSingleton() {
        this.value = 42;
    }

    public static DclSingleton getInstance() {
        DclSingleton local = instance; // 先读到局部变量：少读一次 volatile（volatile 读有屏障成本）
        if (local == null) {           // 第一重检查：已创建则无锁返回（绝大多数调用走这里）
            synchronized (DclSingleton.class) {
                local = instance;
                if (local == null) {   // 第二重检查：等锁期间可能已被别人创建
                    local = new DclSingleton();
                    instance = local;  // volatile 写：保证构造完成在引用发布之前
                }
            }
        }
        return local;
    }

    public int value() {
        return value;
    }
}
