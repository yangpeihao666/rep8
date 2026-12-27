package lab.dbmw;

import java.util.BitSet;
import java.util.Objects;

/**
 * 布隆过滤器：位数组 + k 个哈希。判断"元素一定不在 / 可能在"。
 *
 * <p>为什么用它：缓存穿透防护（查不存在的 key 先被布隆拦下，不打数据库）、
 * 爬虫 URL 去重、大数据判重——共同点是集合太大放不下全量 key，
 * 而业务能容忍"偶尔误判存在"（误判只是多查一次 DB），不能容忍"误判不存在"。
 * 布隆恰好是这个不对称性：<b>说不在就一定不在，说在可能误判</b>。
 *
 * <p>为什么不能删除：删一个元素要把 k 个位清零，但这些位可能被别的元素共用，
 * 清了会让别的元素被误判为不存在——破坏了上面的不对称性保证。
 * 要删除得用计数布隆（每位变计数器），代价是内存涨几倍。
 *
 * <p>参数怎么定：给定预计元素数 n 和目标误判率 p，
 * 位数 m = -n·ln p / (ln2)²，哈希数 k = (m/n)·ln2。
 * 直觉：位数组约一半是 1 时误判率最低。
 */
public class BloomFilter<T> {

    private final BitSet bits;
    private final int bitSize;
    private final int hashCount;
    private long insertions;

    public BloomFilter(int bitSize, int hashCount) {
        if (bitSize <= 0 || hashCount <= 0) {
            throw new IllegalArgumentException("位数组大小与哈希数必须为正");
        }
        this.bitSize = bitSize;
        this.hashCount = hashCount;
        this.bits = new BitSet(bitSize);
    }

    /** 按预计元素数与目标误判率自动算 m、k（公式见类注释）。 */
    public static <T> BloomFilter<T> create(long expectedInsertions, double falsePositiveRate) {
        if (expectedInsertions <= 0 || falsePositiveRate <= 0 || falsePositiveRate >= 1) {
            throw new IllegalArgumentException("预计元素数须为正，误判率须在 (0,1)");
        }
        double ln2 = Math.log(2);
        int m = (int) Math.ceil(-expectedInsertions * Math.log(falsePositiveRate) / (ln2 * ln2));
        int k = Math.max(1, (int) Math.round((double) m / expectedInsertions * ln2));
        return new BloomFilter<>(m, k);
    }

    public void add(T element) {
        Objects.requireNonNull(element);
        long h1 = hash1(element);
        long h2 = hash2(element);
        for (int i = 0; i < hashCount; i++) {
            bits.set(index(h1, h2, i));
        }
        insertions++;
    }

    /** true = 可能存在（有误判）；false = 一定不存在（无误判）。 */
    public boolean mightContain(T element) {
        Objects.requireNonNull(element);
        long h1 = hash1(element);
        long h2 = hash2(element);
        for (int i = 0; i < hashCount; i++) {
            if (!bits.get(index(h1, h2, i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 双重哈希：只算两个基础哈希，用 h1 + i·h2 生成 k 个位置。
     * 为什么不用 k 个独立哈希函数：算哈希贵，双重哈希在理论上与独立哈希等效
     * （Kirsch-Mitzenmacher 证明），Guava 的布隆过滤器也是这么做的。
     */
    private int index(long h1, long h2, int i) {
        long combined = h1 + (long) i * h2;
        return (int) ((combined & Long.MAX_VALUE) % bitSize);
    }

    /** splitmix64 风格的混合：把 hashCode 打散，避免相邻字符串哈希也相邻导致位聚集。 */
    private long hash1(T element) {
        long z = element.hashCode() + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private long hash2(T element) {
        // 用另一个种子再混一次，并保证非零（h2=0 时 k 个位置全重合，退化成 1 个哈希）
        long z = element.hashCode() * 0x2545F4914F6CDD1DL + 0x123456789ABCDEFL;
        z = (z ^ (z >>> 29)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 32));
        return z == 0 ? 1 : z;
    }

    /** 当前位数组填充率，接近 0.5 时误判率最优，接近 1 说明装过载了。 */
    public double fillRatio() {
        return (double) bits.cardinality() / bitSize;
    }

    /** 理论误判率近似：(1 - e^(-k·n/m))^k。 */
    public double estimatedFalsePositiveRate() {
        double base = 1 - Math.exp(-(double) hashCount * insertions / bitSize);
        return Math.pow(base, hashCount);
    }

    public int bitSize() { return bitSize; }
    public int hashCount() { return hashCount; }
    public long insertions() { return insertions; }

    public static void main(String[] args) {
        BloomFilter<String> filter = BloomFilter.create(10_000, 0.01);
        for (int i = 0; i < 10_000; i++) {
            filter.add("order-" + i);
        }
        int falsePositives = 0;
        int probes = 10_000;
        for (int i = 0; i < probes; i++) {
            if (filter.mightContain("not-exist-" + i)) falsePositives++;
        }
        System.out.println("m=" + filter.bitSize() + " k=" + filter.hashCount()
                + " 填充率=" + String.format("%.3f", filter.fillRatio()));
        System.out.println("实测误判率=" + (double) falsePositives / probes
                + " 理论=" + String.format("%.4f", filter.estimatedFalsePositiveRate()));
        System.out.println("已加入元素必命中: " + filter.mightContain("order-42"));
    }
}
