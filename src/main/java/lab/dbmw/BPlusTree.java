package lab.dbmw;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * B+ 树（只实现插入/点查/范围查，不实现删除——删除的借键/合并是另一课）。
 *
 * <p>为什么数据库索引用 B+ 树而不是二叉树：磁盘/页是按块读的，节点做得"矮胖"
 * （一个节点装很多 key），树高就只有 3~4 层，一次点查只需几次页 IO；
 * 二叉树再平衡也有 log2(N) 层，页 IO 次数多一个数量级。
 *
 * <p>为什么数据只放叶子、内部节点只放分隔 key：内部节点不存 value 就能塞更多 key，
 * 树更矮；叶子用链表串起来，范围查询找到起点后顺着链表扫即可，不必回溯上层。
 * 这正是 MySQL InnoDB 主键索引（聚簇索引）的结构。
 *
 * <p>阶数 order 的定义（各教材不一，这里说清）：内部节点最多有 order 个孩子，
 * 因此最多 order-1 个分隔 key；叶子最多 order-1 条记录。order 越大树越矮，
 * 但单节点内二分/搬移成本越高——真实 InnoDB 一页 16KB，阶数由页大小决定。
 */
public class BPlusTree<K extends Comparable<K>, V> {

    private final int order;
    private final int maxKeys; // = order - 1
    private Node root;
    private int size;
    private int height = 1;

    public BPlusTree(int order) {
        if (order < 3) {
            throw new IllegalArgumentException("阶数至少为 3，否则分裂后节点装不下下限");
        }
        this.order = order;
        this.maxKeys = order - 1;
        this.root = new LeafNode();
    }

    // ---------- 节点 ----------
    private abstract class Node {
        final List<K> keys = new ArrayList<>();
        abstract boolean isLeaf();
    }

    private final class LeafNode extends Node {
        final List<V> values = new ArrayList<>();
        LeafNode next; // 叶子链表：范围查询靠它横扫，不用回到内部节点
        @Override boolean isLeaf() { return true; }
    }

    private final class InternalNode extends Node {
        // keys[i] 是 children[i+1] 子树中的最小 key（分隔键），故 children.size() == keys.size()+1
        final List<Node> children = new ArrayList<>();
        @Override boolean isLeaf() { return false; }
    }

    /** 分裂结果：新右节点 + 要上浮到父节点的分隔 key。 */
    private final class Split {
        final K separator;
        final Node right;
        Split(K separator, Node right) { this.separator = separator; this.right = right; }
    }

    // ---------- 插入 ----------
    /** 插入；key 已存在则覆盖 value（主键语义）。 */
    public void put(K key, V value) {
        Objects.requireNonNull(key, "key 不能为 null：索引里 NULL 的排序语义要单独处理，这里直接拒绝");
        Split split = insert(root, key, value);
        if (split != null) {
            // 根分裂是树长高的唯一方式——所以 B+ 树永远是平衡的，所有叶子同深
            InternalNode newRoot = new InternalNode();
            newRoot.keys.add(split.separator);
            newRoot.children.add(root);
            newRoot.children.add(split.right);
            root = newRoot;
            height++;
        }
    }

    private Split insert(Node node, K key, V value) {
        if (node.isLeaf()) {
            LeafNode leaf = (LeafNode) node;
            int pos = lowerBound(leaf.keys, key);
            if (pos < leaf.keys.size() && leaf.keys.get(pos).equals(key)) {
                leaf.values.set(pos, value);
                return null;
            }
            leaf.keys.add(pos, key);
            leaf.values.add(pos, value);
            size++;
            return leaf.keys.size() > maxKeys ? splitLeaf(leaf) : null;
        }
        InternalNode internal = (InternalNode) node;
        int childIdx = childIndex(internal, key);
        Split childSplit = insert(internal.children.get(childIdx), key, value);
        if (childSplit == null) {
            return null;
        }
        internal.keys.add(childIdx, childSplit.separator);
        internal.children.add(childIdx + 1, childSplit.right);
        return internal.keys.size() > maxKeys ? splitInternal(internal) : null;
    }

    private Split splitLeaf(LeafNode leaf) {
        // 左半留 ceil(n/2)，保证两个叶子都至少半满（下限约束是树不退化的关键）
        int mid = (leaf.keys.size() + 1) / 2;
        LeafNode right = new LeafNode();
        right.keys.addAll(leaf.keys.subList(mid, leaf.keys.size()));
        right.values.addAll(leaf.values.subList(mid, leaf.values.size()));
        leaf.keys.subList(mid, leaf.keys.size()).clear();
        leaf.values.subList(mid, leaf.values.size()).clear();
        right.next = leaf.next;
        leaf.next = right;
        // 叶子分裂：分隔 key 是右叶子的第一个 key，它"复制"上浮，叶子中仍保留
        return new Split(right.keys.get(0), right);
    }

    private Split splitInternal(InternalNode node) {
        int mid = node.keys.size() / 2;
        K separator = node.keys.get(mid);
        InternalNode right = new InternalNode();
        right.keys.addAll(node.keys.subList(mid + 1, node.keys.size()));
        right.children.addAll(node.children.subList(mid + 1, node.children.size()));
        node.keys.subList(mid, node.keys.size()).clear();
        node.children.subList(mid + 1, node.children.size()).clear();
        // 内部节点分裂：中间分隔 key "移动"上浮（不留在本层），因为它已成为父层分隔键
        return new Split(separator, right);
    }

    // ---------- 查询 ----------
    public V get(K key) {
        LeafNode leaf = findLeaf(key);
        int pos = lowerBound(leaf.keys, key);
        return pos < leaf.keys.size() && leaf.keys.get(pos).equals(key) ? leaf.values.get(pos) : null;
    }

    public boolean containsKey(K key) {
        return get(key) != null;
    }

    /** 范围查询 [from, to]（闭区间）：定位起点叶子后沿叶子链表横扫。 */
    public List<V> range(K from, K to) {
        if (from.compareTo(to) > 0) {
            return List.of();
        }
        List<V> result = new ArrayList<>();
        LeafNode leaf = findLeaf(from);
        while (leaf != null) {
            for (int i = 0; i < leaf.keys.size(); i++) {
                K k = leaf.keys.get(i);
                if (k.compareTo(to) > 0) {
                    return result;
                }
                if (k.compareTo(from) >= 0) {
                    result.add(leaf.values.get(i));
                }
            }
            leaf = leaf.next;
        }
        return result;
    }

    /** 沿叶子链表走一遍的全部 key（有序）——用来验证链表完整性。 */
    public List<K> keysInLeafOrder() {
        Node node = root;
        while (!node.isLeaf()) {
            node = ((InternalNode) node).children.get(0);
        }
        List<K> result = new ArrayList<>();
        for (LeafNode leaf = (LeafNode) node; leaf != null; leaf = leaf.next) {
            result.addAll(leaf.keys);
        }
        return result;
    }

    private LeafNode findLeaf(K key) {
        Node node = root;
        while (!node.isLeaf()) {
            InternalNode internal = (InternalNode) node;
            node = internal.children.get(childIndex(internal, key));
        }
        return (LeafNode) node;
    }

    /** key 应去哪个孩子：分隔键 <= key 就往右（分隔键是右子树的最小值，相等属于右边）。 */
    private int childIndex(InternalNode node, K key) {
        int idx = 0;
        while (idx < node.keys.size() && node.keys.get(idx).compareTo(key) <= 0) {
            idx++;
        }
        return idx;
    }

    private int lowerBound(List<K> keys, K key) {
        int lo = 0, hi = keys.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (keys.get(mid).compareTo(key) < 0) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    public int size() { return size; }
    public int height() { return height; }
    public int order() { return order; }

    public static void main(String[] args) {
        BPlusTree<Integer, String> tree = new BPlusTree<>(4);
        for (int i = 1; i <= 20; i++) {
            tree.put(i, "v" + i);
        }
        System.out.println("阶数=4 插入1..20: size=" + tree.size() + " height=" + tree.height());
        System.out.println("叶子链表顺序: " + tree.keysInLeafOrder());
        System.out.println("点查 7 -> " + tree.get(7) + ", 点查 99 -> " + tree.get(99));
        System.out.println("范围 [5,12] -> " + tree.range(5, 12));
    }
}
