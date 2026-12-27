package lab.networkio.rpc;

import java.io.Serializable;

/**
 * RPC 响应帧：成功带返回值，失败带异常类型名和消息。
 * 只传异常的类名+消息而不是异常对象本身，是因为客户端未必有那个异常类，
 * 且异常对象序列化常带不可序列化的字段——真实框架也普遍这样处理。
 */
public record RpcResponse(boolean success, Object result,
                          String errorType, String errorMessage) implements Serializable {

    public static RpcResponse ok(Object result) {
        return new RpcResponse(true, result, null, null);
    }

    public static RpcResponse error(Throwable e) {
        return new RpcResponse(false, null, e.getClass().getName(), String.valueOf(e.getMessage()));
    }
}
