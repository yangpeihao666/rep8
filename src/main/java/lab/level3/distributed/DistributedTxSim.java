package lab.level3.distributed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 分布式事务：TCC 模拟 + 本地消息表（Outbox）模拟（L3）。
 * 呼应五系统：订货下单要扣 ERP 库存、财务记账、门户发通知——跨系统一致性
 * 绕不开。先立共识：<b>不用 2PC/XA</b>（同步阻塞、协调者单点、性能差），
 * 业务层用最终一致方案，按场景选：
 *
 * <pre>
 * TCC          强一致性要求高、参与方能改造（Try 预留资源）→ 扣库存/扣余额
 * 本地消息表    通知型、可容忍延迟 → 下单后通知 ERP/财务（五系统 Outbox 就是这个）
 * 最大努力通知  对方不可控 → 支付回调重试
 * </pre>
 *
 * <p>TCC 三阶段：Try 预留资源（冻结库存而非真扣）、Confirm 真正执行、
 * Cancel 释放预留。三个经典坑必须处理（本类全部模拟）：
 * <ul>
 *   <li><b>空回滚</b>：Try 没执行（网络丢包）却收到 Cancel——Cancel 要能识别
 *       "没 Try 过"并直接成功，不能报错卡死事务。</li>
 *   <li><b>悬挂</b>：Cancel 先于 Try 到达（Try 超时重发），之后 Try 才到——
 *       Try 必须拒绝已回滚的事务，否则资源被冻结没人释放。</li>
 *   <li><b>幂等</b>：Confirm/Cancel 会被协调者重试，每一步都要幂等。</li>
 * </ul>
 * 解法统一：参与方记一张事务状态表（txId → 状态），每步先查状态再执行。
 *
 * <p>本地消息表（Outbox）：本地事务里同时写业务表 + 消息表（同库同事务，
 * 要么都成要么都败），后台 relay 轮询未投递消息发 MQ，成功后标记已投递；
 * 投递可能重复（发完没来得及标记就崩溃）→ 消费端幂等兜底。
 * 这解决了"DB 写成功但消息没发出去"的双写不一致——五系统事件投递正是此模式。
 */
public class DistributedTxSim {

    // ---------------------------------------------------------------- TCC

    public enum TxState {TRIED, CONFIRMED, CANCELLED}

    /** TCC 参与方：以"库存冻结"为例。available 可用、frozen 冻结、deducted 已扣。 */
    public static class TccParticipant {
        private final String name;
        private int available;
        private int frozen;
        private final Map<String, TxState> txLog = new HashMap<>(); // 事务状态表：防空回滚/悬挂/重复
        private final Map<String, Integer> txAmount = new HashMap<>();

        public TccParticipant(String name, int initialStock) {
            this.name = name;
            this.available = initialStock;
        }

        /** Try：预留资源。已回滚的事务拒绝 Try（防悬挂）；重复 Try 幂等。 */
        public synchronized boolean tryReserve(String txId, int amount) {
            TxState state = txLog.get(txId);
            if (state == TxState.CANCELLED) return false; // 悬挂防护：Cancel 已到，Try 不许再冻结
            if (state == TxState.TRIED) return true;      // 幂等重试
            if (available < amount) return false;
            available -= amount;
            frozen += amount;
            txLog.put(txId, TxState.TRIED);
            txAmount.put(txId, amount);
            return true;
        }

        /** Confirm：真正扣减。重复 Confirm 幂等。 */
        public synchronized boolean confirm(String txId) {
            TxState state = txLog.get(txId);
            if (state == TxState.CONFIRMED) return true;
            if (state != TxState.TRIED) return false;
            frozen -= txAmount.get(txId);
            txLog.put(txId, TxState.CONFIRMED);
            return true;
        }

        /** Cancel：释放预留。没 Try 过的 Cancel 是空回滚，直接成功并留痕防悬挂。 */
        public synchronized boolean cancel(String txId) {
            TxState state = txLog.get(txId);
            if (state == TxState.CANCELLED) return true; // 幂等
            if (state == null) {
                txLog.put(txId, TxState.CANCELLED); // 空回滚留痕：之后 Try 到达会被拒绝
                return true;
            }
            if (state == TxState.CONFIRMED) return false; // 已确认不能再回滚
            frozen -= txAmount.get(txId);
            available += txAmount.get(txId);
            txLog.put(txId, TxState.CANCELLED);
            return true;
        }

        public int available() {
            return available;
        }

        public int frozen() {
            return frozen;
        }

        public String name() {
            return name;
        }
    }

    /** TCC 协调者：全 Try 成功才 Confirm，任一失败全 Cancel。 */
    public static class TccCoordinator {
        public boolean execute(String txId, List<TccParticipant> participants, int amount) {
            for (TccParticipant p : participants) {
                if (!p.tryReserve(txId, amount)) {
                    participants.forEach(x -> x.cancel(txId)); // 回滚所有参与方（含没 Try 的，空回滚安全）
                    return false;
                }
            }
            participants.forEach(p -> p.confirm(txId));
            return true;
        }
    }

    // ---------------------------------------------------------------- 本地消息表 Outbox

    public enum MessageStatus {PENDING, SENT}

    public static class OutboxMessage {
        public final String id;
        public final String topic;
        public final String payload;
        public MessageStatus status = MessageStatus.PENDING;
        public int attempts;

        OutboxMessage(String id, String topic, String payload) {
            this.id = id;
            this.topic = topic;
            this.payload = payload;
        }
    }

    /**
     * Outbox 存储：业务数据与消息同"库"，本地事务原子写入。
     * 用 synchronized 模拟单库事务的原子性；真实实现是同一 DB 事务两条 INSERT。
     */
    public static class OutboxStore {
        private final Map<String, String> orders = new HashMap<>();
        private final List<OutboxMessage> outbox = new ArrayList<>();
        private int seq;

        /** 本地事务：订单 + 消息要么都写要么都不写——这是 Outbox 的全部魔法。 */
        public synchronized String createOrderWithEvent(String orderId, String detail) {
            orders.put(orderId, detail);
            String msgId = "outbox-" + (++seq);
            outbox.add(new OutboxMessage(msgId, "order-events", orderId + ":" + detail));
            return msgId;
        }

        public synchronized List<OutboxMessage> pendingMessages() {
            return outbox.stream().filter(m -> m.status == MessageStatus.PENDING).toList();
        }

        public synchronized void markSent(String msgId) {
            outbox.stream().filter(m -> m.id.equals(msgId)).findFirst()
                    .ifPresent(m -> m.status = MessageStatus.SENT);
        }

        public synchronized int orderCount() {
            return orders.size();
        }
    }

    /** Relay：轮询未投递消息发往 MQ，失败留待下轮重试（at-least-once 投递）。 */
    public static class OutboxRelay {
        private final OutboxStore store;
        private final MiniMq.Broker broker;

        public OutboxRelay(OutboxStore store, MiniMq.Broker broker) {
            this.store = store;
            this.broker = broker;
        }

        /** 投递一轮，返回成功数。failBeforeMark 模拟"发成功但标记前崩溃"→ 下轮重发。 */
        public int relayOnce(boolean failBeforeMark) {
            int sent = 0;
            for (OutboxMessage msg : store.pendingMessages()) {
                msg.attempts++;
                broker.send(msg.topic, msg.id, msg.payload);
                if (failBeforeMark) {
                    return sent; // 崩溃：消息已进 MQ 但状态还是 PENDING，下轮会重复投递
                }
                store.markSent(msg.id);
                sent++;
            }
            return sent;
        }
    }

    /** 消费端幂等：处理过的消息 ID 记下来，重复投递直接跳过。 */
    public static class IdempotentConsumer {
        private final Set<String> handled = new HashSet<>();
        private final List<String> effects = new ArrayList<>();

        public synchronized boolean handle(MiniMq.Message msg) {
            // Outbox 消息以 outbox id 作 key 投递，用 payload 前的业务键去重亦可
            String dedupKey = msg.key();
            if (!handled.add(dedupKey)) return false;
            effects.add(msg.payload());
            return true;
        }

        public List<String> effects() {
            return List.copyOf(effects);
        }
    }

    public static void main(String[] args) {
        // TCC：库存 + 余额两个参与方
        TccParticipant stock = new TccParticipant("ERP库存", 100);
        TccParticipant balance = new TccParticipant("财务余额", 50);
        boolean ok = new TccCoordinator().execute("tx-1", List.of(stock, balance), 30);
        System.out.println("TCC 成功=" + ok + " 库存可用=" + stock.available() + " 余额可用=" + balance.available());
        boolean fail = new TccCoordinator().execute("tx-2", List.of(stock, balance), 30);
        System.out.println("TCC 余额不足回滚=" + !fail + " 库存可用=" + stock.available()
                + "（Try 的冻结已释放）冻结=" + stock.frozen());

        // Outbox 全链：本地事务 → relay 投递（模拟崩溃重发）→ 消费幂等
        OutboxStore store = new OutboxStore();
        MiniMq.Broker broker = new MiniMq.Broker();
        broker.createTopic("order-events", 2);
        store.createOrderWithEvent("order-1001", "已下单");
        OutboxRelay relay = new OutboxRelay(store, broker);
        relay.relayOnce(true);  // 发出去了但没标记（崩溃）
        relay.relayOnce(false); // 重启后重发 → MQ 里有两条
        MiniMq.ConsumerGroup group = new MiniMq.ConsumerGroup(broker, "erp", "order-events", 3);
        IdempotentConsumer consumer = new IdempotentConsumer();
        group.poll().forEach(consumer::handle);
        System.out.println("Outbox 重复投递后消费副作用=" + consumer.effects() + "（只生效一次）");
    }
}
