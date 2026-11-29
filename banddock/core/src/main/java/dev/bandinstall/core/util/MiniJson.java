package dev.bandinstall.core.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 JSON 解析器（零第三方依赖）。
 * 仅覆盖 manifest.json 所需子集：对象/数组/字符串/整数/浮点/布尔/null，
 * 支持全部标准转义与反斜杠 u 四位十六进制转义。非法输入统一抛 {@link JsonException}。
 */
public final class MiniJson {

    public static final class JsonException extends RuntimeException {
        public JsonException(String msg) { super(msg); }
    }

    /** 只读对象视图。缺失键：getString/getObject 返回 null，getInt 抛异常，getIntOr 返回默认值。 */
    public static final class Object {
        private final Map<String, java.lang.Object> map;

        Object(Map<String, java.lang.Object> map) { this.map = map; }

        public String getString(String key) {
            java.lang.Object v = map.get(key);
            return v instanceof String s ? s : null;
        }

        public int getInt(String key) {
            java.lang.Object v = map.get(key);
            if (v instanceof Number n) return n.intValue();
            throw new JsonException("key 不存在或不是数字: " + key);
        }

        public int getIntOr(String key, int def) {
            java.lang.Object v = map.get(key);
            return v instanceof Number n ? n.intValue() : def;
        }

        public Object getObject(String key) {
            java.lang.Object v = map.get(key);
            return v instanceof Map<?, ?> m ? new Object(cast(m)) : null;
        }

        /** 取数组里的对象元素；键不存在或不是数组返回空列表。非对象元素被忽略。 */
        public java.util.List<Object> getArrayOfObjects(String key) {
            java.lang.Object v = map.get(key);
            if (!(v instanceof List<?> list)) return java.util.Collections.emptyList();
            java.util.List<Object> out = new java.util.ArrayList<>();
            for (java.lang.Object e : list) {
                if (e instanceof Map<?, ?> m) out.add(new Object(cast(m)));
            }
            return out;
        }

        /** 键是否存在且为数组。 */
        public boolean isArray(String key) {
            return map.get(key) instanceof List<?>;
        }

        public boolean has(String key) { return map.containsKey(key); }

        @SuppressWarnings("unchecked")
        private static Map<String, java.lang.Object> cast(Map<?, ?> m) {
            return (Map<String, java.lang.Object>) m;
        }
    }

    public static Object parseObject(String json) {
        if (json == null) throw new JsonException("输入为 null");
        Parser p = new Parser(json);
        p.skipWs();
        java.lang.Object v = p.parseValue();
        p.skipWs();
        if (!p.eof()) throw new JsonException("根值后存在多余内容 @ " + p.i);
        if (!(v instanceof Map<?, ?> m)) throw new JsonException("根节点不是 JSON 对象");
        return new Object(raw(m));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, java.lang.Object> raw(Map<?, ?> m) {
        return (Map<String, java.lang.Object>) m;
    }

    /* ------------------------------------------------------------ 递归下降 */

    private static final class Parser {
        final String s;
        int i;

        Parser(String s) { this.s = s; }

        boolean eof() { return i >= s.length(); }

        void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }

        char peek() {
            if (eof()) throw new JsonException("意外结束 @ " + i);
            return s.charAt(i);
        }

        void expect(char c) {
            if (eof() || s.charAt(i) != c) {
                throw new JsonException("期望 '" + c + "' @ " + i + " 实际 " + (eof() ? "EOF" : String.valueOf(s.charAt(i))));
            }
            i++;
        }

        java.lang.Object parseValue() {
            skipWs();
            char c = peek();
            switch (c) {
                case '{': return parseObj();
                case '[': return parseArr();
                case '"': return parseStr();
                case 't': literal("true"); return Boolean.TRUE;
                case 'f': literal("false"); return Boolean.FALSE;
                case 'n': literal("null"); return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return parseNum();
                    throw new JsonException("非法值起始字符 '" + c + "' @ " + i);
            }
        }

        void literal(String word) {
            if (!s.startsWith(word, i)) throw new JsonException("非法字面量 @ " + i);
            i += word.length();
        }

        Map<String, java.lang.Object> parseObj() {
            expect('{');
            Map<String, java.lang.Object> m = new LinkedHashMap<>();
            skipWs();
            if (peek() == '}') { i++; return m; }
            while (true) {
                skipWs();
                if (peek() != '"') throw new JsonException("对象键必须是字符串 @ " + i);
                String key = parseStr();
                skipWs();
                expect(':');
                java.lang.Object val = parseValue();
                m.put(key, val);
                skipWs();
                char c = peek();
                if (c == ',') { i++; continue; }
                if (c == '}') { i++; return m; }
                throw new JsonException("对象中期望 ',' 或 '}' @ " + i);
            }
        }

        List<java.lang.Object> parseArr() {
            expect('[');
            List<java.lang.Object> list = new ArrayList<>();
            skipWs();
            if (peek() == ']') { i++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                char c = peek();
                if (c == ',') { i++; continue; }
                if (c == ']') { i++; return list; }
                throw new JsonException("数组中期望 ',' 或 ']' @ " + i);
            }
        }

        String parseStr() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (eof()) throw new JsonException("字符串未闭合");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                if (eof()) throw new JsonException("转义序列截断");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new JsonException("\\u 转义截断");
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default:
                        throw new JsonException("非法转义 '\\" + e + "' @ " + (i - 1));
                }
            }
        }

        java.lang.Object parseNum() {
            int start = i;
            if (peek() == '-') i++;
            while (!eof() && Character.isDigit(s.charAt(i))) i++;
            boolean floating = false;
            if (!eof() && s.charAt(i) == '.') {
                floating = true;
                i++;
                while (!eof() && Character.isDigit(s.charAt(i))) i++;
            }
            if (!eof() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                floating = true;
                i++;
                if (!eof() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                while (!eof() && Character.isDigit(s.charAt(i))) i++;
            }
            String num = s.substring(start, i);
            if (num.isEmpty() || num.equals("-")) throw new JsonException("非法数字 @ " + start);
            try {
                return floating ? (java.lang.Object) Double.parseDouble(num)
                                : (java.lang.Object) Long.parseLong(num);
            } catch (NumberFormatException nfe) {
                throw new JsonException("数字越界 @ " + start);
            }
        }
    }

    private MiniJson() {}
}
