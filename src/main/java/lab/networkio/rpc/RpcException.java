package lab.networkio.rpc;

/** RPC 调用失败：网络错误、协议错误，或服务端方法抛出的异常（保留其类型名和消息）。 */
public class RpcException extends RuntimeException {

    private final String remoteErrorType;

    public RpcException(String message) {
        super(message);
        this.remoteErrorType = null;
    }

    public RpcException(String message, Throwable cause) {
        super(message, cause);
        this.remoteErrorType = null;
    }

    public RpcException(String remoteErrorType, String remoteMessage) {
        super("远程调用异常 [" + remoteErrorType + "] " + remoteMessage);
        this.remoteErrorType = remoteErrorType;
    }

    /** 服务端异常的完整类名，本地错误时为 null。 */
    public String remoteErrorType() {
        return remoteErrorType;
    }
}
