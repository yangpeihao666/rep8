package lab.collections;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkipListTest {

    @Test
    void putGetUpdateRemove() {
        SkipList<Integer, String> list = new SkipList<>(new Random(42));
        assertTrue(list.isEmpty());
        assertNull(list.put(3, "c"));
        list.put(1, "a");
        list.put(2, "b");
        assertEquals("b", list.get(2));
        assertEquals("b", list.put(2, "B"), "覆盖返回旧值");
        assertEquals(3, list.size(), "覆盖不增加 size");
        assertNull(list.get(99));
        assertTrue(list.containsKey(1));
        assertEquals("a", list.remove(1));
        assertNull(list.remove(1));
        assertEquals(2, list.size());
        assertThrows(NullPointerException.class, () -> list.put(null, "x"));
    }

    @Test
    void keysAreSortedRegardlessOfInsertOrder() {
        SkipList<Integer, Integer> list = new SkipList<>(new Random(7));
        for (int i = 100; i >= 1; i--) { // 逆序插入：二叉搜索树会退化成链，跳表靠随机层高不受影响
            list.put(i, i);
        }
        List<Integer> keys = list.keys();
        assertEquals(100, keys.size());
        for (int i = 0; i < 100; i++) {
            assertEquals(i + 1, keys.get(i));
        }
        assertTrue(list.currentLevel() > 1, "100 个节点应长出多层索引，实际层数=" + list.currentLevel());
    }

    @Test
    void rangeTraversalInclusive() {
        SkipList<Integer, String> list = new SkipList<>(new Random(1));
        for (int i = 1; i <= 10; i++) {
            list.put(i, "v" + i);
        }
        List<Map.Entry<Integer, String>> range = list.range(3, 6);
        assertEquals(4, range.size());
        assertEquals(3, range.get(0).getKey());
        assertEquals("v6", range.get(3).getValue());
        assertTrue(list.range(6, 3).isEmpty(), "from > to 返回空");
        assertEquals(10, list.range(0, 100).size(), "范围超出两端应钳制到实际数据");
    }

    /** 与 TreeMap 对照随机增删，验证跳表行为与成熟有序 Map 一致。 */
    @Test
    void matchesTreeMapOnRandomOperations() {
        SkipList<Integer, Integer> list = new SkipList<>(new Random(2024));
        TreeMap<Integer, Integer> ref = new TreeMap<>();
        Random ops = new Random(99);
        for (int i = 0; i < 5000; i++) {
            int key = ops.nextInt(500);
            if (ops.nextBoolean()) {
                assertEquals(ref.put(key, i), list.put(key, i));
            } else {
                assertEquals(ref.remove(key), list.remove(key));
            }
        }
        assertEquals(ref.size(), list.size());
        assertEquals(List.copyOf(ref.keySet()), list.keys());
        for (Map.Entry<Integer, Integer> e : ref.entrySet()) {
            assertEquals(e.getValue(), list.get(e.getKey()));
        }
    }
}
