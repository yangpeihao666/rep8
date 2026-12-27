package lab.dbmw;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BPlusTreeTest {

    @Test
    void insertAndPointQuery() {
        BPlusTree<Integer, String> tree = new BPlusTree<>(4);
        for (int i = 1; i <= 50; i++) tree.put(i, "v" + i);
        assertEquals(50, tree.size());
        assertEquals("v1", tree.get(1));
        assertEquals("v50", tree.get(50));
        assertNull(tree.get(51));
        assertNull(tree.get(0));
    }

    @Test
    void splitsKeepTreeBalancedAndOrdered() {
        BPlusTree<Integer, Integer> tree = new BPlusTree<>(4); // 小阶数逼出多次分裂
        List<Integer> keys = new ArrayList<>();
        for (int i = 1; i <= 200; i++) keys.add(i);
        Collections.shuffle(keys, new Random(42)); // 乱序插入，分裂路径更真实
        keys.forEach(k -> tree.put(k, k * 10));
        assertEquals(200, tree.size());
        assertTrue(tree.height() >= 3, "200个key阶数4应分裂出至少3层，实际" + tree.height());
        // 叶子链表必须完整且严格有序——范围查询正确性的根基
        List<Integer> leafOrder = tree.keysInLeafOrder();
        assertEquals(200, leafOrder.size());
        for (int i = 0; i < 200; i++) {
            assertEquals(i + 1, leafOrder.get(i));
            assertEquals((i + 1) * 10, tree.get(i + 1));
        }
    }

    @Test
    void rangeQueryUsesLeafChain() {
        BPlusTree<Integer, String> tree = new BPlusTree<>(3);
        for (int i = 1; i <= 30; i++) tree.put(i, "v" + i);
        assertEquals(List.of("v5", "v6", "v7", "v8", "v9", "v10"), tree.range(5, 10));
        assertEquals(List.of("v1"), tree.range(1, 1));
        assertEquals(List.of(), tree.range(31, 40));
        assertEquals(List.of(), tree.range(10, 5)); // 反区间返回空
        assertEquals(30, tree.range(1, 30).size());
    }

    @Test
    void duplicateKeyOverwrites() {
        BPlusTree<String, Integer> tree = new BPlusTree<>(4);
        tree.put("大米", 100);
        tree.put("大米", 80);
        assertEquals(1, tree.size());
        assertEquals(80, tree.get("大米"));
    }

    @Test
    void invalidOrderRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BPlusTree<>(2));
    }
}
