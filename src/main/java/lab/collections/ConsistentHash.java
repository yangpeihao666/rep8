package lab.collections;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 一致性哈希：把节点和 key 都映射到同一个哈希环上，
 * key 归顺时针方向遇到的第一个节点负责。
 *
 * <p>为什么不用 hash(key) % N：节点数 N 一变，几乎所有 key 的归属都变，
 * 缓存瞬间全部失效、数据要全量迁移。一致性哈希下增删一个节点，
 * 只影响环上相邻的一段弧，理论迁移比例约 1/(N+1)（加节点）或 1/N（删节点），
 * 其余 key 纹丝不动——这是分布式缓存（Memcached 客户端分片）、
 * 分库分表、负载均衡的经典解法。</p>
 *
 * <p>虚拟节点：真实节点只放一个点时，环被切得极不均匀，负载倾斜严重，
 * 且删节点时其全部流量压到单个后继节点。给每个真实节点在环上放
 * 上百个虚拟节点（"nodeA#0"、"nodeA#1"……），弧段被打碎混匀，
 * 各节点分到的 key 数趋于均衡，迁移也分散到多个节点。
 * 代价是环上条目变多，但 TreeMap 查找是 O(log(虚拟节点数))，可忽略。</p>
 *
 * <p>哈希函数选 MD5 而非 String.hashCode：需要分布均匀且跨进程稳定
 * （hashCode 虽然 String 的实现是确定的，但 32 位空间太小、分布质量一般；
 * 环上位置用 64 位，碰撞概率可忽略）。MD5 在这里只作散列，不作安全用途。</p>
 */
public class ConsistentHash {

    /** 每个真实节点的默认虚拟节点数。业界常见 100~200：再多均衡收益递减，环却变大。 */
    public static final int DEFAULT_VIRTUAL_NODES = 150;

    /** 哈希环：位置 -> 真实节点名。TreeMap 的 ceilingEntry 正好实现"顺时针找第一个"。 */
    private final TreeMap<Long, String> ring = new TreeMap<>();
    private final int virtualNodesPerNode;
    private int nodeCount;

    public ConsistentHash() {
        this(DEFAULT_VIRTUAL_NODES);
    }

    public ConsistentHash(int virtualNodesPerNode) {
        if (virtualNodesPerNode <= 0) {
            throw new IllegalArgumentException("虚拟节点数必须为正数: " + virtualNodesPerNode);
        }
        this.virtualNodesPerNode = virtualNodesPerNode;
    }

    /** MD5 取前 8 字节拼成 long 作为环上位置。 */
    static long hash(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            long h = 0;
            for (int i = 0; i < 8; i++) {
                h = (h << 8) | (digest[i] & 0xFFL);
            }
            return h;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 不可用", e); // 所有 JDK 都必须提供 MD5，实际不会发生
        }
    }

    /** 加入节点（重复加入同一节点名视为无操作，避免虚拟节点重复计数）。 */
    public void addNode(String node) {
        if (ring.containsValue(node)) {
            return;
        }
        for (int i = 0; i < virtualNodesPerNode; i++) {
            ring.put(hash(node + "#" + i), node);
        }
        nodeCount++;
    }

    /** 移除节点及其全部虚拟节点；节点不存在则无操作。 */
    public void removeNode(String node) {
        boolean removed = false;
        for (int i = 0; i < virtualNodesPerNode; i++) {
            removed |= ring.remove(hash(node + "#" + i)) != null;
        }
        if (removed) {
            nodeCount--;
        }
    }

    /**
     * 查 key 归哪个节点：环上顺时针第一个位置 &gt;= hash(key) 的虚拟节点；
     * 若 key 的 hash 比环上最大位置还大，则绕回环首（这正是"环"的含义）。
     * 环为空返回 null。
     */
    public String getNode(String key) {
        if (ring.isEmpty()) {
            return null;
        }
        Map.Entry<Long, String> entry = ring.ceilingEntry(hash(key));
        if (entry == null) {
            entry = ring.firstEntry();
        }
        return entry.getValue();
    }

    public int nodeCount() {
        return nodeCount;
    }

    public int virtualNodeCount() {
        return ring.size();
    }

    /**
     * Demo：统计增删节点时 key 归属变化比例，
     * 与 hash % N 的"几乎全变"形成对照。
     */
    public static void main(String[] args) {
        int keyCount = 10_000;
        ConsistentHash ch = new ConsistentHash();
        ch.addNode("node-A");
        ch.addNode("node-B");
        ch.addNode("node-C");

        Map<String, String> before = new HashMap<>();
        Map<String, Integer> distribution = new HashMap<>();
        for (int i = 0; i < keyCount; i++) {
            String key = "key-" + i;
            String node = ch.getNode(key);
            before.put(key, node);
            distribution.merge(node, 1, Integer::sum);
        }
        System.out.println("3 节点分布（虚拟节点 " + ch.virtualNodeCount() + " 个）: " + distribution);

        ch.addNode("node-D");
        int movedOnAdd = 0;
        for (int i = 0; i < keyCount; i++) {
            String key = "key-" + i;
            if (!ch.getNode(key).equals(before.get(key))) {
                movedOnAdd++;
            }
        }
        System.out.printf("加入 node-D 后迁移 key: %d / %d = %.2f%%（理论约 1/4 = 25%%）%n",
                movedOnAdd, keyCount, movedOnAdd * 100.0 / keyCount);

        Map<String, String> afterAdd = new HashMap<>();
        for (int i = 0; i < keyCount; i++) {
            afterAdd.put("key-" + i, ch.getNode("key-" + i));
        }
        ch.removeNode("node-B");
        int movedOnRemove = 0;
        for (int i = 0; i < keyCount; i++) {
            String key = "key-" + i;
            if (!ch.getNode(key).equals(afterAdd.get(key))) {
                movedOnRemove++;
            }
        }
        System.out.printf("移除 node-B 后迁移 key: %d / %d = %.2f%%（理论约 1/4 = 25%%，且只应是原属 node-B 的 key）%n",
                movedOnRemove, keyCount, movedOnRemove * 100.0 / keyCount);
    }
}
