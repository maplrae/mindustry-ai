package mindustryai.llm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 JSON 解析器（纯 Java，无第三方依赖）。
 *
 * 只用于解析 LLM 返回的高层意图，支持对象、数组、字符串、数字、布尔和 null。
 * 解析失败会抛 {@link IllegalArgumentException}，调用方按“非法输出”处理并回退规则。
 */
public final class Json {

    private final String text;
    private int index;

    private Json(String text) {
        this.text = text;
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("空 JSON");
        }
        Json parser = new Json(text);
        parser.skipWhitespace();
        Object value = parser.readValue();
        parser.skipWhitespace();
        if (parser.index < parser.text.length()) {
            throw new IllegalArgumentException("JSON 尾部有多余内容");
        }
        return value;
    }

    /** 容忍 LLM 常见的 ```json 围栏和前后说明文字。 */
    public static Object parseLenient(String text) {
        if (text == null) {
            throw new IllegalArgumentException("空回复");
        }
        String cleaned = text.trim();

        if (cleaned.startsWith("```")) {
            int newline = cleaned.indexOf('\n');
            if (newline >= 0) {
                cleaned = cleaned.substring(newline + 1);
            }
        }
        if (cleaned.trim().endsWith("```")) {
            cleaned = cleaned.trim().substring(0, cleaned.trim().length() - 3);
        }

        cleaned = cleaned.trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start >= 0 && end > start) {
            cleaned = cleaned.substring(start, end + 1);
        }
        return parse(cleaned);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw new IllegalArgumentException("不是 JSON 对象");
    }

    public static String string(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return fallback;
    }

    public static double number(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value instanceof Number num) {
            return num.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static int integer(Map<String, Object> map, String key, int fallback) {
        return (int) Math.round(number(map, key, fallback));
    }

    public static boolean bool(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text.trim());
        }
        return fallback;
    }

    // ---------------- 递归下降解析 ----------------

    private Object readValue() {
        skipWhitespace();
        if (index >= text.length()) {
            throw new IllegalArgumentException("JSON 意外结束");
        }

        char c = text.charAt(index);
        return switch (c) {
            case '{' -> readObject();
            case '[' -> readArray();
            case '"' -> readString();
            case 't' -> readLiteral("true", Boolean.TRUE);
            case 'f' -> readLiteral("false", Boolean.FALSE);
            case 'n' -> readLiteral("null", null);
            default -> readNumber();
        };
    }

    private Map<String, Object> readObject() {
        Map<String, Object> out = new LinkedHashMap<>();
        index++; // {
        skipWhitespace();
        if (peek() == '}') {
            index++;
            return out;
        }

        while (true) {
            skipWhitespace();
            if (peek() != '"') {
                throw new IllegalArgumentException("对象键必须是字符串");
            }
            String key = readString();
            skipWhitespace();
            expect(':');
            Object value = readValue();
            out.put(key, value);

            skipWhitespace();
            char c = peek();
            if (c == ',') {
                index++;
                continue;
            }
            if (c == '}') {
                index++;
                return out;
            }
            throw new IllegalArgumentException("对象缺少逗号或右花括号");
        }
    }

    private List<Object> readArray() {
        List<Object> out = new ArrayList<>();
        index++; // [
        skipWhitespace();
        if (peek() == ']') {
            index++;
            return out;
        }

        while (true) {
            out.add(readValue());
            skipWhitespace();
            char c = peek();
            if (c == ',') {
                index++;
                continue;
            }
            if (c == ']') {
                index++;
                return out;
            }
            throw new IllegalArgumentException("数组缺少逗号或右方括号");
        }
    }

    private String readString() {
        expect('"');
        StringBuilder out = new StringBuilder();

        while (index < text.length()) {
            char c = text.charAt(index++);
            if (c == '"') {
                return out.toString();
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }

            if (index >= text.length()) {
                break;
            }
            char esc = text.charAt(index++);
            switch (esc) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case '/' -> out.append('/');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (index + 4 > text.length()) {
                        throw new IllegalArgumentException("\\u 转义不完整");
                    }
                    String hex = text.substring(index, index + 4);
                    index += 4;
                    out.append((char) Integer.parseInt(hex, 16));
                }
                default -> throw new IllegalArgumentException("未知转义 \\" + esc);
            }
        }
        throw new IllegalArgumentException("字符串没有结束引号");
    }

    private Object readNumber() {
        int start = index;
        if (peek() == '-') {
            index++;
        }
        while (index < text.length()) {
            char c = text.charAt(index);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                index++;
            } else {
                break;
            }
        }
        if (start == index) {
            throw new IllegalArgumentException("无法识别的值");
        }
        return Double.parseDouble(text.substring(start, index));
    }

    private Object readLiteral(String literal, Object value) {
        if (!text.startsWith(literal, index)) {
            throw new IllegalArgumentException("无法识别的字面量");
        }
        index += literal.length();
        return value;
    }

    private void expect(char c) {
        skipWhitespace();
        if (index >= text.length() || text.charAt(index) != c) {
            throw new IllegalArgumentException("期望 '" + c + "'");
        }
        index++;
    }

    private char peek() {
        return index < text.length() ? text.charAt(index) : '\0';
    }

    private void skipWhitespace() {
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
    }
}
