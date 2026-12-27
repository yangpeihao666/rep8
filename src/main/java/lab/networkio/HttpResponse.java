package lab.networkio;

import java.util.Map;

/** HTTP 响应：状态码 + Content-Type + 文本正文（本实验室只做文本响应）。 */
public record HttpResponse(int status, String contentType, String body) {

    public static HttpResponse json(int status, Object body) {
        return new HttpResponse(status, "application/json; charset=utf-8", MiniJson.stringify(body));
    }

    public static HttpResponse json(Object body) {
        return json(200, body);
    }

    public static HttpResponse text(int status, String body) {
        return new HttpResponse(status, "text/plain; charset=utf-8", body);
    }

    public static HttpResponse notFound(String path) {
        return json(404, Map.of("error", "not found", "path", path));
    }
}
