package lab.springmini.demo;

/** 定价服务接口。依赖方只依赖接口，具体实现由容器注入——这就是依赖倒置。 */
public interface PricingService {
    /** 返回某商品 qty 件的总价（单位：分，避免浮点金额）。 */
    int totalPriceCents(String sku, int qty);
}
