package lab.springmini.demo;

import java.util.Map;

import lab.springmini.annotation.Component;

/** 定价实现：内存价目表。@Component 让它被包扫描发现。 */
@Component
public class DefaultPricingService implements PricingService {

    private final Map<String, Integer> priceCents = Map.of(
            "SKU-TEA", 1299,
            "SKU-RICE", 2599);

    @Override
    public int totalPriceCents(String sku, int qty) {
        Integer unit = priceCents.get(sku);
        if (unit == null) {
            throw new IllegalArgumentException("未知商品：" + sku);
        }
        return unit * qty;
    }
}
