package lab.networkio;

import java.util.Map;

/**
 * 解析后的 HTTP 请求。headers 的键统一小写，方便不区分大小写地查找
 * （HTTP 头名本身大小写不敏感）。
 */
public record HttpRequest(String method, String path, Map<String, String> queryParams,
                          Map<String, String> headers, String body) {

    public String queryParam(String name) {
        return queryParams.get(name);
    }

    public String header(String name) {
        return headers.get(name.toLowerCase());
    }
}
