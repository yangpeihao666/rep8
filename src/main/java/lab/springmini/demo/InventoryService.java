package lab.springmini.demo;

/** 库存服务接口。 */
public interface InventoryService {
    /** 预留库存，成功返回 true，库存不足返回 false。 */
    boolean reserve(String sku, int qty);

    int stockOf(String sku);
}
