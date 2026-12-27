package lab.concurrency;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * ThreadLocal 演示：每线程一份独立副本，互不干扰。
 *
 * <p>原理：ThreadLocal 本身不存数据，数据存在每个 Thread 对象自己的
 * ThreadLocalMap 里，key 是 ThreadLocal 实例（弱引用），value 是副本。
 * 所以 get/set 本质是"拿当前线程的 map 按自己这个 key 存取"，
 * 天然线程隔离，无需加锁。典型用途：SimpleDateFormat（非线程安全）、
 * 请求上下文（traceId、当前用户）在调用链中透传，避免层层传参。</p>
 *
 * <p>泄漏问题（必考）：ThreadLocalMap 的 key 是弱引用，ThreadLocal 对象被回收后
 * key 变 null，但 value 是强引用，只要线程还活着 value 就回收不掉。
 * 线程池里线程长期存活、反复复用，于是：① value 内存泄漏；
 * ② 更隐蔽的是串话——上一个请求 set 的用户上下文没清，下一个请求复用同一线程
 * 直接读到别人的数据，是真实发生过的安全事故。
 * 对策：用完必须 remove()，且写在 finally 里保证异常路径也清。
 * 另外在 Web 容器里 value 若引用了 WebApp 的类，还会钉住整个 ClassLoader 无法卸载。</p>
 */
public class ThreadLocalDemo {

    /** 每线程一个 SimpleDateFormat：它内部有共享 Calendar，多线程共用会格式化出错。 */
    private static final ThreadLocal<SimpleDateFormat> FORMAT =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss"));

    /** 模拟请求上下文（如当前登录用户）。 */
    private static final ThreadLocal<String> CURRENT_USER = new ThreadLocal<>();

    public static String formatNow() {
        return FORMAT.get().format(new Date());
    }

    public static void setCurrentUser(String user) {
        CURRENT_USER.set(user);
    }

    public static String getCurrentUser() {
        return CURRENT_USER.get();
    }

    /** 用完必须清理：见类注释的泄漏/串话问题。 */
    public static void clearCurrentUser() {
        CURRENT_USER.remove();
    }

    public static void main(String[] args) throws InterruptedException {
        setCurrentUser("alice");
        System.out.println("主线程 currentUser=" + getCurrentUser() + "，时间=" + formatNow());

        Thread child = new Thread(() -> {
            // 子线程有自己的 ThreadLocalMap，看不到主线程的 alice（InheritableThreadLocal 才能继承）
            System.out.println("子线程 currentUser=" + getCurrentUser() + "（隔离，互不干扰）");
            setCurrentUser("bob");
            System.out.println("子线程 set 后 currentUser=" + getCurrentUser());
            clearCurrentUser();
            System.out.println("子线程 remove 后 currentUser=" + getCurrentUser());
        });
        child.start();
        child.join();

        System.out.println("主线程 currentUser 仍是=" + getCurrentUser() + "（没被子线程污染）");
        try {
            // 模拟业务处理
        } finally {
            clearCurrentUser(); // finally 里 remove：异常路径也不能漏清
        }
        System.out.println("主线程 finally remove 后 currentUser=" + getCurrentUser());
    }
}
