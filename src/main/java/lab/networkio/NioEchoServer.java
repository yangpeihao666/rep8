package lab.networkio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Set;

/**
 * NIO（非阻塞 IO）Echo 服务器：单线程 Selector 管所有连接。
 * <p>
 * 与 BIO 的本质区别：线程不再阻塞在某个连接的 read 上，
 * 而是阻塞在 selector.select() 上等「任意连接有事件」。
 * 哪个连接可读就处理哪个，空闲连接不占线程——
 * 于是单线程也能扛住成千上万个连接（Netty 的 EventLoop 就是这个模型的工程化版本）。
 * <p>
 * 代价是代码变成事件驱动：读写都要自己处理「只读到一半/只写出一半」，
 * 状态得挂在 SelectionKey 的 attachment 上，复杂度和出错概率都上升。
 */
public class NioEchoServer implements AutoCloseable {

    private final int requestedPort;
    private Selector selector;
    private ServerSocketChannel serverChannel;
    private Thread loopThread;
    private volatile boolean running;

    public NioEchoServer(int port) {
        this.requestedPort = port;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        selector = Selector.open();
        serverChannel = ServerSocketChannel.open();
        serverChannel.configureBlocking(false); // 非阻塞是进 Selector 的前提
        serverChannel.bind(new InetSocketAddress("::1", requestedPort)); // 只绑回环地址，实验室服务不对外暴露
        // 监听通道只关心「有新连接」事件（OP_ACCEPT）
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);
        running = true;
        loopThread = new Thread(this::eventLoop, "nio-echo-loop");
        loopThread.setDaemon(true);
        loopThread.start();
    }

    public int getPort() throws IOException {
        if (serverChannel == null) {
            throw new IllegalStateException("服务器尚未启动");
        }
        return ((InetSocketAddress) serverChannel.getLocalAddress()).getPort();
    }

    public synchronized void stop() {
        running = false;
        if (selector != null) {
            selector.wakeup(); // 唤醒阻塞在 select() 的线程，让它检查 running 并退出
        }
        if (loopThread != null) {
            try {
                loopThread.join(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        closeQuietly(serverChannel);
        if (selector != null) {
            try {
                selector.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public void close() {
        stop();
    }

    /** 事件循环：整个服务器只有一个线程在跑这里。 */
    private void eventLoop() {
        ByteBuffer buffer = ByteBuffer.allocate(4096);
        while (running) {
            try {
                // 阻塞等事件；有任意连接就绪就返回。超时 1 秒是为了能周期性检查 running
                if (selector.select(1_000) == 0) {
                    continue;
                }
                Set<SelectionKey> keys = selector.selectedKeys();
                Iterator<SelectionKey> it = keys.iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove(); // 必须手动移除，否则下轮会重复处理同一事件
                    if (!key.isValid()) {
                        continue;
                    }
                    if (key.isAcceptable()) {
                        accept(key);
                    } else if (key.isReadable()) {
                        read(key, buffer);
                    } else if (key.isWritable()) {
                        write(key);
                    }
                }
            } catch (IOException e) {
                if (running) {
                    System.err.println("[NioEchoServer] 事件循环异常：" + e);
                }
            }
        }
    }

    private void accept(SelectionKey key) throws IOException {
        ServerSocketChannel server = (ServerSocketChannel) key.channel();
        SocketChannel client = server.accept();
        if (client == null) {
            return; // 非阻塞 accept 可能返回 null（连接已被取消等），下次事件再说
        }
        client.configureBlocking(false);
        // 新连接先只关心可读事件；attachment 留作待写数据的挂载点
        client.register(selector, SelectionKey.OP_READ);
    }

    private void read(SelectionKey key, ByteBuffer buffer) {
        SocketChannel client = (SocketChannel) key.channel();
        try {
            buffer.clear();
            int n = client.read(buffer); // 非阻塞：没数据立刻返回 0，不等待
            if (n < 0) {
                closeKey(key); // 对方关闭连接
                return;
            }
            if (n == 0) {
                return;
            }
            buffer.flip(); // 写模式切读模式：position 归零、limit 设为已读字节数
            ByteBuffer pending = ByteBuffer.allocate(buffer.remaining());
            pending.put(buffer);
            pending.flip();
            // 把待回写数据排进 attachment 的队列，并开始关心可写事件。
            // 为什么不直接 write：非阻塞 write 可能只写出一部分甚至 0 字节，
            // 剩余数据必须留着等 OP_WRITE 事件再续写，否则数据就丢了；
            // 用队列是因为上一批没写完时新数据又到了，不能覆盖。
            @SuppressWarnings("unchecked")
            Deque<ByteBuffer> queue = (Deque<ByteBuffer>) key.attachment();
            if (queue == null) {
                queue = new ArrayDeque<>();
                key.attach(queue);
            }
            queue.addLast(pending);
            key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
            write(key); // 先尝试立即写，多数情况下一次写完
        } catch (IOException e) {
            closeKey(key);
        }
    }

    private void write(SelectionKey key) {
        SocketChannel client = (SocketChannel) key.channel();
        @SuppressWarnings("unchecked")
        Deque<ByteBuffer> queue = (Deque<ByteBuffer>) key.attachment();
        if (queue == null || queue.isEmpty()) {
            return;
        }
        try {
            while (!queue.isEmpty()) {
                ByteBuffer pending = queue.peekFirst();
                client.write(pending);
                if (pending.hasRemaining()) {
                    break; // 发送缓冲区满了，等下次 OP_WRITE 再续
                }
                queue.pollFirst();
            }
            if (queue.isEmpty()) {
                key.interestOps(SelectionKey.OP_READ); // 写完了就别再关心可写，否则 select 会一直空转
            }
            // 没写完则保留 OP_WRITE，等下次可写事件继续
        } catch (IOException e) {
            closeKey(key);
        }
    }

    private void closeKey(SelectionKey key) {
        try {
            key.cancel();
            key.channel().close();
        } catch (IOException ignored) {
        }
    }

    private void closeQuietly(ServerSocketChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
            }
        }
    }
}
