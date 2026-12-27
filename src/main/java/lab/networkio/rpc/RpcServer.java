package lab.networkio.rpc;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 迷你 RPC 服务端：本地注册表（接口名 -&gt; 实现对象）+ 线程池处理请求。
 * <p>
 * 这对应 Dubbo 等框架的「服务暴露」：实现类注册进注册表，
 * 请求进来后按接口名查实现、反射调用方法、把结果写回。
 * 真实框架的注册中心（Nacos/ZooKeeper）解决的是跨机器的服务发现，
 * 进程内这张 Map 是它的最小形态。
 */
public class RpcServer implements AutoCloseable {

    private final int requestedPort;
    private final Map<String, Object> registry = new ConcurrentHashMap<>();

    private ServerSocket serverSocket;
    private ExecutorService workers;
    private volatile boolean running;

    public RpcServer(int port) {
        this.requestedPort = port;
    }

    /** 注册服务实现。必须在 start() 前注册（简版不支持动态上下线）。 */
    public <T> RpcServer register(Class<T> interfaceType, T implementation) {
        if (!interfaceType.isInterface()) {
            throw new IllegalArgumentException("RPC 服务必须是接口：" + interfaceType.getName());
        }
        registry.put(interfaceType.getName(), implementation);
        return this;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("::1", requestedPort)); // 只绑回环地址，实验室服务不对外暴露
        // 业务线程池：网络线程只负责收发，慢业务不阻塞 accept
        workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "rpc-worker");
            t.setDaemon(true);
            return t;
        });
        running = true;
        Thread acceptThread = new Thread(this::acceptLoop, "rpc-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int getPort() {
        if (serverSocket == null) {
            throw new IllegalStateException("服务器尚未启动");
        }
        return serverSocket.getLocalPort();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        if (workers != null) {
            workers.shutdownNow();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                workers.submit(() -> handle(socket));
            } catch (IOException e) {
                if (running) {
                    System.err.println("[RpcServer] accept 失败：" + e);
                }
            }
        }
    }

    /** 处理一条连接：读一帧请求 -&gt; 反射调用 -&gt; 写一帧响应。本简版一连接一请求。 */
    private void handle(Socket socket) {
        try (socket) {
            socket.setSoTimeout(5_000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            RpcRequest request = (RpcRequest) RpcCodec.readFrame(in);
            RpcResponse response = dispatch(request);
            RpcCodec.writeFrame(out, response);
        } catch (Exception e) {
            System.err.println("[RpcServer] 处理请求失败：" + e);
        }
    }

    private RpcResponse dispatch(RpcRequest request) {
        Object implementation = registry.get(request.interfaceName());
        if (implementation == null) {
            return RpcResponse.error(new IllegalStateException("服务未注册：" + request.interfaceName()));
        }
        try {
            Method method = implementation.getClass()
                    .getMethod(request.methodName(), request.paramTypes());
            Object result = method.invoke(implementation, request.args());
            return RpcResponse.ok(result);
        } catch (InvocationTargetException e) {
            // 业务异常：拆掉反射包装，把真实异常的类型和消息回传客户端
            return RpcResponse.error(e.getTargetException());
        } catch (ReflectiveOperationException e) {
            return RpcResponse.error(e);
        }
    }
}
