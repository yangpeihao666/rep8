package lab.springmini.demo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import lab.springmini.annotation.Component;

/** 库存实现：内存库存。单例 Bean 持有可变状态时要注意线程安全，这里用 ConcurrentHashMap。 */
@Component
public class DefaultInventoryService implements InventoryService {

    private final Map<String, Integer> stock = new ConcurrentHashMap<>(Map.of(
            "SKU-TEA", 10,
            "SKU-RICE", 3));

    @Override
    public synchronized boolean reserve(String sku, int qty) {
        int current = stock.getOrDefault(sku, 0);
        if (current < qty) {
            return false;
        }
        stock.put(sku, current - qty);
        return true;
    }

    @Override
    public int stockOf(String sku) {
        return stock.getOrDefault(sku, 0);
    }
}
