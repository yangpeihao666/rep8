package lab.level2.rbtree;

import java.util.ArrayList;
import java.util.List;

/**
 * 手写红黑树（L2）：TreeMap / HashMap 树化桶的底座。
 *
 * <p>红黑五性质（面试默写版）：
 * <ol>
 *   <li>每个节点非红即黑；</li>
 *   <li>根节点是黑色；</li>
 *   <li>叶子（NIL，本实现用 null 表示）是黑色；</li>
 *   <li>红节点的子节点必为黑（不允许连续两个红）；</li>
 *   <li>任一节点到其所有后代叶子的路径上，黑节点个数相等（黑高一致）。</li>
 * </ol>
 * 由 4+5 可推出：最长路径 ≤ 2×最短路径，树高 ≤ 2·log2(n+1)，查找/插入/删除都是 O(log n)。
 * 它不追求 AVL 那种严格平衡，换来的是插入最多 2 次旋转、删除最多 3 次旋转——
 * 写多读多的场景（TreeMap、HashMap 树化）选它，原因就在这里。
 *
 * <p>插入修复五种情况（新节点一律先染红，因为染黑必破坏性质 5，染红只可能破坏性质 4）：
 * <pre>
 * 情况1：新节点是根               → 直接染黑，结束。
 * 情况2：父节点是黑               → 没破坏任何性质，结束。
 * 情况3：父红、叔红               → 父叔染黑、祖父染红，问题上移到祖父，继续向上修。
 * 情况4：父红、叔黑、且是"三角"   → 先对父节点旋转，把三角掰成直线，落入情况5。
 *        （新节点是父的右子、父是祖父的左子，或镜像）
 * 情况5：父红、叔黑、且是"直线"   → 父染黑、祖父染红，对祖父反向旋转，结束。
 * </pre>
 * 删除比插入多一层麻烦：删黑节点会让该路径黑高少 1，相当于多出一个"双黑"要往上
 * 消化（兄弟红→旋转变色转成兄弟黑；兄弟黑且侄子全黑→兄弟染红、双黑上移；
 * 兄弟黑、近侄红远侄黑→旋转兄弟转成远侄红；兄弟黑、远侄红→旋转父节点并借色，结束）。
 * 本实现完整实现了删除修复，讲义里只要求能讲清思路，面试一般不要求手写删除。
 */
public class RedBlackTree<K extends Comparable<K>, V> {

    private static final boolean RED = true;
    private static final boolean BLACK = false;

    static final class Node<K, V> {
        K key;
        V value;
        boolean color = RED; // 新节点先红，理由见类注释
        Node<K, V> left, right, parent;

        Node(K key, V value, Node<K, V> parent) {
            this.key = key;
            this.value = value;
            this.parent = parent;
        }
    }

    private Node<K, V> root;
    private int size;

    public int size() {
        return size;
    }

    public V get(K key) {
        Node<K, V> n = find(key);
        return n == null ? null : n.value;
    }

    public boolean containsKey(K key) {
        return find(key) != null;
    }

    private Node<K, V> find(K key) {
        Node<K, V> n = root;
        while (n != null) {
            int cmp = key.compareTo(n.key);
            if (cmp == 0) return n;
            n = cmp < 0 ? n.left : n.right;
        }
        return null;
    }

    /** 中序遍历 = 升序，这是 TreeMap 能做范围查询（subMap/headMap）的根本。 */
    public List<K> keysInOrder() {
        List<K> out = new ArrayList<>(size);
        inOrder(root, out);
        return out;
    }

    private void inOrder(Node<K, V> n, List<K> out) {
        if (n == null) return;
        inOrder(n.left, out);
        out.add(n.key);
        inOrder(n.right, out);
    }

    // ---------------------------------------------------------------- 插入

    public V put(K key, V value) {
        if (root == null) { // 情况1：根直接染黑
            root = new Node<>(key, value, null);
            root.color = BLACK;
            size = 1;
            return null;
        }
        Node<K, V> parent = null;
        Node<K, V> n = root;
        int cmp = 0;
        while (n != null) {
            parent = n;
            cmp = key.compareTo(n.key);
            if (cmp == 0) {
                V old = n.value;
                n.value = value;
                return old;
            }
            n = cmp < 0 ? n.left : n.right;
        }
        Node<K, V> node = new Node<>(key, value, parent);
        if (cmp < 0) parent.left = node; else parent.right = node;
        size++;
        fixAfterInsert(node);
        return null;
    }

    private void fixAfterInsert(Node<K, V> node) {
        // 情况2：父黑（或 node 已是根）时循环不进入，天然结束
        while (node != root && colorOf(node.parent) == RED) {
            Node<K, V> parent = node.parent;
            Node<K, V> grand = parent.parent; // 父红则祖父必存在且为黑
            if (parent == grand.left) {
                Node<K, V> uncle = grand.right;
                if (colorOf(uncle) == RED) {
                    // 情况3：父叔染黑、祖父染红，问题上移两层
                    parent.color = BLACK;
                    uncle.color = BLACK;
                    grand.color = RED;
                    node = grand;
                } else {
                    if (node == parent.right) {
                        // 情况4：三角（左-右）→ 对父左旋掰成直线
                        node = parent;
                        rotateLeft(node);
                        parent = node.parent;
                        grand = parent.parent;
                    }
                    // 情况5：直线（左-左）→ 父黑祖红，对祖父右旋
                    parent.color = BLACK;
                    grand.color = RED;
                    rotateRight(grand);
                }
            } else { // 镜像：父是祖父的右子
                Node<K, V> uncle = grand.left;
                if (colorOf(uncle) == RED) {
                    parent.color = BLACK;
                    uncle.color = BLACK;
                    grand.color = RED;
                    node = grand;
                } else {
                    if (node == parent.left) {
                        node = parent;
                        rotateRight(node);
                        parent = node.parent;
                        grand = parent.parent;
                    }
                    parent.color = BLACK;
                    grand.color = RED;
                    rotateLeft(grand);
                }
            }
        }
        root.color = BLACK; // 情况3 可能把根染红，最后统一压黑（黑高整体+1 不破坏性质5）
    }

    // ---------------------------------------------------------------- 删除

    public V remove(K key) {
        Node<K, V> node = find(key);
        if (node == null) return null;
        V old = node.value;
        deleteNode(node);
        size--;
        return old;
    }

    private void deleteNode(Node<K, V> node) {
        Node<K, V> victim = node;
        // 双子节点：找后继（右子树最小）顶替，只复制键值，真正删后继（它至多一个右子）
        if (node.left != null && node.right != null) {
            Node<K, V> succ = node.right;
            while (succ.left != null) succ = succ.left;
            node.key = succ.key;
            node.value = succ.value;
            victim = succ;
        }
        Node<K, V> child = victim.left != null ? victim.left : victim.right;
        Node<K, V> parent = victim.parent;
        boolean victimBlack = victim.color == BLACK;

        if (child != null) child.parent = parent;
        if (parent == null) root = child;
        else if (parent.left == victim) parent.left = child;
        else parent.right = child;

        if (victimBlack) {
            if (child != null && child.color == RED) {
                child.color = BLACK; // 红子顶替黑父：染黑即补回黑高，最简单的情况
            } else {
                // 删掉黑节点且顶替者也是黑/null → 该路径黑高少 1，进入双黑修复
                fixAfterDelete(child, parent);
            }
        }
        // 删红节点不破坏任何性质（黑高不变、不会产生连续红），无需修复
    }

    /**
     * 双黑修复：node 是"欠一个黑"的节点（可为 null，parent 指明其位置）。
     * 四种情况（以 node 是左子为例，右子镜像）：
     * D1 兄弟红 → 兄弟染黑、父染红、对父左旋，转化为兄弟黑再处理；
     * D2 兄弟黑、两侄全黑 → 兄弟染红，双黑上移到父；
     * D3 兄弟黑、近侄红远侄黑 → 近侄染黑、兄弟染红、对兄弟右旋，转化为 D4；
     * D4 兄弟黑、远侄红 → 兄弟借父色、父染黑、远侄染黑、对父左旋，结束。
     */
    private void fixAfterDelete(Node<K, V> node, Node<K, V> parent) {
        while (node != root && colorOf(node) == BLACK) {
            if (parent == null) break;
            if (node == parent.left) {
                Node<K, V> brother = parent.right;
                if (colorOf(brother) == RED) { // D1
                    brother.color = BLACK;
                    parent.color = RED;
                    rotateLeft(parent);
                    brother = parent.right;
                }
                if (brother == null) { // 兄弟为空：只能把双黑上移
                    node = parent;
                    parent = node.parent;
                } else if (colorOf(brother.left) == BLACK && colorOf(brother.right) == BLACK) { // D2
                    brother.color = RED;
                    node = parent;
                    parent = node.parent;
                } else {
                    if (colorOf(brother.right) == BLACK) { // D3
                        if (brother.left != null) brother.left.color = BLACK;
                        brother.color = RED;
                        rotateRight(brother);
                        brother = parent.right;
                    }
                    // D4
                    brother.color = parent.color;
                    parent.color = BLACK;
                    if (brother.right != null) brother.right.color = BLACK;
                    rotateLeft(parent);
                    node = root; // 结束
                }
            } else { // 镜像
                Node<K, V> brother = parent.left;
                if (colorOf(brother) == RED) {
                    brother.color = BLACK;
                    parent.color = RED;
                    rotateRight(parent);
                    brother = parent.left;
                }
                if (brother == null) {
                    node = parent;
                    parent = node.parent;
                } else if (colorOf(brother.left) == BLACK && colorOf(brother.right) == BLACK) {
                    brother.color = RED;
                    node = parent;
                    parent = node.parent;
                } else {
                    if (colorOf(brother.left) == BLACK) {
                        if (brother.right != null) brother.right.color = BLACK;
                        brother.color = RED;
                        rotateLeft(brother);
                        brother = parent.left;
                    }
                    brother.color = parent.color;
                    parent.color = BLACK;
                    if (brother.left != null) brother.left.color = BLACK;
                    rotateRight(parent);
                    node = root;
                }
            }
        }
        if (node != null) node.color = BLACK;
    }

    // ---------------------------------------------------------------- 旋转与工具

    /** 左旋：node 的右子升为父，node 降为其左子。旋转只改变局部结构，不破坏 BST 顺序。 */
    private void rotateLeft(Node<K, V> node) {
        Node<K, V> right = node.right;
        node.right = right.left;
        if (right.left != null) right.left.parent = node;
        right.parent = node.parent;
        if (node.parent == null) root = right;
        else if (node.parent.left == node) node.parent.left = right;
        else node.parent.right = right;
        right.left = node;
        node.parent = right;
    }

    private void rotateRight(Node<K, V> node) {
        Node<K, V> left = node.left;
        node.left = left.right;
        if (left.right != null) left.right.parent = node;
        left.parent = node.parent;
        if (node.parent == null) root = left;
        else if (node.parent.right == node) node.parent.right = left;
        else node.parent.left = left;
        left.right = node;
        node.parent = left;
    }

    private boolean colorOf(Node<K, V> n) {
        return n == null ? BLACK : n.color; // NIL 视为黑（性质3）
    }

    /**
     * 校验全部红黑性质 + BST 顺序 + 父指针一致，返回黑高。
     * 单测在每次批量插入/删除后调用它——"能讲清"之外还要"能证明自己写对了"。
     */
    public int validate() {
        if (root == null) return 0;
        if (root.color != BLACK) throw new IllegalStateException("根不是黑色");
        if (root.parent != null) throw new IllegalStateException("根的父指针非空");
        return validateNode(root, null, null);
    }

    private int validateNode(Node<K, V> n, K min, K max) {
        if (n == null) return 1; // NIL 黑，黑高记 1
        if (min != null && n.key.compareTo(min) <= 0) throw new IllegalStateException("BST 顺序破坏: " + n.key);
        if (max != null && n.key.compareTo(max) >= 0) throw new IllegalStateException("BST 顺序破坏: " + n.key);
        if (n.color == RED && (colorOf(n.left) == RED || colorOf(n.right) == RED)) {
            throw new IllegalStateException("连续红节点: " + n.key);
        }
        if (n.left != null && n.left.parent != n) throw new IllegalStateException("左子父指针错: " + n.key);
        if (n.right != null && n.right.parent != n) throw new IllegalStateException("右子父指针错: " + n.key);
        int leftHeight = validateNode(n.left, min, n.key);
        int rightHeight = validateNode(n.right, n.key, max);
        if (leftHeight != rightHeight) {
            throw new IllegalStateException("黑高不一致 @" + n.key + ": " + leftHeight + " vs " + rightHeight);
        }
        return leftHeight + (n.color == BLACK ? 1 : 0);
    }

    /** 树高（节点数口径），用来直观验证"最长路径 ≤ 2×最短"。 */
    public int height() {
        return height(root);
    }

    private int height(Node<K, V> n) {
        return n == null ? 0 : 1 + Math.max(height(n.left), height(n.right));
    }

    public static void main(String[] args) {
        RedBlackTree<Integer, String> tree = new RedBlackTree<>();
        // 顺序插入是普通 BST 的死穴（退化成链表），红黑树靠旋转保持平衡
        for (int i = 1; i <= 15; i++) tree.put(i, "v" + i);
        System.out.println("顺序插入 1..15，树高=" + tree.height() + "（链表会是 15），黑高=" + tree.validate());
        System.out.println("中序（升序）: " + tree.keysInOrder());
        for (int i = 1; i <= 15; i += 2) tree.remove(i);
        System.out.println("删掉奇数后: " + tree.keysInOrder() + "，黑高=" + tree.validate());
    }
}
