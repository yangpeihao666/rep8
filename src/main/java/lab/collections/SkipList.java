package lab.collections;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 跳表（Skip List）：有序链表 + 多层索引，增删查期望 O(log n)。
 *
 * <p>为什么需要它：普通有序链表查找 O(n)；平衡二叉树（红黑树）O(log n)
 * 但实现复杂、旋转变色难写对，且并发下加锁粒度粗。跳表用"随机层高"
 * 代替严格平衡：每个节点以概率 p 晋升一层，高层是低层的稀疏索引，
 * 查找时从最高层出发、能跳多远跳多远、跳不动就下降一层，
 * 期望复杂度 O(log n)，实现却只是链表操作。Redis 的 ZSet、LevelDB、
 * JDK 的 ConcurrentSkipListMap 都用它，核心原因就是实现简单且并发友好
 * （插入只改局部指针，不需要全局旋转）。</p>
 *
 * <p>层高随机：每晋升一层概率 p=1/4（Redis 的选择；1/2 也可以，
 * p 越小索引越稀疏、内存越省但查找步数略增）。随机化使期望高度 O(log n)，
 * 不依赖插入顺序——这正是它与"退化成链表的二叉搜索树"的本质区别。</p>
 *
 * <p>本实现非线程安全，key 不允许为 null 且须可比较（Comparable）。</p>
 */
public class SkipList<K extends Comparable<K>, V> {

    /** 最大层数：p=1/4 时 32 层可索引约 4^32 个节点，实际永远到不了，纯属保险。 */
    private static final int MAX_LEVEL = 32;
    private static final double P = 0.25;

    private static class Node<K, V> {
        final K key;
        V value;
        /** forward[i] = 本节点在第 i 层的后继；数组长度即该节点的层高。 */
        final Node<K, V>[] forward;

        @SuppressWarnings("unchecked")
        Node(K key, V value, int level) {
            this.key = key;
            this.value = value;
            this.forward = new Node[level];
        }
    }

    /** 头哨兵：层高拉满，每层都从它出发查找，避免对空表/首节点特判。 */
    private final Node<K, V> head = new Node<>(null, null, MAX_LEVEL);
    private final Random random;
    private int currentLevel = 1; // 当前实际用到的最高层数（1 起）
    private int size;

    public SkipList() {
        this(new Random());
    }

    /** 注入种子 Random 是为了测试可复现：随机结构测不出确定性结果时先固定种子。 */
    public SkipList(Random random) {
        this.random = random;
    }

    /** 随机层高：抛硬币式晋升，几何分布保证高层节点指数级稀疏。 */
    private int randomLevel() {
        int level = 1;
        while (level < MAX_LEVEL && random.nextDouble() < P) {
            level++;
        }
        return level;
    }

    /**
     * 查找路径记录：update[i] = 第 i 层上"最后一个 key &lt; 目标"的节点。
     * 插入/删除时每一层要改的指针正是 update[i].forward[i]，
     * 所以查找顺带把路径记下来，一次遍历完成定位 + 为修改做准备。
     */
    @SuppressWarnings("unchecked")
    private Node<K, V>[] findPath(K key) {
        Node<K, V>[] update = new Node[MAX_LEVEL];
        Node<K, V> cur = head;
        for (int i = currentLevel - 1; i >= 0; i--) {
            while (cur.forward[i] != null && cur.forward[i].key.compareTo(key) < 0) {
                cur = cur.forward[i];
            }
            update[i] = cur;
        }
        return update;
    }

    /** 放入/更新，返回旧值（不存在返回 null）。 */
    public V put(K key, V value) {
        if (key == null) {
            throw new NullPointerException("SkipList 不允许 null key：无法参与有序比较");
        }
        Node<K, V>[] update = findPath(key);
        Node<K, V> candidate = update[0].forward[0];
        if (candidate != null && candidate.key.compareTo(key) == 0) {
            V old = candidate.value;
            candidate.value = value;
            return old;
        }
        int level = randomLevel();
        if (level > currentLevel) {
            // 新节点比现有最高层还高：高出部分的"前驱"只能是头哨兵
            for (int i = currentLevel; i < level; i++) {
                update[i] = head;
            }
            currentLevel = level;
        }
        Node<K, V> node = new Node<>(key, value, level);
        for (int i = 0; i < level; i++) {
            node.forward[i] = update[i].forward[i];
            update[i].forward[i] = node;
        }
        size++;
        return null;
    }

    public V get(K key) {
        Node<K, V> cur = head;
        for (int i = currentLevel - 1; i >= 0; i--) {
            while (cur.forward[i] != null && cur.forward[i].key.compareTo(key) < 0) {
                cur = cur.forward[i];
            }
        }
        Node<K, V> candidate = cur.forward[0];
        return (candidate != null && candidate.key.compareTo(key) == 0) ? candidate.value : null;
    }

    public boolean containsKey(K key) {
        return get(key) != null;
    }

    /** 删除并返回旧值，不存在返回 null。 */
    public V remove(K key) {
        Node<K, V>[] update = findPath(key);
        Node<K, V> target = update[0].forward[0];
        if (target == null || target.key.compareTo(key) != 0) {
            return null;
        }
        // 只在 target 实际参与的层上摘指针；更高层根本没有它
        for (int i = 0; i < target.forward.length; i++) {
            if (update[i].forward[i] == target) {
                update[i].forward[i] = target.forward[i];
            }
        }
        // 最高层被删空就降层，避免以后每次查找都从空层开始白走
        while (currentLevel > 1 && head.forward[currentLevel - 1] == null) {
            currentLevel--;
        }
        size--;
        return target.value;
    }

    /**
     * 范围遍历 [fromInclusive, toInclusive]，按 key 升序返回。
     * 这是有序结构相对 HashMap 的核心优势：先用索引 O(log n) 定位起点，
     * 再沿最底层链表顺序扫，扫描成本只与结果个数成正比。
     * Redis ZRANGE、数据库范围查询靠的都是这个能力。
     */
    public List<Map.Entry<K, V>> range(K fromInclusive, K toInclusive) {
        List<Map.Entry<K, V>> result = new ArrayList<>();
        if (fromInclusive.compareTo(toInclusive) > 0) {
            return result;
        }
        Node<K, V> cur = head;
        for (int i = currentLevel - 1; i >= 0; i--) {
            while (cur.forward[i] != null && cur.forward[i].key.compareTo(fromInclusive) < 0) {
                cur = cur.forward[i];
            }
        }
        Node<K, V> node = cur.forward[0];
        while (node != null && node.key.compareTo(toInclusive) <= 0) {
            result.add(new AbstractMap.SimpleEntry<>(node.key, node.value));
            node = node.forward[0];
        }
        return result;
    }

    /** 全部 key 升序（沿最底层链表走一遍）。 */
    public List<K> keys() {
        List<K> result = new ArrayList<>(size);
        for (Node<K, V> n = head.forward[0]; n != null; n = n.forward[0]) {
            result.add(n.key);
        }
        return result;
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    /** 当前最高层数，暴露出来便于演示/测试观察索引生长。 */
    public int currentLevel() {
        return currentLevel;
    }
}
