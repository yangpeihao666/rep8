package lab.collections;

import java.util.Objects;

/**
 * 手写 HashMap：数组 + 链表（拉链法）。
 *
 * <p>为什么这样设计：数组负责按 hash 直接定位桶，O(1) 找到大致位置；
 * 不同 key 落到同一桶时用链表串起来，冲突再多也只是退化为链表查找，
 * 而不会像开放寻址那样互相挤占、牵连无辜的 key。</p>
 *
 * <p>与 JDK HashMap 的差异（刻意简化）：</p>
 * <ul>
 *   <li>不实现树化。JDK 中当单个桶链表长度 &gt;= 8 且数组容量 &gt;= 64 时，
 *       链表会转成红黑树（TREEIFY_THRESHOLD=8），缩到 &lt;= 6 时退回链表
 *       （UNTREEIFY_THRESHOLD=6）。原因是：正常 hash 分布下桶内长度服从泊松分布，
 *       达到 8 的概率极低；一旦达到，多半是 hash 质量差或有人构造 hash 碰撞攻击
 *       （hash flooding），链表查找退化为 O(n)，树化后最坏 O(log n)，是防御手段。
 *       容量 &lt; 64 时优先扩容而非树化，因为小表里冲突更可能是表太小，扩容就能散开，
 *       没必要付出树的复杂度与内存。本实现只在注释/讲义说明，不实现红黑树。</li>
 *   <li>扩容时逐个节点重新计算下标（rehash）。JDK 做了优化：容量翻倍后，
 *       节点新下标要么不变、要么是旧下标 + 旧容量，只看 hash 的新增一位即可，
 *       因此能把一条链拆成"低位链/高位链"而不必重算 hash。</li>
 *   <li>非线程安全：并发 put 可能丢数据甚至死循环（JDK 7 的头插法扩容成环问题，
 *       JDK 8 改尾插后不再成环，但仍会丢更新）。并发场景用 ConcurrentHashMap。</li>
 * </ul>
 */
public class MyHashMap<K, V> {

    /** 默认初始容量。必须是 2 的幂，原因见 {@link #indexFor}。 */
    private static final int DEFAULT_CAPACITY = 16;

    /**
     * 负载因子 0.75：空间与时间的折中。太小浪费内存且扩容频繁；
     * 太大桶内链表变长，查找退化。0.75 时泊松分布下桶内达到 8 个的概率约千万分之一。
     */
    private static final float LOAD_FACTOR = 0.75f;

    private static class Node<K, V> {
        final int hash; // 缓存扰动后的 hash：扩容/比较时不必重算，也能先比 hash 再比 equals，省开销
        final K key;
        V value;
        Node<K, V> next;

        Node(int hash, K key, V value, Node<K, V> next) {
            this.hash = hash;
            this.key = key;
            this.value = value;
            this.next = next;
        }
    }

    private Node<K, V>[] table;
    private int size;
    private int threshold; // size 超过它就扩容 = capacity * loadFactor

    public MyHashMap() {
        this(DEFAULT_CAPACITY);
    }

    @SuppressWarnings("unchecked")
    public MyHashMap(int initialCapacity) {
        // 向上取整到 2 的幂：保证 indexFor 的位与运算成立
        int cap = 1;
        while (cap < initialCapacity) {
            cap <<= 1;
        }
        this.table = (Node<K, V>[]) new Node[cap];
        this.threshold = (int) (cap * LOAD_FACTOR);
    }

    /**
     * 扰动函数：把 hashCode 的高 16 位异或到低 16 位。
     * 为什么：下标只取 hash 的低位（与 capacity-1 做与运算），
     * 如果 key 的 hashCode 低位区分度差（例如只有高位不同），
     * 不扰动就会全挤进同一个桶。扰动让高位也参与下标计算，
     * 成本只是一次移位+异或，比更复杂的混合函数划算。
     */
    static int spread(Object key) {
        if (key == null) {
            return 0; // 允许 null key：固定 hash 0，落在 0 号桶（与 JDK 一致）
        }
        int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    /**
     * 定位桶下标：(capacity - 1) &amp; hash。
     * 为什么容量必须是 2 的幂：此时 capacity-1 的二进制全是 1，
     * 位与等价于取模 hash % capacity，但位运算快得多；
     * 且低位每一位都参与，分布均匀。非 2 的幂则只能老老实实取模。
     */
    private int indexFor(int hash, int capacity) {
        return (capacity - 1) & hash;
    }

    /** 放入键值对，返回旧值（不存在返回 null）。key 相等判定：hash 相同且 == 或 equals。 */
    public V put(K key, V value) {
        int hash = spread(key);
        int idx = indexFor(hash, table.length);
        for (Node<K, V> e = table[idx]; e != null; e = e.next) {
            if (e.hash == hash && Objects.equals(e.key, key)) {
                V old = e.value;
                e.value = value;
                return old;
            }
        }
        // 尾插：保持插入顺序，且扩容时不会像 JDK7 头插那样逆序成环
        Node<K, V> node = new Node<>(hash, key, value, null);
        if (table[idx] == null) {
            table[idx] = node;
        } else {
            Node<K, V> tail = table[idx];
            while (tail.next != null) {
                tail = tail.next;
            }
            tail.next = node;
        }
        if (++size > threshold) {
            resize();
        }
        return null;
    }

    public V get(K key) {
        Node<K, V> e = getNode(key);
        return e == null ? null : e.value;
    }

    public boolean containsKey(K key) {
        return getNode(key) != null;
    }

    private Node<K, V> getNode(K key) {
        int hash = spread(key);
        int idx = indexFor(hash, table.length);
        for (Node<K, V> e = table[idx]; e != null; e = e.next) {
            // 先比 hash（int 比较便宜）再 equals（可能很贵，如长字符串），短路省开销
            if (e.hash == hash && Objects.equals(e.key, key)) {
                return e;
            }
        }
        return null;
    }

    /** 删除并返回旧值，不存在返回 null。 */
    public V remove(K key) {
        int hash = spread(key);
        int idx = indexFor(hash, table.length);
        Node<K, V> prev = null;
        for (Node<K, V> e = table[idx]; e != null; e = e.next) {
            if (e.hash == hash && Objects.equals(e.key, key)) {
                if (prev == null) {
                    table[idx] = e.next;
                } else {
                    prev.next = e.next;
                }
                size--;
                return e.value;
            }
            prev = e;
        }
        return null;
    }

    /**
     * 扩容：容量翻倍，全部节点 rehash 到新表。
     * 为什么翻倍而不是加固定量：翻倍使扩容次数为 O(log n)，
     * 摊还到每次 put 是 O(1)；加固定量则扩容越来越频繁，摊还退化。
     * 代价是扩容那一刻 O(n) 的停顿——这也是预估大小时应指定 initialCapacity 的原因。
     */
    @SuppressWarnings("unchecked")
    private void resize() {
        Node<K, V>[] old = table;
        int newCapacity = old.length << 1;
        Node<K, V>[] fresh = (Node<K, V>[]) new Node[newCapacity];
        for (Node<K, V> head : old) {
            Node<K, V> e = head;
            while (e != null) {
                Node<K, V> next = e.next;
                int idx = indexFor(e.hash, newCapacity);
                // 头插到新桶即可：rehash 不要求保持桶内顺序，头插 O(1) 不必找尾
                e.next = fresh[idx];
                fresh[idx] = e;
                e = next;
            }
        }
        table = fresh;
        threshold = (int) (newCapacity * LOAD_FACTOR);
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    /** 当前数组容量，暴露出来是为了演示/测试扩容时机。 */
    public int capacity() {
        return table.length;
    }

    /** Demo：观察 size 越过阈值（16*0.75=12、32*0.75=24）时容量翻倍。 */
    public static void main(String[] args) {
        MyHashMap<String, Integer> map = new MyHashMap<>();
        System.out.println("初始 capacity=" + map.capacity() + "（阈值 " + (int) (map.capacity() * LOAD_FACTOR) + "）");
        for (int i = 1; i <= 30; i++) {
            int before = map.capacity();
            map.put("key-" + i, i);
            if (map.capacity() != before) {
                System.out.printf("put 第 %d 个元素后扩容：capacity %d -> %d，size=%d%n",
                        i, before, map.capacity(), map.size());
            }
        }
        System.out.println("最终 size=" + map.size() + " capacity=" + map.capacity()
                + " get(key-7)=" + map.get("key-7")
                + " remove(key-7)=" + map.remove("key-7")
                + " containsKey(key-7)=" + map.containsKey("key-7"));
    }
}
