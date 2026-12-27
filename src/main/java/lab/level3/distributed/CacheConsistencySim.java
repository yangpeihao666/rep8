package lab.level3.distributed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 缓存一致性方案对照模拟（L3）：用确定性时序脚本把"脏读窗口"演出来并断言。
 *
 * <p>前提共识：缓存与 DB 双写不存在强一致的便宜方案，工程上追求
 * "最终一致 + 脏窗口足够小"。四种方案（面试对照表）：
 * <pre>
 * 方案              流程                          脏窗口来源
 * 先删缓存后更新DB   del cache → update db        删完到更新完之间，读请求把旧值回填缓存，
 *                                                且之后没人再删 → 脏数据长期存在（最差）
 * 先更新DB后删缓存   update db → del cache        更新完到删完之间读到旧缓存（窗口极短）；
 *                                                删失败则长期脏 → 需重试/订阅兜底（主流选择）
 * 延迟双删          del → update db → sleep → del  第二次删清掉窗口期回填的旧值；
 *                                                sleep 时长靠估（读+回填耗时），不优雅但有效
 * 订阅 binlog       update db → Canal 订阅 → del  与业务解耦、删失败可重放；
 *                                                引入中间件与延迟，强一致仍谈不上（大厂主流）
 * </pre>
 * 还有一条铁律：<b>更新缓存不如删除缓存</b>——更新要算新值（并发写互相覆盖、
 * 写了没人读的冷数据浪费），删除是幂等的、让下一次读自然回填。
 * 本类把并发时序拆成可单步执行的脚本，断言每种方案在经典交错下
 * 最终缓存值是新是旧——把"窗口"从口号变成可运行的证据。
 */
public class CacheConsistencySim {

    /** 模拟世界：DB 一行、缓存一格、binlog 队列。 */
    public static class World {
        final Map<String, String> db = new HashMap<>();
        final Map<String, String> cache = new HashMap<>();
        final List<String> binlog = new ArrayList<>(); // 待消费的变更事件（key）
        final List<String> trace = new ArrayList<>();

        public World(String key, String initialValue) {
            db.put(key, initialValue);
            cache.put(key, initialValue);
        }

        /** 读路径：Cache-Aside——先查缓存，未命中查 DB 并回填。 */
        public String read(String key) {
            String v = cache.get(key);
            if (v != null) {
                trace.add("读命中缓存=" + v);
                return v;
            }
            v = db.get(key);
            cache.put(key, v);
            trace.add("读未命中,查DB回填=" + v);
            return v;
        }

        void deleteCache(String key) {
            cache.remove(key);
            trace.add("删缓存");
        }

        void updateDb(String key, String value) {
            db.put(key, value);
            binlog.add(key); // DB 变更必然产生 binlog，这是订阅方案的地基
            trace.add("更新DB=" + value);
        }

        /** Canal 消费一轮 binlog：按 key 删缓存。 */
        void consumeBinlog() {
            for (String key : binlog) {
                cache.remove(key);
                trace.add("binlog订阅删缓存:" + key);
            }
            binlog.clear();
        }
    }

    /**
     * 经典脏交错：写线程删缓存后、更新 DB 前，读线程把旧值回填。
     * 方案=先删后更。返回最终缓存值（旧值 = 脏数据长期存在）。
     */
    public static String deleteFirstDirtyWindow() {
        World w = new World("dish:1", "980");
        w.deleteCache("dish:1");          // 写: 先删缓存
        w.read("dish:1");                 // 读: 未命中 → 查到旧 DB 值 980 → 回填缓存
        w.updateDb("dish:1", "1080");     // 写: 更新 DB
        // 此后没人再删缓存，读到的永远是 980，直到过期
        return w.read("dish:1");
    }

    /**
     * 方案=先更新 DB 后删缓存，同一交错下：读发生在更新前拿到旧值是正常的
     * （那一刻 DB 还是旧的），关键是删缓存发生在更新之后，
     * 窗口期回填的旧值会被这次删除清掉，最终一致。
     */
    public static String updateFirstConverges() {
        World w = new World("dish:1", "980");
        w.deleteCache("dish:1");          // 假设缓存刚过期被淘汰
        w.read("dish:1");                 // 读: 回填旧值 980
        w.updateDb("dish:1", "1080");     // 写: 先更新 DB
        w.deleteCache("dish:1");          // 写: 再删缓存（清掉刚回填的旧值）
        return w.read("dish:1");          // 重新回填新值
    }

    /** 方案=延迟双删：先删后更的脏交错，靠第二次延迟删除收尾。 */
    public static String delayedDoubleDeleteConverges() {
        World w = new World("dish:1", "980");
        w.deleteCache("dish:1");
        w.read("dish:1");                 // 脏回填 980（与 deleteFirst 相同）
        w.updateDb("dish:1", "1080");
        // sleep(读+回填耗时) 后第二次删：把脏值清掉
        w.deleteCache("dish:1");
        return w.read("dish:1");
    }

    /** 方案=订阅 binlog：业务只更新 DB，删除由订阅者异步完成，删失败可重放。 */
    public static String binlogSubscriptionConverges() {
        World w = new World("dish:1", "980");
        w.updateDb("dish:1", "1080");     // 业务只管写 DB
        String duringWindow = w.read("dish:1"); // 订阅未消费前读到旧缓存——窗口存在但有界
        w.consumeBinlog();                // Canal 删缓存
        String after = w.read("dish:1");
        return duringWindow + "->" + after;
    }

    /** 先更新后删的残余风险：删缓存失败且无兜底 → 长期脏。所以生产要配重试队列/binlog。 */
    public static String updateFirstDeleteFails() {
        World w = new World("dish:1", "980");
        w.updateDb("dish:1", "1080");
        // deleteCache 抛异常被吞（Redis 抖动）——没有重试机制时就此脏下去
        return w.read("dish:1");
    }

    public static void main(String[] args) {
        System.out.println("先删后更(经典交错) 最终读到: " + deleteFirstDirtyWindow() + " ← 脏");
        System.out.println("先更后删           最终读到: " + updateFirstConverges());
        System.out.println("延迟双删           最终读到: " + delayedDoubleDeleteConverges());
        System.out.println("订阅binlog         窗口期->收敛: " + binlogSubscriptionConverges());
        System.out.println("先更后删但删失败   最终读到: " + updateFirstDeleteFails() + " ← 需重试兜底");
    }
}
