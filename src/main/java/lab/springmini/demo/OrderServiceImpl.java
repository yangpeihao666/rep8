package lab.springmini.demo;

import lab.springmini.annotation.Autowired;
import lab.springmini.annotation.Component;
import lab.springmini.annotation.Transactional;

/**
 * 订货实现，同时演示两种注入：
 * PricingService 走构造器注入（推荐：依赖不可变、对象一出生就完整、好测试），
 * InventoryService 走字段注入（简洁，但依赖被隐藏、无法 final）。
 */
@Component
public class OrderServiceImpl implements OrderService {

    private final PricingService pricingService;

    @Autowired
    private InventoryService inventoryService;

    // 只有一个构造器时 @Autowired 可省略，容器会直接用它并注入参数
    public OrderServiceImpl(PricingService pricingService) {
        this.pricingService = pricingService;
    }

    /**
     * @Transactional 让 AOP 代理把整个方法包进事务：
     * 正常返回提交，抛异常回滚。注意这只在「外部经代理调用」时生效。
     */
    @Override
    @Transactional
    public OrderResult placeOrder(String sku, int qty) {
        int total = pricingService.totalPriceCents(sku, qty);
        boolean reserved = inventoryService.reserve(sku, qty);
        if (!reserved) {
            return new OrderResult(sku, qty, total, false, "库存不足");
        }
        return new OrderResult(sku, qty, total, true, "下单成功");
    }
}
