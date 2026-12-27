package lab.collections;

/**
 * LRU（Least Recently Used）缓存统一接口，两版实现共用同一签名以便对照。
 *
 * <p>语义约定：get/put 都算一次"使用"，会把该 key 刷新为最近使用；
 * 容量满时淘汰最久未使用的那个。get 不存在返回 null
 * （因此无法区分"不存在"与"value 本身是 null"，生产代码通常禁止存 null 值）。</p>
 *
 * <p>为什么 LRU 常用：时间局部性——刚用过的数据大概率还会再用。
 * 淘汰最久未用者，命中率通常优于 FIFO（不看使用情况）和随机淘汰，
 * 且实现只要 HashMap + 双向链表即可做到 get/put 都是 O(1)。</p>
 */
public interface LruCache<K, V> {

    /** 取值并刷新为最近使用；不存在返回 null。 */
    V get(K key);

    /** 放入/更新并刷新为最近使用；超容量时淘汰最久未用者。 */
    void put(K key, V value);

    int size();

    int capacity();
}
