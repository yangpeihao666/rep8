package lab.patterns;

/**
 * 工厂模式。场景：订货系统接入多渠道订单——门店小程序、供应商 EDI、电话录入，
 * 每种渠道的报文解析方式不同，调用方只想拿到统一的处理器接口。
 *
 * <p>为什么用工厂：把"根据类型 new 哪个实现类"的知识收拢到一处，
 * 调用方不依赖具体类；新增渠道只改工厂一处（开闭原则的弱化版）。
 * 这里是简单工厂（静态方法 + switch）；当创建逻辑本身也要多态/可扩展时，
 * 升级为工厂方法（子类决定造什么）或抽象工厂（造一族配套对象，如不同数据库的 DAO 家族）。
 *
 * <p><b>何时不用</b>：只有一种实现、或创建逻辑就是个无参构造时，
 * 工厂只是多一层转发，new 就完了。Spring 项目里多数"工厂"被容器注入取代，
 * 工厂主要留在"运行时按参数选实现"的场景（如按渠道码选处理器）。
 */
public final class OrderChannelFactory {

    private OrderChannelFactory() {}

    public enum ChannelType { MINI_PROGRAM, EDI, PHONE }

    /** 渠道处理器：把渠道原始报文归一化成内部订单描述。 */
    public interface OrderChannelHandler {
        String channelName();
        String normalize(String rawPayload);
    }

    private static final class MiniProgramHandler implements OrderChannelHandler {
        public String channelName() { return "门店小程序"; }
        public String normalize(String raw) { return "[小程序订单] " + raw.trim(); }
    }

    private static final class EdiHandler implements OrderChannelHandler {
        public String channelName() { return "供应商EDI"; }
        public String normalize(String raw) { return "[EDI订单] " + raw.trim().toUpperCase(); }
    }

    private static final class PhoneHandler implements OrderChannelHandler {
        public String channelName() { return "电话录入"; }
        public String normalize(String raw) { return "[电话订单-需人工复核] " + raw.trim(); }
    }

    /** 工厂方法：调用方只认 ChannelType 和接口，不认具体类。 */
    public static OrderChannelHandler create(ChannelType type) {
        return switch (type) {
            case MINI_PROGRAM -> new MiniProgramHandler();
            case EDI -> new EdiHandler();
            case PHONE -> new PhoneHandler();
        };
    }

    /** 按外部渠道码创建（渠道码来自报文/配置，未知码直接抛错而不是返回 null 让 NPE 远处爆发）。 */
    public static OrderChannelHandler createByCode(String code) {
        return switch (code) {
            case "MP" -> create(ChannelType.MINI_PROGRAM);
            case "EDI" -> create(ChannelType.EDI);
            case "TEL" -> create(ChannelType.PHONE);
            default -> throw new IllegalArgumentException("未知订货渠道码: " + code);
        };
    }

    public static void main(String[] args) {
        for (String code : new String[]{"MP", "EDI", "TEL"}) {
            OrderChannelHandler h = OrderChannelFactory.createByCode(code);
            System.out.println(h.channelName() + " -> " + h.normalize("  米饭x10 "));
        }
    }
}
