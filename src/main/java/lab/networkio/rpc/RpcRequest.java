package lab.networkio.rpc;

import java.io.Serializable;

/**
 * RPC 请求帧：要调哪个接口的哪个方法、参数类型和参数值。
 * <p>
 * 为什么要带 paramTypes：Java 有方法重载，只靠方法名无法确定调哪个，
 * 服务端反射查找时需要参数类型列表。真实 RPC 框架（Dubbo/gRPC）传的
 * 也是同类信息，只是序列化换成了 JSON/Protobuf 等跨语言格式；
 * 这里用 Java 原生序列化，简单但只能 Java 对 Java，且有安全风险，仅供学习。
 */
public record RpcRequest(String interfaceName, String methodName,
                         Class<?>[] paramTypes, Object[] args) implements Serializable {
}
