package lab.springmini.demo;

import lab.springmini.MiniApplicationContext;

/**
 * 专题3 Demo：包扫描启动容器 -&gt; 取 OrderService 下单，
 * 观察日志/耗时切面的洋葱顺序、事务事件、单例与循环依赖。
 */
public class SpringMiniDemo {

    public static void main(String[] args) {
        try (MiniApplicationContext ctx = MiniApplicationContext.scanPackage("lab.springmini.demo")) {
            System.out.println("已注册 Bean：" + ctx.beanNames());

            OrderService orderService = ctx.getBean(OrderService.class);
            System.out.println("OrderService 是否为 JDK 代理：" + orderService.getClass().getName());

            System.out.println("\n--- 下单 SKU-TEA x2 ---");
            OrderService.OrderResult result = orderService.placeOrder("SKU-TEA", 2);
            System.out.println("结果：" + result);

            System.out.println("\n--- 下单未知商品（触发事务回滚）---");
            try {
                orderService.placeOrder("SKU-UNKNOWN", 1);
            } catch (IllegalArgumentException e) {
                System.out.println("捕获异常：" + e.getMessage());
            }
            System.out.println("事务事件：" + ctx.txManager().events());

            System.out.println("\n--- 单例与循环依赖 ---");
            System.out.println("两次 getBean 同一对象：" + (ctx.getBean(OrderService.class) == orderService));
            CircularA a = ctx.getBean(CircularA.class);
            System.out.println("CircularA.b.a == CircularA 本身：" + (a.b().a() == a));
        }
    }
}
