package lab.level3.distributed;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 分库分表路由模拟（L3）：hash 路由 / range 路由 / 扩容迁移 / 跨分片查询。
 *
 * <p>先问为什么分：单表行数（经验值 500万~2000万）或单库连接/IO 到顶。
 * 分之前先想清楚分片键——选错了后面全是跨分片查询。餐饮集团场景：
 * 订单按门店/区域分（查询天然带门店），还是按订单号 hash 分（均匀但
 * 按门店查要扫全部分片）？答案取决于最高频的查询长什么样。
 *
 * <p>两种路由对照：
 * <pre>
 * hash 路由    shard = hash(key) % N    分布均匀、防热点；范围查询要扫全部分片；
 *                                        扩容 N 变 → 几乎全部数据要迁移（见迁移模拟）
 * range 路由   按 key 区间切             范围查询只打一个分片、扩容只搬一段；
 *                                        热点风险（新数据全进最后一个分片，如按时间分）
 * </pre>
 * 扩容解法：预分片（先分 1024 个逻辑分片再映射到物理库，扩容只搬逻辑片）、
 * 一致性哈希（L1 学过，迁移量 ~1/N）、双写迁移（新旧并行写、校验后切读）。
 * 跨分片查询：scatter-gather——各分片查一遍再内存归并；分页是重灾区
 * （每分片都要取 offset+limit 条再归并，深分页成本爆炸，解法是
 * 禁止深分页/游标分页/冗余一份按另一维度分的表）。
 * 全局 ID 也要配套：自增主键在分片下撞车，用雪花 ID（L1）或号段模式。
 */
public class ShardingRouter {

    /** hash 路由：均匀但扩容迁移量大。 */
    public static int hashRoute(long key, int shardCount) {
        return (int) (Math.floorMod(Long.hashCode(key * 0x9E3779B97F4A7C15L), shardCount));
    }

    /** range 路由：区间表（起始 key → 分片号），TreeMap 地板查询。 */
    public static class RangeRouter {
        private final TreeMap<Long, Integer> ranges = new TreeMap<>();

        public RangeRouter addRange(long fromInclusive, int shard) {
            ranges.put(fromInclusive, shard);
            return this;
        }

        public int route(long key) {
            Map.Entry<Long, Integer> e = ranges.floorEntry(key);
            if (e == null) throw new IllegalArgumentException("key 小于最小区间: " + key);
            return e.getValue();
        }
    }

    /**
     * 扩容迁移模拟：N → M 个分片时，hash 路由下有多少比例的 key 要搬家。
     * %N 变 %M 的迁移率接近 1 - 1/M 量级，这就是"预分片/一致性哈希"的存在理由。
     */
    public static double migrationRatio(int fromShards, int toShards, int sampleKeys) {
        int moved = 0;
        for (long key = 0; key < sampleKeys; key++) {
            if (hashRoute(key, fromShards) != hashRoute(key, toShards)) moved++;
        }
        return (double) moved / sampleKeys;
    }

    /** 预分片：key → 逻辑分片（固定 1024）→ 物理库。扩容只重映射逻辑片，数据搬运按片走。 */
    public static class PreShardedRouter {
        private final int logicalShards;
        private final int[] logicalToPhysical;

        public PreShardedRouter(int logicalShards, int physicalCount) {
            this.logicalShards = logicalShards;
            this.logicalToPhysical = new int[logicalShards];
            for (int i = 0; i < logicalShards; i++) {
                logicalToPhysical[i] = i % physicalCount;
            }
        }

        public int route(long key) {
            int logical = hashRoute(key, logicalShards);
            return logicalToPhysical[logical];
        }

        /** 扩容到 newPhysicalCount：返回需要搬运的逻辑分片数（其余原地不动）。 */
        public int expandTo(int newPhysicalCount) {
            int moved = 0;
            for (int i = 0; i < logicalShards; i++) {
                int target = i % newPhysicalCount;
                if (target != logicalToPhysical[i]) {
                    logicalToPhysical[i] = target;
                    moved++;
                }
            }
            return moved;
        }
    }

    /** 一条订单记录（分片存储模拟）。 */
    public record Order(long id, long shopId, long amount) {
    }

    /**
     * 跨分片查询模拟：按金额排序取全局 TopN（scatter-gather）。
     * 每分片先取自己的 TopN，再归并——注意分页场景每分片要取 offset+limit，
     * 这是跨分片深分页贵的根源。
     */
    public static List<Order> crossShardTopN(Map<Integer, List<Order>> shards, int topN) {
        List<Order> candidates = new ArrayList<>();
        for (List<Order> shard : shards.values()) {
            shard.stream()
                    .sorted(Comparator.comparingLong(Order::amount).reversed())
                    .limit(topN)
                    .forEach(candidates::add);
        }
        return candidates.stream()
                .sorted(Comparator.comparingLong(Order::amount).reversed())
                .limit(topN)
                .toList();
    }

    /** 按分片键写入并统计分布均匀度（hash 路由应接近均分）。 */
    public static Map<Integer, Integer> distribution(int shardCount, int keys) {
        Map<Integer, Integer> dist = new HashMap<>();
        for (long key = 0; key < keys; key++) {
            dist.merge(hashRoute(key, shardCount), 1, Integer::sum);
        }
        return dist;
    }

    public static void main(String[] args) {
        System.out.println("hash 路由 4 分片分布(10000 key): " + distribution(4, 10_000));
        System.out.printf("扩容 4→8 分片迁移比例: %.1f%%%n", migrationRatio(4, 8, 10_000) * 100);
        PreShardedRouter pre = new PreShardedRouter(1024, 4);
        System.out.println("预分片 1024 逻辑片，物理 4→8 需搬逻辑片: " + pre.expandTo(8) + "/1024");
        RangeRouter range = new RangeRouter().addRange(0, 0).addRange(1_000_000, 1).addRange(2_000_000, 2);
        System.out.println("range 路由 key=1_500_000 → 分片 " + range.route(1_500_000));
    }
}
