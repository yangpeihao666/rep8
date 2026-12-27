package lab.networkio;

import java.util.List;
import java.util.Map;

/**
 * 手写极简 JSON 序列化：只支持 Map/List/String/Number/Boolean/null。
 * <p>
 * 为什么值得手写一遍：JSON 本质就是「带转义规则的文本拼接」，
 * 理解转义（引号、反斜杠、控制字符）后，Jackson/Gson 就不再是黑盒，
 * 也能看懂为什么手拼 JSON 容易出注入和格式错误——生产代码请用成熟库。
 */
public final class MiniJson {

    private MiniJson() {
    }

    /** 把对象序列化为 JSON 文本。Map 的键按 toString 输出。 */
    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder();
        write(value, sb);
        return sb.toString();
    }

    private static void write(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            writeString(s, sb);
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(String.valueOf(entry.getKey()), sb);
                sb.append(':');
                write(entry.getValue(), sb);
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                write(list.get(i), sb);
            }
            sb.append(']');
        } else {
            // 兜底：未知类型按字符串输出，保证结果仍是合法 JSON
            writeString(String.valueOf(value), sb);
        }
    }

    /** 字符串转义：JSON 里 " 和 \ 以及控制字符必须转义，否则文本会被破坏。 */
    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
