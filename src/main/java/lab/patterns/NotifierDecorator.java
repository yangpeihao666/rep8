package lab.patterns;

import java.util.ArrayList;
import java.util.List;

/**
 * 装饰器模式。场景：门户通知渠道叠加——基础是站内信，重要通知再叠加短信、邮件、企业微信。
 * 渠道组合是运行时决定的（普通通知只站内信，审批待办要站内信+短信+企微）。
 *
 * <p>为什么不用继承：3 种渠道的组合有 2³=8 种，继承要写 8 个子类且每加一种渠道翻倍；
 * 装饰器把每种渠道做成一层包装，任意叠加、顺序可调，组合数不受类数限制。
 * Java IO 的 BufferedInputStream(FileInputStream) 就是教科书级装饰器。
 *
 * <p>与代理的区别：装饰器是"增强功能、调用方知情地层层套"；
 * 代理是"控制访问、调用方无感"（如事务代理、远程代理）。
 *
 * <p><b>何时不用</b>：组合固定只有一两种时直接写死更清楚；
 * 叠的层数多了排查问题要逐层拆（"短信到底发没发"），且每层顺序都有语义时
 * 应考虑用配置驱动的管道而非硬编码嵌套。
 */
public final class NotifierDecorator {

    private NotifierDecorator() {}

    public interface Notifier {
        /** 发送通知，返回实际触达的渠道列表（便于演示叠加效果）。 */
        List<String> send(String user, String message);
    }

    /** 基础通知：门户站内信（被装饰的对象）。 */
    public static final class PortalNotifier implements Notifier {
        public List<String> send(String user, String message) {
            return new ArrayList<>(List.of("站内信->" + user + ": " + message));
        }
    }

    /** 装饰器基类：持有被包装者，先委托再增强（或先增强再委托，顺序即语义）。 */
    public abstract static class NotifierDecoratorBase implements Notifier {
        protected final Notifier wrapped;
        protected NotifierDecoratorBase(Notifier wrapped) { this.wrapped = wrapped; }

        @Override
        public List<String> send(String user, String message) {
            List<String> channels = wrapped.send(user, message);
            channels.add(extraChannel(user, message));
            return channels;
        }

        protected abstract String extraChannel(String user, String message);
    }

    public static final class SmsDecorator extends NotifierDecoratorBase {
        public SmsDecorator(Notifier wrapped) { super(wrapped); }
        protected String extraChannel(String user, String message) {
            return "短信->" + user + ": " + message;
        }
    }

    public static final class EmailDecorator extends NotifierDecoratorBase {
        public EmailDecorator(Notifier wrapped) { super(wrapped); }
        protected String extraChannel(String user, String message) {
            return "邮件->" + user + ": " + message;
        }
    }

    public static final class WeChatWorkDecorator extends NotifierDecoratorBase {
        public WeChatWorkDecorator(Notifier wrapped) { super(wrapped); }
        protected String extraChannel(String user, String message) {
            return "企业微信->" + user + ": " + message;
        }
    }

    public static void main(String[] args) {
        Notifier plain = new PortalNotifier();
        System.out.println("普通通知: " + plain.send("店长", "本周菜单已更新"));

        Notifier urgent = new WeChatWorkDecorator(
                new SmsDecorator(new PortalNotifier()));
        System.out.println("重要通知: " + urgent.send("店长", "冷链温度异常，请立即处理"));

        Notifier all = new EmailDecorator(urgent);
        System.out.println("全渠道:   " + all.send("财务总监", "月度报表已生成"));
    }
}
