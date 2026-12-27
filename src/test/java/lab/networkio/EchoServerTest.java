package lab.networkio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** BIO/NIO Echo 往返：含 NIO 多连接并发与大块数据（验证分片读写不丢数据）。 */
@Timeout(20)
class EchoServerTest {

    private String roundTrip(int port, String message) throws Exception {
        try (Socket socket = new Socket("::1", port)) {
            socket.setSoTimeout(5_000);
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            OutputStream out = socket.getOutputStream();
            out.write(bytes);
            out.flush();
            byte[] echoed = socket.getInputStream().readNBytes(bytes.length);
            return new String(echoed, StandardCharsets.UTF_8);
        }
    }

    @Test
    void bioEchoRoundTrip() throws Exception {
        try (BioEchoServer server = new BioEchoServer(0)) {
            server.start();
            assertEquals("hello BIO", roundTrip(server.getPort(), "hello BIO"));
            assertEquals("第二条连接", roundTrip(server.getPort(), "第二条连接"));
        }
    }

    @Test
    void nioEchoRoundTrip() throws Exception {
        try (NioEchoServer server = new NioEchoServer(0)) {
            server.start();
            assertEquals("hello NIO", roundTrip(server.getPort(), "hello NIO"));
        }
    }

    @Test
    void nioHandlesMultipleConnectionsOnSingleThread() throws Exception {
        try (NioEchoServer server = new NioEchoServer(0)) {
            server.start();
            // 同时打开 5 条连接、先全部发送再逐个读取：
            // 单线程 Selector 必须能交错处理，任何一条卡住都会超时失败
            List<Socket> sockets = new ArrayList<>();
            try {
                for (int i = 0; i < 5; i++) {
                    Socket socket = new Socket("::1", server.getPort());
                    socket.setSoTimeout(5_000);
                    sockets.add(socket);
                    socket.getOutputStream().write(("msg-" + i).getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                }
                for (int i = 0; i < sockets.size(); i++) {
                    InputStream in = sockets.get(i).getInputStream();
                    String echoed = new String(in.readNBytes(5), StandardCharsets.UTF_8);
                    assertEquals("msg-" + i, echoed);
                }
            } finally {
                for (Socket socket : sockets) {
                    socket.close();
                }
            }
        }
    }

    @Test
    void nioEchoesLargePayloadWithoutLoss() throws Exception {
        try (NioEchoServer server = new NioEchoServer(0)) {
            server.start();
            byte[] payload = new byte[64 * 1024];
            new Random(42).nextBytes(payload);
            try (Socket socket = new Socket("::1", server.getPort())) {
                socket.setSoTimeout(5_000);
                // 边写边读放在两个线程，避免发送/接收缓冲区互相等死
                Thread writer = new Thread(() -> {
                    try {
                        socket.getOutputStream().write(payload);
                        socket.getOutputStream().flush();
                    } catch (Exception ignored) {
                    }
                });
                writer.start();
                byte[] echoed = socket.getInputStream().readNBytes(payload.length);
                writer.join(5_000);
                assertArrayEquals(payload, echoed);
            }
        }
    }
}
