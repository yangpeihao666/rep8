package lab.collections;

import java.util.HashMap;
import java.util.Map;

/**
 * LRU 第二版：手写 HashMap + 双向链表，get/put 均 O(1)。
 *
 * <p>为什么两个结构缺一不可：</p>
 * <ul>
 *   <li>只有链表：按 key 查找是 O(n)，缓存大了没法用。</li>
 *   <li>只有 HashMap：能 O(1) 找到值，但不知道谁最久未用，淘汰时无从下手。</li>
 *   <li>组合：HashMap 存 key -&gt; 链表节点，O(1) 定位节点；
 *       双向链表按"最近使用"排序，O(1) 把任意节点摘下挪到头部、
 *       O(1) 删尾部淘汰。必须双向，是因为摘节点时要改前驱的 next，
 *       单链表找前驱是 O(n)，会把整体拖回 O(n)。</li>
 * </ul>
 *
 * <p>约定：链表头（head 哨兵之后）= 最近使用，尾（tail 哨兵之前）= 最久未用。
 * 用哨兵节点 head/tail 是为了让插入/删除不必判空分支，代码更不容易写错。</p>
 */
public class ManualLruCache<K, V> implements LruCache<K, V> {

    private static class Node<K, V> {
        K key;
        V value;
        Node<K, V> prev;
        Node<K, V> next;

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private final int capacity;
    private final Map<K, Node<K, V>> map = new HashMap<>();
    private final Node<K, V> head = new Node<>(null, null); // 哨兵，不存数据
    private final Node<K, V> tail = new Node<>(null, null);

    public ManualLruCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity 必须为正数: " + capacity);
        }
        this.capacity = capacity;
        head.next = tail;
        tail.prev = head;
    }

    @Override
    public V get(K key) {
        Node<K, V> node = map.get(key);
        if (node == null) {
            return null;
        }
        moveToHead(node); // 用过即刷新：挪到最近使用端
        return node.value;
    }

    @Override
    public void put(K key, V value) {
        Node<K, V> node = map.get(key);
        if (node != null) {
            node.value = value;
            moveToHead(node);
            return;
        }
        Node<K, V> fresh = new Node<>(key, value);
        map.put(key, fresh);
        addToHead(fresh);
        if (map.size() > capacity) {
            // 淘汰尾部最久未用者；注意 map 和链表必须同步删，
            // 只删一边会留下查得到但已淘汰、或占着容量却查不到的幽灵节点
            Node<K, V> evicted = removeTail();
            map.remove(evicted.key);
        }
    }

    private void addToHead(Node<K, V> node) {
        node.prev = head;
        node.next = head.next;
        head.next.prev = node;
        head.next = node;
    }

    private void removeNode(Node<K, V> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
    }

    private void moveToHead(Node<K, V> node) {
        removeNode(node);
        addToHead(node);
    }

    private Node<K, V> removeTail() {
        Node<K, V> last = tail.prev;
        removeNode(last);
        return last;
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
