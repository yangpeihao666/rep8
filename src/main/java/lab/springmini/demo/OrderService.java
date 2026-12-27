package lab.springmini.demo;

/** 订货服务接口：组合定价与库存完成下单。 */
public interface OrderService {

    /** 下单结果。 */
    record OrderResult(String sku, int qty, int totalPriceCents, boolean success, String message) {
    }

    OrderResult placeOrder(String sku, int qty);
}
