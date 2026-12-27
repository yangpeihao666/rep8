package lab.networkio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** HTTP 服务器：随机端口启动，测路由/查询参数/404/POST 正文/405，测完关停。 */
@Timeout(15)
class MiniHttpServerTest {

    private MiniHttpServer server;
    private HttpClient client;
    private String base;

    @BeforeEach
    void startServer() throws Exception {
        server = new MiniHttpServer(0); // 0 = 随机空闲端口，测试间不冲突
        server.get("/hello", req -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("message", "你好，" + req.queryParam("name"));
            body.put("lang", req.queryParam("lang"));
            return lab.networkio.HttpResponse.json(body);
        });
        server.post("/echo", req -> lab.networkio.HttpResponse.json(Map.of("received", req.body())));
        server.start();
        base = "http://[::1]:" + server.getPort();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @AfterEach
    void stopServer() {
        server.stop();
    }

    private HttpResponse<String> get(String pathAndQuery) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + pathAndQuery))
                        .timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void getRouteWithQueryParamsReturnsJson() throws Exception {
        // name=山下 的 URL 编码，验证服务端做了 URL 解码
        HttpResponse<String> response = get("/hello?name=%E5%B1%B1%E4%B8%8B&lang=zh");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"message\":\"你好，山下\""), response.body());
        assertTrue(response.body().contains("\"lang\":\"zh\""), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("")
                .contains("application/json"));
    }

    @Test
    void unknownPathReturns404Json() throws Exception {
        HttpResponse<String> response = get("/no-such-path");
        assertEquals(404, response.statusCode());
        assertTrue(response.body().contains("\"error\":\"not found\""), response.body());
        assertTrue(response.body().contains("/no-such-path"), response.body());
    }

    @Test
    void postBodyIsReadByContentLength() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(base + "/echo"))
                        .timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.ofString("hello-body"))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"received\":\"hello-body\""), response.body());
    }

    @Test
    void wrongMethodReturns405() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(base + "/hello"))
                        .timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.ofString("x"))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(405, response.statusCode());
    }
}
