package lab.collections;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsistentHashTest {

    private ConsistentHash threeNodes() {
        ConsistentHash ch = new ConsistentHash(150);
        ch.addNode("node-A");
        ch.addNode("node-B");
        ch.addNode("node-C");
        return ch;
    }

    @Test
    void sameKeyAlwaysMapsToSameNode() {
        ConsistentHash ch = threeNodes();
        assertEquals(3, ch.nodeCount());
        assertEquals(450, ch.virtualNodeCount());
        String node = ch.getNode("user-123");
        for (int i = 0; i < 100; i++) {
            assertEquals(node, ch.getNode("user-123"), "路由必须确定，否则缓存永远查不到");
        }
    }

    @Test
    void distributionIsRoughlyBalanced() {
        ConsistentHash ch = threeNodes();
        Map<String, Integer> dist = new HashMap<>();
        int n = 30_000;
        for (int i = 0; i < n; i++) {
            dist.merge(ch.getNode("key-" + i), 1, Integer::sum);
        }
        assertEquals(3, dist.size());
        for (int count : dist.values()) {
            double ratio = count * 1.0 / n;
            assertTrue(ratio > 0.25 && ratio < 0.42,
                    "虚拟节点应使分布接近 1/3，实际占比=" + ratio + " 分布=" + dist);
        }
    }

    @Test
    void addingNodeMigratesOnlyAboutOneQuarter() {
        ConsistentHash ch = threeNodes();
        int n = 20_000;
        Map<String, String> before = new HashMap<>();
        for (int i = 0; i < n; i++) {
            before.put("key-" + i, ch.getNode("key-" + i));
        }
        ch.addNode("node-D");
        int moved = 0;
        for (int i = 0; i < n; i++) {
            String key = "key-" + i;
            String now = ch.getNode(key);
            if (!now.equals(before.get(key))) {
                moved++;
                assertEquals("node-D", now, "加节点时迁移的 key 只能迁往新节点");
            }
        }
        double ratio = moved * 1.0 / n;
        assertTrue(ratio > 0.15 && ratio < 0.35,
                "迁移比例应约 1/4（hash%N 则接近 100%），实际=" + ratio);
    }

    @Test
    void removingNodeOnlyMovesItsOwnKeys() {
        ConsistentHash ch = threeNodes();
        int n = 20_000;
        Map<String, String> before = new HashMap<>();
        for (int i = 0; i < n; i++) {
            before.put("key-" + i, ch.getNode("key-" + i));
        }
        ch.removeNode("node-B");
        assertEquals(2, ch.nodeCount());
        for (int i = 0; i < n; i++) {
            String key = "key-" + i;
            String now = ch.getNode(key);
            if (!"node-B".equals(before.get(key))) {
                assertEquals(before.get(key), now, "非 node-B 的 key 不应迁移");
            } else {
                assertTrue(!"node-B".equals(now), "node-B 的 key 必须改投其他节点");
            }
        }
    }

    @Test
    void emptyRingAndDuplicateAdd() {
        ConsistentHash ch = new ConsistentHash(10);
        assertNull(ch.getNode("anything"), "空环返回 null");
        ch.addNode("node-A");
        ch.addNode("node-A");
        assertEquals(1, ch.nodeCount(), "重复 add 不应重复计数");
        assertEquals("node-A", ch.getNode("anything"));
        ch.removeNode("不存在的节点");
        assertEquals(1, ch.nodeCount());
    }
}
