package lab.level3.distributed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 消息队列迷你版（L3）：Topic / 分区 / 消费组 / offset 提交 / 幂等消费 / 死信。
 * 模型照 Kafka 画（五系统事件流同构），五个概念讲清就够面试：
 *
 * <ol>
 *   <li><b>Topic + 分区</b>：Topic 是逻辑分类，分区是物理并行单元——
 *       分区数决定消费并行上限；同 key 哈希到同分区保证<b>分区内有序</b>
 *       （全局有序要单分区，等于放弃并行，业务上一般只要"同一订单有序"）。</li>
 *   <li><b>消费组</b>：同组内一个分区只给一个消费者（负载均衡），
 *       不同组各消费一份全量（广播）。ERP 和财务都订"订单事件"就是两个组。</li>
 *   <li><b>offset 提交</b>：消费进度是消费者自己记的位点。先处理后提交 =
 *       at-least-once（崩溃重投，可能重复）；先提交后处理 = at-most-once
 *       （崩溃丢消息）。工程默认选前者 + 消费幂等。</li>
 *   <li><b>幂等消费</b>：消息带唯一 ID，消费端用去重表（DB 唯一键/Redis SETNX）
 *       挡重复——"恰好一次"在业务层就是 at-least-once + 幂等。</li>
 *   <li><b>死信</b>：重试 N 次还失败的消息进死信队列，别堵住分区后面所有消息
 *       （毒丸消息），人工排查后可重投。</li>
 * </ol>
 * 顺序、重复、丢失——MQ 面试三板斧，答案都在上面五条里。
 */
public class MiniMq {

    public record Message(String id, String key, String payload) {
    }

    /** 分区 = 一条只追加的日志，offset 就是下标。Kafka 的本质就是这个。 */
    static class Partition {
        final List<Message> log = new ArrayList<>();
    }

    public static class Topic {
        private final String name;
        private final Partition[] partitions;

        Topic(String name, int partitionCount) {
            this.name = name;
            this.partitions = new Partition[partitionCount];
            for (int i = 0; i < partitionCount; i++) partitions[i] = new Partition();
        }

        /** 按 key 哈希选分区：同 key 必同分区 → 分区内有序。 */
        synchronized int send(Message msg) {
            int p = Math.floorMod(msg.key().hashCode(), partitions.length);
            partitions[p].log.add(msg);
            return p;
        }

        public int partitionCount() {
            return partitions.length;
        }

        public String name() {
            return name;
        }
    }

    /** Broker：管 Topic，生产者发消息的入口。 */
    public static class Broker {
        private final Map<String, Topic> topics = new HashMap<>();
        private final AtomicLong idSeq = new AtomicLong();

        public Topic createTopic(String name, int partitions) {
            return topics.computeIfAbsent(name, n -> new Topic(n, partitions));
        }

        public Message send(String topic, String key, String payload) {
            Message msg = new Message("msg-" + idSeq.incrementAndGet(), key, payload);
            topics.get(topic).send(msg);
            return msg;
        }

        Topic topic(String name) {
            return topics.get(name);
        }
    }

    /**
     * 消费组：组内每个分区一个 offset；poll 拉取但不推进，
     * commit 才推进——poll 后不 commit 就崩溃，重启会重投同一批。
     */
    public static class ConsumerGroup {
        private final Broker broker;
        private final String groupId;
        private final String topicName;
        private final long[] committedOffsets;
        private final Set<String> processedIds = new HashSet<>(); // 幂等去重表（模拟 DB 唯一键）
        private final List<Message> deadLetters = new ArrayList<>();
        private final Map<String, Integer> retryCounts = new HashMap<>();
        private final int maxRetries;

        public ConsumerGroup(Broker broker, String groupId, String topicName, int maxRetries) {
            this.broker = broker;
            this.groupId = groupId;
            this.topicName = topicName;
            this.maxRetries = maxRetries;
            this.committedOffsets = new long[broker.topic(topicName).partitionCount()];
        }

        /** 拉取各分区 offset 之后的消息（不推进 offset）。 */
        public List<Message> poll() {
            Topic topic = broker.topic(topicName);
            List<Message> batch = new ArrayList<>();
            for (int p = 0; p < topic.partitions.length; p++) {
                List<Message> log = topic.partitions[p].log;
                for (long i = committedOffsets[p]; i < log.size(); i++) {
                    batch.add(log.get((int) i));
                }
            }
            return batch;
        }

        /** 提交：把各分区 offset 推进到当前日志尾。处理完再调 = at-least-once。 */
        public void commit() {
            Topic topic = broker.topic(topicName);
            for (int p = 0; p < topic.partitions.length; p++) {
                committedOffsets[p] = topic.partitions[p].log.size();
            }
        }

        /**
         * 幂等消费一条：处理过就跳过。handler 抛异常则计重试，
         * 超过上限进死信。返回 true 表示真正执行了 handler。
         */
        public boolean consumeIdempotent(Message msg, java.util.function.Consumer<Message> handler) {
            if (processedIds.contains(msg.id())) return false; // 重复投递被去重表挡下
            try {
                handler.accept(msg);
                processedIds.add(msg.id());
                return true;
            } catch (RuntimeException e) {
                int retries = retryCounts.merge(msg.id(), 1, Integer::sum);
                if (retries > maxRetries) {
                    deadLetters.add(msg);
                    processedIds.add(msg.id()); // 进死信后不再重试，别堵分区
                }
                throw e;
            }
        }

        public List<Message> deadLetters() {
            return List.copyOf(deadLetters);
        }

        public String groupId() {
            return groupId;
        }
    }

    public static void main(String[] args) {
        Broker broker = new Broker();
        broker.createTopic("order-events", 4);
        broker.send("order-events", "order-1", "已下单");
        broker.send("order-events", "order-1", "已支付"); // 同 key 同分区，顺序有保证
        broker.send("order-events", "order-2", "已下单");

        ConsumerGroup erp = new ConsumerGroup(broker, "erp", "order-events", 3);
        ConsumerGroup finance = new ConsumerGroup(broker, "finance", "order-events", 3);
        System.out.println("ERP 组拉到 " + erp.poll().size() + " 条，财务组也拉到 "
                + finance.poll().size() + " 条（不同组各一份全量）");
        erp.poll().forEach(m -> erp.consumeIdempotent(m, msg ->
                System.out.println("  ERP 处理 " + msg.key() + ": " + msg.payload())));
        erp.commit();
        System.out.println("ERP 提交后 poll=" + erp.poll().size() + " 条（进度已推进）");
    }
}
