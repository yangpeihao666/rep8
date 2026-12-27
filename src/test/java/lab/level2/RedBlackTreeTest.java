package lab.level2;

import lab.level2.rbtree.RedBlackTree;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/** 红黑树：随机增删与 TreeMap 对照 + 每步校验五性质。 */
class RedBlackTreeTest {

    @Test
    void 顺序插入不退化() {
        RedBlackTree<Integer, Integer> tree = new RedBlackTree<>();
        for (int i = 1; i <= 1000; i++) tree.put(i, i);
        tree.validate();
        // 红黑树高 ≤ 2*log2(n+1)，1000 个节点约 ≤20，链表会是 1000
        assertTrue(tree.height() <= 20, "树高=" + tree.height());
        assertEquals(1000, tree.size());
    }

    @Test
    void 逆序与随机插入后中序升序() {
        RedBlackTree<Integer, String> tree = new RedBlackTree<>();
        List<Integer> keys = new ArrayList<>();
        for (int i = 500; i >= 1; i--) keys.add(i);
        Collections.shuffle(keys, new Random(42));
        keys.forEach(k -> tree.put(k, "v" + k));
        tree.validate();
        List<Integer> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        assertEquals(sorted, tree.keysInOrder());
        assertEquals("v250", tree.get(250));
        assertNull(tree.get(9999));
    }

    @Test
    void 随机增删与TreeMap对照() {
        RedBlackTree<Integer, Integer> tree = new RedBlackTree<>();
        TreeMap<Integer, Integer> ref = new TreeMap<>();
        Random rnd = new Random(7);
        for (int round = 0; round < 3000; round++) {
            int key = rnd.nextInt(400);
            if (rnd.nextBoolean()) {
                assertEquals(ref.put(key, round), tree.put(key, round));
            } else {
                assertEquals(ref.remove(key), tree.remove(key));
            }
            if (round % 100 == 0) {
                tree.validate();
                assertEquals(new ArrayList<>(ref.keySet()), tree.keysInOrder());
                assertEquals(ref.size(), tree.size());
            }
        }
        tree.validate();
        assertEquals(new ArrayList<>(ref.keySet()), tree.keysInOrder());
    }

    @Test
    void 删光再插入() {
        RedBlackTree<Integer, Integer> tree = new RedBlackTree<>();
        for (int i = 1; i <= 100; i++) tree.put(i, i);
        for (int i = 1; i <= 100; i++) {
            assertEquals(i, tree.remove(i));
            tree.validate();
        }
        assertEquals(0, tree.size());
        assertNull(tree.remove(1));
        tree.put(42, 42);
        tree.validate();
        assertEquals(42, tree.get(42));
    }

    @Test
    void 重复put只更新值不增size() {
        RedBlackTree<String, Integer> tree = new RedBlackTree<>();
        assertNull(tree.put("拉面", 980));
        assertEquals(980, tree.put("拉面", 1080));
        assertEquals(1, tree.size());
        assertEquals(1080, tree.get("拉面"));
    }
}
