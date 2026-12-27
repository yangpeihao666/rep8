package lab.networkio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 迷你 HTTP 服务器：ServerSocket + 手写协议解析 + 路由表。
 * <p>
 * HTTP 本质就是基于 TCP 的文本协议：请求行、请求头、空行、正文，
 * 响应同理。亲手解析一遍后，Tomcat/Spring MVC 做的事就清晰了：
 * 它们无非是把这套解析做得更健壮，再加上连接复用、线程池调优等工程细节。
 * <p>
 * 用法：new MiniHttpServer(0) 表示随机空闲端口（测试专用，避免端口冲突），
 * start() 后用 {@link #getPort()} 拿实际端口，stop() 关停。
 * 每连接一线程（BIO 模型），处理完即关闭连接（Connection: close），
 * 不做 keep-alive——简单优先，代价是每次请求都要重新建 TCP 连接。
 */
public class MiniHttpServer implements AutoCloseable {

    /** 路由处理器：拿到请求，返回响应。 */
    @FunctionalInterface
    public interface Handler {
        HttpResponse handle(HttpRequest request) throws Exception;
    }

    private final int requestedPort;
    /** 路由表：键是 "GET /path"，值是处理器。真实框架还会支持路径变量，这里只做精确匹配。 */
    private final Map<String, Handler> routes = new LinkedHashMap<>();

    private ServerSocket serverSocket;
    private ExecutorService workers;
    private Thread acceptThread;
    private volatile boolean running;

    public MiniHttpServer(int port) {
        this.requestedPort = port;
    }

    /** 注册路由，返回 this 以便链式调用。必须在 start() 前注册完。 */
    public MiniHttpServer route(String method, String path, Handler handler) {
        routes.put(method.toUpperCase() + " " + path, handler);
        return this;
    }

    public MiniHttpServer get(String path, Handler handler) {
        return route("GET", path, handler);
    }

    public MiniHttpServer post(String path, Handler handler) {
        return route("POST", path, handler);
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        // SO_REUSEADDR：重启时不用等 TIME_WAIT 结束，开发调试少踩坑
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("::1", requestedPort)); // 只绑回环地址，实验室服务不对外暴露
        workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mini-http-worker");
            t.setDaemon(true); // 守护线程：忘了 stop 也不会挂住 JVM 退出
            return t;
        });
        running = true;
        acceptThread = new Thread(this::acceptLoop, "mini-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    /** 实际监听端口（传 0 启动后从这里拿随机端口）。 */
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
                serverSocket.close(); // 关闭监听 socket 会让 accept() 抛异常退出循环
            } catch (IOException ignored) {
                // 关停阶段的异常无事可做，吞掉即可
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
                Socket socket = serverSocket.accept(); // 阻塞等待连接（BIO 的标志）
                workers.submit(() -> handleConnection(socket));
            } catch (IOException e) {
                if (running) {
                    System.err.println("[MiniHttpServer] accept 失败：" + e);
                }
                // running=false 时是 stop() 主动关闭，属正常退出
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (socket) {
            socket.setSoTimeout(5_000); // 读超时：防止慢客户端把工作线程永久占住
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            HttpRequest request = parseRequest(reader);
            if (request == null) {
                return; // 空连接（比如健康检查探活），直接关
            }
            HttpResponse response = dispatch(request);
            writeResponse(socket.getOutputStream(), response);
        } catch (Exception e) {
            // 单个连接出错不能拖垮服务器，记录后关闭该连接即可
            System.err.println("[MiniHttpServer] 处理连接失败：" + e);
        }
    }

    /** 路由分发：精确匹配 method+path；路径存在但方法不对回 405，都没有回 404。 */
    private HttpResponse dispatch(HttpRequest request) {
        Handler handler = routes.get(request.method() + " " + request.path());
        if (handler == null) {
            boolean pathExists = routes.keySet().stream()
                    .anyMatch(k -> k.endsWith(" " + request.path()));
            if (pathExists) {
                return HttpResponse.json(405, Map.of(
                        "error", "method not allowed", "method", request.method(), "path", request.path()));
            }
            return HttpResponse.notFound(request.path());
        }
        try {
            return handler.handle(request);
        } catch (Exception e) {
            // 处理器异常统一转 500，细节只进服务端日志，不泄露给客户端
            System.err.println("[MiniHttpServer] 处理器异常 " + request.method() + " " + request.path() + "：" + e);
            return HttpResponse.json(500, Map.of("error", "internal server error"));
        }
    }

    /**
     * 解析请求：请求行（GET /path?a=1 HTTP/1.1）-&gt; 头（键: 值）-&gt; 空行 -&gt; 正文。
     * 正文长度由 Content-Length 头决定——TCP 是字节流没有消息边界，
     * 必须靠这个长度才知道读到哪算完，这正是 HTTP 需要它（或 chunked 编码）的原因。
     */
    private HttpRequest parseRequest(BufferedReader reader) throws IOException {
        String requestLine = reader.readLine();
        if (requestLine == null || requestLine.isBlank()) {
            return null;
        }
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            throw new IOException("请求行格式错误：" + requestLine);
        }
        String method = parts[0].toUpperCase();
        String target = parts[1];

        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(),
                        line.substring(colon + 1).trim());
            }
        }

        String body = "";
        int contentLength = parseIntOrZero(headers.get("content-length"));
        if (contentLength > 0) {
            char[] buffer = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = reader.read(buffer, read, contentLength - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            body = new String(buffer, 0, read);
        }

        // 拆 path 与查询参数：/hello?name=Tom&lang=zh
        String path = target;
        Map<String, String> queryParams = new LinkedHashMap<>();
        int question = target.indexOf('?');
        if (question >= 0) {
            path = target.substring(0, question);
            String query = target.substring(question + 1);
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String key = eq >= 0 ? pair.substring(0, eq) : pair;
                String value = eq >= 0 ? pair.substring(eq + 1) : "";
                queryParams.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                        URLDecoder.decode(value, StandardCharsets.UTF_8));
            }
        }
        return new HttpRequest(method, URLDecoder.decode(path, StandardCharsets.UTF_8),
                queryParams, headers, body);
    }

    private int parseIntOrZero(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 写响应：状态行 + 头 + 空行 + 正文。Content-Length 必须是字节数而非字符数。 */
    private void writeResponse(OutputStream out, HttpResponse response) throws IOException {
        byte[] bodyBytes = response.body().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + response.status() + " " + reasonPhrase(response.status()) + "\r\n"
                + "Content-Type: " + response.contentType() + "\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bodyBytes);
        out.flush();
    }

    private String reasonPhrase(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 400 -> "Bad Request";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 500 -> "Internal Server Error";
            default -> "Status";
        };
    }
}
