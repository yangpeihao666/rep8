package lab.level3;

import lab.level3.distributed.CacheConsistencySim;
import lab.level3.distributed.DistributedLockSim;
import lab.level3.distributed.DistributedTxSim;
import lab.level3.distributed.MiniMq;
import lab.level3.distributed.ShardingRouter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 分布式五专题：缓存一致性 / 锁 / 分片 / MQ / TCC+Outbox。 */
class DistributedTest {

    @Test
    void 缓存一致性四方案脏窗口对照() {
        assertEquals("980", CacheConsistencySim.deleteFirstDirtyWindow(),
                "先删后更：脏值回填后长期存在");
        assertEquals("1080", CacheConsistencySim.updateFirstConverges(),
                "先更后删：最终一致");
        assertEquals("1080", CacheConsistencySim.delayedDoubleDeleteConverges(),
                "延迟双删：第二次删清掉脏回填");
        assertEquals("980->1080", CacheConsistencySim.binlogSubscriptionConverges(),
                "订阅 binlog：窗口期旧值，消费后收敛");
        assertEquals("980", CacheConsistencySim.updateFirstDeleteFails(),
                "删失败无兜底则长期脏——生产必须配重试/binlog");
    }

    @Test
    void Redis锁互斥过期看门狗防误删() {
        DistributedLockSim.FakeClock clock = new DistributedLockSim.FakeClock();
        DistributedLockSim.RedisLock lock = new DistributedLockSim.RedisLock(clock);
        String tokenA = lock.tryLock("order:1", 30_000);
        assertNotNull(tokenA);
        assertNull(lock.tryLock("order:1", 30_000), "互斥：B 抢不到");
        assertFalse(lock.unlock("order:1", "别人的token"), "防误删：token 不对删不掉");

        clock.advance(20_000);
        assertTrue(lock.renew("order:1", tokenA, 30_000), "看门狗续期");
        clock.advance(20_000); // 距首次加锁已 40s，超过原 TTL
        assertTrue(lock.isLocked("order:1"), "续期后锁仍在");
        assertNull(lock.tryLock("order:1", 30_000));

        clock.advance(31_000); // 续期后也过期了（业务卡死，看门狗停了）
        String tokenB = lock.tryLock("order:1", 30_000);
        assertNotNull(tokenB, "过期自动释放，防死锁");
        assertFalse(lock.unlock("order:1", tokenA), "A 的迟到解锁不能删 B 的锁");
        assertTrue(lock.unlock("order:1", tokenB));
    }

    @Test
    void DB唯一键锁与ZK公平队列() {
        DistributedLockSim.FakeClock clock = new DistributedLockSim.FakeClock();
        DistributedLockSim.DbLock db = new DistributedLockSim.DbLock(clock);
        assertTrue(db.tryLock("nightly-job", "node1", 60_000));
        assertFalse(db.tryLock("nightly-job", "node2", 60_000));
        assertFalse(db.unlock("nightly-job", "node2"), "带 owner 条件防误删");
        clock.advance(61_000);
        assertEquals(1, db.purgeExpired(), "DB 方案靠定时清理过期行防死锁");
        assertTrue(db.tryLock("nightly-job", "node2", 60_000));

        DistributedLockSim.ZkLock zk = new DistributedLockSim.ZkLock();
        String a = zk.enqueue("A");
        String b = zk.enqueue("B");
        String c = zk.enqueue("C");
        assertTrue(zk.isHolder(a));
        assertFalse(zk.isHolder(b));
        zk.release(a); // A 会话断开/主动释放
        assertTrue(zk.isHolder(b), "ZK 按排队顺序公平交接");
        zk.release(b);
        assertTrue(zk.isHolder(c));
    }

    @Test
    void 分片路由扩容迁移与跨分片查询() {
        Map<Integer, Integer> dist = ShardingRouter.distribution(4, 10_000);
        dist.values().forEach(n -> assertTrue(n > 2_000 && n < 3_000, "hash 分布应接近均分: " + dist));

        double ratio = ShardingRouter.migrationRatio(4, 8, 10_000);
        assertTrue(ratio > 0.3, "hash 扩容迁移比例大: " + ratio);

        ShardingRouter.PreShardedRouter pre = new ShardingRouter.PreShardedRouter(1024, 4);
        int movedLogical = pre.expandTo(8);
        assertTrue(movedLogical > 0 && movedLogical <= 1024);

        ShardingRouter.RangeRouter range = new ShardingRouter.RangeRouter()
                .addRange(0, 0).addRange(1_000_000, 1);
        assertEquals(0, range.route(500));
        assertEquals(1, range.route(1_500_000));

        Map<Integer, List<ShardingRouter.Order>> shards = Map.of(
                0, List.of(new ShardingRouter.Order(1, 10, 500), new ShardingRouter.Order(2, 10, 900)),
                1, List.of(new ShardingRouter.Order(3, 20, 700), new ShardingRouter.Order(4, 20, 100)));
        List<ShardingRouter.Order> top2 = ShardingRouter.crossShardTopN(shards, 2);
        assertEquals(List.of(900L, 700L), top2.stream().map(ShardingRouter.Order::amount).toList());
    }

    @Test
    void MQ消费组offset与幂等死信() {
        MiniMq.Broker broker = new MiniMq.Broker();
        broker.createTopic("order-events", 4);
        broker.send("order-events", "order-1", "已下单");
        broker.send("order-events", "order-1", "已支付");
        broker.send("order-events", "order-2", "已下单");

        MiniMq.ConsumerGroup erp = new MiniMq.ConsumerGroup(broker, "erp", "order-events", 2);
        MiniMq.ConsumerGroup finance = new MiniMq.ConsumerGroup(broker, "finance", "order-events", 2);
        assertEquals(3, erp.poll().size());
        assertEquals(3, finance.poll().size(), "不同消费组各一份全量");

        // poll 不 commit = 崩溃重投同一批
        assertEquals(3, erp.poll().size(), "未提交 offset 会重投");
        erp.commit();
        assertEquals(0, erp.poll().size(), "提交后进度推进");

        // 幂等：同一条消息处理两次只生效一次
        MiniMq.Message msg = finance.poll().get(0);
        AtomicInteger handled = new AtomicInteger();
        assertTrue(finance.consumeIdempotent(msg, m -> handled.incrementAndGet()));
        assertFalse(finance.consumeIdempotent(msg, m -> handled.incrementAndGet()));
        assertEquals(1, handled.get());

        // 死信：毒丸消息重试超限进死信，不堵分区
        MiniMq.Message poison = broker.send("order-events", "order-9", "毒丸");
        for (int i = 0; i < 3; i++) {
            assertThrows(RuntimeException.class, () ->
                    finance.consumeIdempotent(poison, m -> { throw new RuntimeException("处理失败"); }));
        }
        assertEquals(1, finance.deadLetters().size());
        assertEquals(poison.id(), finance.deadLetters().get(0).id());
    }

    @Test
    void TCC成功回滚空回滚悬挂幂等() {
        DistributedTxSim.TccParticipant stock = new DistributedTxSim.TccParticipant("库存", 100);
        DistributedTxSim.TccParticipant balance = new DistributedTxSim.TccParticipant("余额", 50);
        DistributedTxSim.TccCoordinator coord = new DistributedTxSim.TccCoordinator();

        assertTrue(coord.execute("tx-1", List.of(stock, balance), 30));
        assertEquals(70, stock.available());
        assertEquals(20, balance.available());
        assertEquals(0, stock.frozen());

        assertFalse(coord.execute("tx-2", List.of(stock, balance), 30), "余额不足应整体回滚");
        assertEquals(70, stock.available(), "Try 冻结的库存已释放");
        assertEquals(0, stock.frozen());

        // 空回滚：没 Try 过直接 Cancel 不报错
        assertTrue(stock.cancel("tx-never-tried"));
        // 悬挂：Cancel 已到，迟到的 Try 必须被拒绝
        assertFalse(stock.tryReserve("tx-never-tried", 10));
        assertEquals(70, stock.available());

        // 幂等：重复 Confirm/Cancel 不重复扣减/释放
        assertTrue(stock.tryReserve("tx-3", 10));
        assertTrue(stock.tryReserve("tx-3", 10));
        assertEquals(60, stock.available());
        assertTrue(stock.confirm("tx-3"));
        assertTrue(stock.confirm("tx-3"));
        assertEquals(0, stock.frozen());
        assertFalse(stock.cancel("tx-3"), "已 Confirm 不能再 Cancel");
    }

    @Test
    void Outbox本地事务投递重试消费幂等全链() {
        DistributedTxSim.OutboxStore store = new DistributedTxSim.OutboxStore();
        MiniMq.Broker broker = new MiniMq.Broker();
        broker.createTopic("order-events", 2);
        store.createOrderWithEvent("order-1001", "已下单");
        assertEquals(1, store.orderCount());
        assertEquals(1, store.pendingMessages().size());

        DistributedTxSim.OutboxRelay relay = new DistributedTxSim.OutboxRelay(store, broker);
        relay.relayOnce(true);  // 发出但标记前崩溃
        assertEquals(1, store.pendingMessages().size(), "未标记，下轮重发");
        assertEquals(1, relay.relayOnce(false));
        assertEquals(0, store.pendingMessages().size());

        // MQ 里有两条重复消息，消费端幂等只生效一次
        MiniMq.ConsumerGroup group = new MiniMq.ConsumerGroup(broker, "erp", "order-events", 3);
        List<MiniMq.Message> batch = group.poll();
        assertEquals(2, batch.size(), "at-least-once 投递产生重复");
        DistributedTxSim.IdempotentConsumer consumer = new DistributedTxSim.IdempotentConsumer();
        List<Boolean> results = new CopyOnWriteArrayList<>();
        batch.forEach(m -> results.add(consumer.handle(m)));
        assertEquals(List.of(true, false), results);
        assertEquals(1, consumer.effects().size());
    }
}
