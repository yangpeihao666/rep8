package lab.collections;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MyHashMapTest {

    @Test
    void putGetOverwriteAndRemove() {
        MyHashMap<String, Integer> map = new MyHashMap<>();
        assertTrue(map.isEmpty());
        assertNull(map.put("a", 1));
        assertNull(map.put("b", 2));
        assertEquals(1, map.get("a"));
        assertEquals(1, map.put("a", 10), "覆盖应返回旧值");
        assertEquals(10, map.get("a"));
        assertEquals(2, map.size(), "覆盖不增加 size");
        assertTrue(map.containsKey("b"));
        assertFalse(map.containsKey("missing"));
        assertNull(map.get("missing"));
        assertEquals(2, map.remove("b"));
        assertNull(map.remove("b"), "重复删除返回 null");
        assertEquals(1, map.size());
    }

    @Test
    void nullKeyAndNullValue() {
        MyHashMap<String, Integer> map = new MyHashMap<>();
        map.put(null, 99);
        map.put("x", null);
        assertEquals(99, map.get(null));
        assertTrue(map.containsKey(null));
        assertTrue(map.containsKey("x"), "value 为 null 时 containsKey 仍应为 true");
        assertNull(map.get("x"));
        assertEquals(99, map.remove(null));
        assertFalse(map.containsKey(null));
    }

    /** hashCode 恒定 -> 全部挤进同一桶走链表，验证冲突链的增删查正确性。 */
    @Test
    void hashCollisionChain() {
        class BadKey {
            final int id;

            BadKey(int id) {
                this.id = id;
            }

            @Override
            public int hashCode() {
                return 42;
            }

            @Override
            public boolean equals(Object o) {
                return o instanceof BadKey other && other.id == id;
            }
        }
        MyHashMap<BadKey, String> map = new MyHashMap<>();
        for (int i = 0; i < 50; i++) {
            map.put(new BadKey(i), "v" + i);
        }
        assertEquals(50, map.size());
        for (int i = 0; i < 50; i++) {
            assertEquals("v" + i, map.get(new BadKey(i)));
        }
        assertEquals("v25", map.remove(new BadKey(25)), "删链表中间节点");
        assertNull(map.get(new BadKey(25)));
        assertEquals("v49", map.get(new BadKey(49)), "删中间不影响链尾");
    }

    @Test
    void resizeAtLoadFactorThreshold() {
        MyHashMap<Integer, Integer> map = new MyHashMap<>();
        assertEquals(16, map.capacity());
        for (int i = 0; i < 12; i++) {
            map.put(i, i);
        }
        assertEquals(16, map.capacity(), "size=12 未超阈值 16*0.75=12，不扩容");
        map.put(12, 12);
        assertEquals(32, map.capacity(), "size=13 超阈值，扩容翻倍");
        for (int i = 0; i <= 12; i++) {
            assertEquals(i, map.get(i), "rehash 后数据不能丢: " + i);
        }
    }

    @Test
    void manyEntriesSurviveMultipleResizes() {
        MyHashMap<String, Integer> map = new MyHashMap<>();
        for (int i = 0; i < 10_000; i++) {
            map.put("k" + i, i);
        }
        assertEquals(10_000, map.size());
        for (int i = 0; i < 10_000; i++) {
            assertEquals(i, map.get("k" + i));
        }
    }
}
