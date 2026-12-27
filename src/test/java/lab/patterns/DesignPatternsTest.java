package lab.patterns;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DesignPatternsTest {

    @Test
    void enumSingletonIsUnique() {
        assertSame(SingletonDemo.PortalConfig.INSTANCE, SingletonDemo.PortalConfig.INSTANCE);
        assertEquals(30, SingletonDemo.PortalConfig.INSTANCE.sessionTimeoutMinutes());
    }

    @Test
    void dclSingletonUniqueUnderConcurrency() throws Exception {
        SingletonDemo.OrderNoGenerator.resetForTest();
        Set<SingletonDemo.OrderNoGenerator> instances = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch done = new CountDownLatch(16);
        for (int i = 0; i < 16; i++) {
            pool.submit(() -> {
                instances.add(SingletonDemo.OrderNoGenerator.getInstance());
                done.countDown();
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertEquals(1, instances.size(), "并发首次获取只能创建一个实例");
        String no1 = SingletonDemo.OrderNoGenerator.getInstance().nextOrderNo();
        String no2 = SingletonDemo.OrderNoGenerator.getInstance().nextOrderNo();
        assertNotEquals(no1, no2);
    }

    @Test
    void factoryCreatesByTypeAndCode() {
        assertEquals("门店小程序",
                OrderChannelFactory.create(OrderChannelFactory.ChannelType.MINI_PROGRAM).channelName());
        assertTrue(OrderChannelFactory.createByCode("EDI").normalize(" abc ").contains("ABC"));
        assertTrue(OrderChannelFactory.createByCode("TEL").normalize("米饭x10").contains("人工复核"));
        assertThrows(IllegalArgumentException.class, () -> OrderChannelFactory.createByCode("FAX"));
    }

    @Test
    void paymentStrategiesComputeFees() {
        PaymentStrategy.PaymentService service = PaymentStrategy.PaymentService.withDefaults();
        assertEquals(0, service.pay(PaymentStrategy.Channel.BALANCE, 100_00).feeCents());
        assertEquals(60, service.pay(PaymentStrategy.Channel.WECHAT, 100_00).feeCents());
        assertEquals(55, service.pay(PaymentStrategy.Channel.ALIPAY, 100_00).feeCents());
        assertTrue(service.pay(PaymentStrategy.Channel.COD, 100_00).message().contains("应收"));
        assertThrows(IllegalArgumentException.class,
                () -> service.pay(PaymentStrategy.Channel.BALANCE, 0));
        // 未注册渠道应明确报错而不是 NPE
        PaymentStrategy.PaymentService partial = new PaymentStrategy.PaymentService()
                .register(new PaymentStrategy.BalancePay());
        assertThrows(IllegalStateException.class,
                () -> partial.pay(PaymentStrategy.Channel.WECHAT, 100));
    }

    @Test
    void templateMethodFixesFlowAndValidates() {
        String csv = new ReportExportTemplate.SalesDailyCsvExporter(
                List.of("赤羽店,1250000")).export();
        assertTrue(csv.startsWith("门店,销售额(分)"));
        assertTrue(csv.contains("赤羽店"));

        String json = new ReportExportTemplate.InventoryJsonExporter(List.of("大米,500")).export();
        assertTrue(json.contains("大米,500"));

        assertThrows(IllegalStateException.class,
                () -> new ReportExportTemplate.SalesDailyCsvExporter(List.of()).export(),
                "空数据拒绝导出（骨架中的校验步）");
        assertThrows(IllegalStateException.class,
                () -> new ReportExportTemplate.InventoryJsonExporter(List.of("大米,-5")).export(),
                "子类加严校验：负库存拒绝");
    }

    @Test
    void observerNotifiesAllAndIsolatesFailures() {
        OrderObserver.InventoryListener inventory = new OrderObserver.InventoryListener();
        OrderObserver.FinanceListener finance = new OrderObserver.FinanceListener();
        OrderObserver.OrderEventBus bus = new OrderObserver.OrderEventBus()
                .register(inventory)
                .register(e -> { throw new RuntimeException("通知服务挂了"); })
                .register(finance);
        List<String> failures = bus.publish(
                new OrderObserver.OrderEvent(OrderObserver.OrderEventType.CREATED, "ORD-1", 500_00));
        assertEquals(1, failures.size(), "失败被收集报告");
        assertEquals(1, inventory.deductedOrders(), "一个监听器失败不影响其他监听器");
        assertEquals(500_00, finance.receivableCents());

        bus.publish(new OrderObserver.OrderEvent(
                OrderObserver.OrderEventType.CANCELLED, "ORD-1", 500_00));
        assertEquals(0, finance.receivableCents(), "取消订单冲减应收");
    }

    @Test
    void approvalChainRoutesByAmount() {
        ApprovalChain.Approver chain = ApprovalChain.standardChain();
        assertEquals("店长", chain.approve(req(500_00)).approver());
        assertEquals("店长", chain.approve(req(1_000_00)).approver(), "边界值含上限");
        assertEquals("区域经理", chain.approve(req(1_000_01)).approver());
        assertEquals("财务总监", chain.approve(req(30_000_00)).approver());
        assertEquals("总经理", chain.approve(req(200_000_00)).approver());
        ApprovalChain.ApprovalResult rejected = chain.approve(req(900_000_00));
        assertFalse(rejected.approved());
        assertTrue(rejected.reason().contains("董事会"));
    }

    private ApprovalChain.PurchaseRequest req(long amountCents) {
        return new ApprovalChain.PurchaseRequest("赤羽店", "食材采购", amountCents);
    }

    @Test
    void decoratorStacksChannelsInOrder() {
        NotifierDecorator.Notifier plain = new NotifierDecorator.PortalNotifier();
        assertEquals(1, plain.send("店长", "菜单更新").size());

        NotifierDecorator.Notifier urgent = new NotifierDecorator.WeChatWorkDecorator(
                new NotifierDecorator.SmsDecorator(new NotifierDecorator.PortalNotifier()));
        List<String> channels = urgent.send("店长", "冷链异常");
        assertEquals(3, channels.size());
        assertTrue(channels.get(0).startsWith("站内信"), "先委托内层");
        assertTrue(channels.get(1).startsWith("短信"));
        assertTrue(channels.get(2).startsWith("企业微信"), "叠加顺序即触达顺序");
    }
}
