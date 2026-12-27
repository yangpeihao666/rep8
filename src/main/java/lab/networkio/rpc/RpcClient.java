package lab.networkio.rpc;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 迷你 RPC 客户端：用 JDK 动态代理把接口调用变成网络请求。
 * <p>
 * 调用方拿到的是一个「看起来像本地对象」的代理，方法一调，
 * InvocationHandler 就把接口名/方法名/参数打包发给服务端，
 * 等响应回来再把结果当作方法返回值交出去——
 * 这就是 RPC「像调本地方法一样调远程服务」的全部秘密，
 * 和专题3 的 AOP 代理是同一种技术、不同的用途。
 * <p>
 * 简化点：每次调用新建一条 TCP 连接。真实框架会做连接复用/连接池，
 * 因为建连的三次握手在高频调用下是纯开销。
 */
public final class RpcClient {

    private RpcClient() {
    }

    /** 为接口创建远程代理。host/port 指向 RpcServer。 */
    @SuppressWarnings("unchecked")
    public static <T> T create(Class<T> interfaceType, String host, int port) {
        if (!interfaceType.isInterface()) {
            throw new IllegalArgumentException("RPC 服务必须是接口：" + interfaceType.getName());
        }
        return (T) Proxy.newProxyInstance(interfaceType.getClassLoader(),
                new Class<?>[]{interfaceType},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        // toString 等本地方法不发远程请求
                        return switch (method.getName()) {
                            case "toString" -> "RpcProxy[" + interfaceType.getName()
                                    + " -> " + host + ":" + port + "]";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    }
                    RpcRequest request = new RpcRequest(interfaceType.getName(), method.getName(),
                            method.getParameterTypes(), args == null ? new Object[0] : args);
                    RpcResponse response = send(host, port, request);
                    if (!response.success()) {
                        throw new RpcException(response.errorType(), response.errorMessage());
                    }
                    return response.result();
                });
    }

    private static RpcResponse send(String host, int port, RpcRequest request) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 3_000); // 连接超时，别无限等
            socket.setSoTimeout(5_000); // 读超时：服务端挂了也要能及时失败（fail-fast）
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            RpcCodec.writeFrame(out, request);
            return (RpcResponse) RpcCodec.readFrame(in);
        } catch (IOException | ClassNotFoundException e) {
            throw new RpcException("RPC 调用失败 " + request.interfaceName()
                    + "." + request.methodName() + "：" + e.getMessage(), e);
        }
    }
}
