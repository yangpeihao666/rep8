package lab.networkio;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import lab.networkio.rpc.CalculatorService;
import lab.networkio.rpc.CalculatorServiceImpl;
import lab.networkio.rpc.RpcClient;
import lab.networkio.rpc.RpcException;
import lab.networkio.rpc.RpcServer;

/**
 * 专题4 Demo：依次演示迷你 HTTP 服务器、迷你 RPC、BIO/NIO Echo。
 * 全部用随机端口（传 0），跑完自动关停，不占固定端口。
 */
public class NetworkIoDemo {

    public static void main(String[] args) throws Exception {
        demoHttp();
        demoRpc();
        demoEcho();
    }

    private static void demoHttp() throws Exception {
        try (MiniHttpServer server = new MiniHttpServer(0)) {
            server.get("/hello", req -> {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("message", "你好，" + req.queryParam("name"));
                body.put("path", req.path());
                return lab.networkio.HttpResponse.json(body);
            });
            server.post("/echo", req -> lab.networkio.HttpResponse.json(
                    Map.of("received", req.body())));
            server.start();
            System.out.println("=== MiniHttpServer 监听随机端口 " + server.getPort() + " ===");

            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://[::1]:" + server.getPort();

            HttpResponse<String> hello = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/hello?name=%E5%B1%B1%E4%B8%8B")).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            System.out.println("GET /hello?name=山下 -> " + hello.statusCode() + " " + hello.body());

            HttpResponse<String> echo = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/echo"))
                            .POST(HttpRequest.BodyPublishers.ofString("{\"sku\":\"SKU-TEA\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            System.out.println("POST /echo -> " + echo.statusCode() + " " + echo.body());

            HttpResponse<String> notFound = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/nope")).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            System.out.println("GET /nope -> " + notFound.statusCode() + " " + notFound.body());
        }
    }

    private static void demoRpc() throws Exception {
        try (RpcServer server = new RpcServer(0)) {
            server.register(CalculatorService.class, new CalculatorServiceImpl());
            server.start();
            System.out.println("\n=== RpcServer 监听随机端口 " + server.getPort() + " ===");

            CalculatorService calculator = RpcClient.create(
                    CalculatorService.class, "::1", server.getPort());
            System.out.println("远程调用 add(19, 23) = " + calculator.add(19, 23));
            System.out.println("远程调用 divide(100, 4) = " + calculator.divide(100, 4));
            try {
                calculator.divide(1, 0);
            } catch (RpcException e) {
                System.out.println("远程异常回传：" + e.getMessage());
            }
        }
    }

    private static void demoEcho() throws Exception {
        try (BioEchoServer bio = new BioEchoServer(0);
             NioEchoServer nio = new NioEchoServer(0)) {
            bio.start();
            nio.start();
            System.out.println("\n=== Echo：BIO 端口 " + bio.getPort() + " / NIO 端口 " + nio.getPort() + " ===");
            System.out.println("BIO 回声：" + echoRoundTrip(bio.getPort(), "hello BIO"));
            System.out.println("NIO 回声：" + echoRoundTrip(nio.getPort(), "hello NIO"));
        }
    }

    private static String echoRoundTrip(int port, String message) throws Exception {
        try (Socket socket = new Socket("::1", port)) {
            socket.setSoTimeout(3_000);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            out.write(bytes);
            out.flush();
            return new String(in.readNBytes(bytes.length), StandardCharsets.UTF_8);
        }
    }
}
