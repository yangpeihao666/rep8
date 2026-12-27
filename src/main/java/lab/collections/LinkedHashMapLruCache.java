package lab.collections;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * LRU 第一版：直接借 LinkedHashMap。
 *
 * <p>关键在构造参数 accessOrder=true：LinkedHashMap 内部在 HashMap 之外
 * 还维护一条双向链表串起所有节点；accessOrder=false 时链表按插入顺序，
 * =true 时每次 get/put 都会把节点挪到链表尾（最近使用），
 * 于是链表头就是最久未用者。removeEldestEntry 在每次 put 后被回调，
 * 返回 true 就删掉链表头——三行代码就是一个 LRU。</p>
 *
 * <p>面试考点正是这里：LinkedHashMap 本质就是"HashMap + 双向链表"，
 * 手写版（{@link ManualLruCache}）把这条链表自己实现一遍，原理完全相同。</p>
 *
 * <p>非线程安全；并发场景需外部加锁或用 ConcurrentHashMap 配合分段/采样淘汰
 * （如 Caffeine 的 W-TinyLFU），不能简单套 synchronized 还指望高吞吐。</p>
 */
public class LinkedHashMapLruCache<K, V> implements LruCache<K, V> {

    private final int capacity;
    private final LinkedHashMap<K, V> map;

    public LinkedHashMapLruCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity 必须为正数: " + capacity);
        }
        this.capacity = capacity;
        // 初始容量按 capacity/0.75+1 预估，避免运行中扩容 rehash
        this.map = new LinkedHashMap<>((int) (capacity / 0.75f) + 1, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > LinkedHashMapLruCache.this.capacity;
            }
        };
    }

    @Override
    public V get(K key) {
        return map.get(key); // accessOrder=true 时 get 会把节点移到链表尾
    }

    @Override
    public void put(K key, V value) {
        map.put(key, value);
    }

    @Override
    public int size() {
        return map.size();
    }

    @Override
    public int capacity() {
        return capacity;
    }
}
