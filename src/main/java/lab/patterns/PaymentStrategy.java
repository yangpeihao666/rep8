package lab.patterns;

import java.util.EnumMap;
import java.util.Map;

/**
 * 策略模式。场景：订货系统支付渠道——集团余额、微信、支付宝、货到付款，
 * 每种渠道的扣款流程/手续费不同，且运行时由用户选择。
 *
 * <p>为什么用策略：把"一堆 if-else 判断渠道"换成"每个渠道一个类、统一接口"，
 * 新增渠道只加一个类不改旧代码（开闭原则），每个渠道可独立单测。
 * 与工厂的区别：工厂解决"造哪个对象"，策略解决"用哪种算法"，常组合使用
 * （工厂按渠道码取出策略对象）。
 *
 * <p><b>何时不用</b>：只有一两种渠道且长期不变时，if-else 更直白；
 * 策略类只有一行逻辑时可用 lambda（函数式接口）代替建类。
 * 另外策略对象应无状态（或状态与单次支付绑定），否则并发共用会串数据。
 */
public final class PaymentStrategy {

    private PaymentStrategy() {}

    public enum Channel { BALANCE, WECHAT, ALIPAY, COD }

    /** 支付结果：金额用分（long）不用 double——钱不能用浮点，这是财务系统的铁律。 */
    public record PayResult(Channel channel, long amountCents, long feeCents, boolean success, String message) {}

    public interface PayStrategy {
        Channel channel();
        PayResult pay(long amountCents);
    }

    /** 集团余额：内部结算无手续费。 */
    public static final class BalancePay implements PayStrategy {
        public Channel channel() { return Channel.BALANCE; }
        public PayResult pay(long amountCents) {
            return new PayResult(channel(), amountCents, 0, true, "集团余额扣款成功");
        }
    }

    /** 微信：手续费 0.6%（演示值）。 */
    public static final class WeChatPay implements PayStrategy {
        public Channel channel() { return Channel.WECHAT; }
        public PayResult pay(long amountCents) {
            long fee = Math.round(amountCents * 0.006);
            return new PayResult(channel(), amountCents, fee, true, "微信支付成功");
        }
    }

    /** 支付宝：手续费 0.55%（演示值）。 */
    public static final class AlipayPay implements PayStrategy {
        public Channel channel() { return Channel.ALIPAY; }
        public PayResult pay(long amountCents) {
            long fee = Math.round(amountCents * 0.0055);
            return new PayResult(channel(), amountCents, fee, true, "支付宝支付成功");
        }
    }

    /** 货到付款：不扣款，生成应收单交财务系统跟进。 */
    public static final class CodPay implements PayStrategy {
        public Channel channel() { return Channel.COD; }
        public PayResult pay(long amountCents) {
            return new PayResult(channel(), amountCents, 0, true, "货到付款，已生成应收单");
        }
    }

    /** 上下文：持有策略注册表，运行时按渠道切换，不写 if-else 链。 */
    public static final class PaymentService {
        private final Map<Channel, PayStrategy> strategies = new EnumMap<>(Channel.class);

        public PaymentService register(PayStrategy strategy) {
            strategies.put(strategy.channel(), strategy);
            return this;
        }

        public PayResult pay(Channel channel, long amountCents) {
            if (amountCents <= 0) {
                throw new IllegalArgumentException("支付金额必须为正（分）");
            }
            PayStrategy strategy = strategies.get(channel);
            if (strategy == null) {
                throw new IllegalStateException("支付渠道未启用: " + channel);
            }
            return strategy.pay(amountCents);
        }

        public static PaymentService withDefaults() {
            return new PaymentService()
                    .register(new BalancePay())
                    .register(new WeChatPay())
                    .register(new AlipayPay())
                    .register(new CodPay());
        }
    }

    public static void main(String[] args) {
        PaymentService service = PaymentService.withDefaults();
        for (Channel c : Channel.values()) {
            PayResult r = service.pay(c, 100_00);
            System.out.println(c + " 金额=" + r.amountCents() + "分 手续费=" + r.feeCents()
                    + "分 " + r.message());
        }
    }
}
