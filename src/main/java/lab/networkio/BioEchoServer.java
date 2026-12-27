package lab.networkio;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * BIO（阻塞 IO）Echo 服务器：每连接一线程。
 * <p>
 * 模型简单直观：accept 阻塞等连接，read 阻塞等数据，代码就是顺序的读写。
 * 代价是连接数 = 线程数：1 万个连接就是 1 万个线程，栈内存和上下文切换
 * 都会爆掉——这正是 C10K 问题，也是 NIO 存在的理由。
 * 但连接数不多、业务处理本身较重时，BIO 依然简单可靠，别盲目鄙视它。
 */
public class BioEchoServer implements AutoCloseable {

    private final int requestedPort;
    private ServerSocket serverSocket;
    private ExecutorService workers;
    private volatile boolean running;

    public BioEchoServer(int port) {
        this.requestedPort = port;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("::1", requestedPort)); // 只绑回环地址，实验室服务不对外暴露
        workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "bio-echo-worker");
            t.setDaemon(true);
            return t;
        });
        running = true;
        Thread acceptThread = new Thread(this::acceptLoop, "bio-echo-accept");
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
                // 每连接一线程：这个线程在 read 上阻塞时，什么都干不了，只能干等
                workers.submit(() -> echo(socket));
            } catch (IOException e) {
                if (running) {
                    System.err.println("[BioEchoServer] accept 失败：" + e);
                }
            }
        }
    }

    private void echo(Socket socket) {
        try (socket) {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            // read 阻塞直到有数据或对方关闭；收到多少就原样写回多少
            while ((n = in.read(buffer)) >= 0) {
                out.write(buffer, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // 客户端断开是常态，关掉连接即可
        }
    }
}
