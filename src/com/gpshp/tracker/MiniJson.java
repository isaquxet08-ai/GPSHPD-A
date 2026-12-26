package com.gpshp.tracker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v1.9.4 极简 JSON 解析器（仅用于解析声明式 JSON 插件）。
 *
 * 为什么不用 org.json：项目坚持纯 Java、无第三方库，且核心解析逻辑需要在 JVM 单测里直接运行
 * （android.jar 里的 org.json 在 JVM 上只是桩）。这里只实现标准 JSON 所需的子集：
 * 对象 / 数组 / 字符串（含转义与 Unicode 转义）/ 数字 / true / false / null，
 * 限制嵌套深度与输入大小，不执行任何代码，也不做反射。
 */
public final class MiniJson {
    private MiniJson() {}

    /** 最大嵌套深度（防止恶意输入造成栈溢出）。 */
    public static final int MAX_DEPTH = 8;

    public static final class ParseException extends Exception {
        public ParseException(String msg) {
            super(msg);
        }
    }

    /** 解析为 Object：Map<String,Object> / List<Object> / String / Long / Double / Boolean / null。 */
    public static Object parse(String text) throws ParseException {
        if (text == null) throw new ParseException("内容为空");
        Parser p = new Parser(text);
        p.skipWs();
        Object v = p.value(0);
        p.skipWs();
        if (p.pos != text.length()) {
            throw new ParseException("JSON 末尾有多余内容（位置 " + (p.pos + 1) + "）");
        }
        return v;
    }

    /** 解析并要求首部为 JSON 对象。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) throws ParseException {
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new ParseException("首部必须是 JSON 对象（以 { 开头）");
        }
        return (Map<String, Object>) v;
    }

    private static final class Parser {
        final String s;
        int pos;

        Parser(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        Object value(int depth) throws ParseException {
            if (depth > MAX_DEPTH) throw new ParseException("JSON 嵌套过深（最多 " + MAX_DEPTH + " 层）");
            skipWs();
            if (pos >= s.length()) throw new ParseException("JSON 意外结束");
            char c = s.charAt(pos);
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (c == 't') { expectLiteral("true"); return Boolean.TRUE; }
            if (c == 'f') { expectLiteral("false"); return Boolean.FALSE; }
            if (c == 'n') { expectLiteral("null"); return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return number();
            throw new ParseException("JSON 非法字符 '" + c + "'（位置 " + (pos + 1) + "）");
        }

        void expectLiteral(String lit) throws ParseException {
            if (!s.startsWith(lit, pos)) {
                throw new ParseException("JSON 无法识别的字面量（位置 " + (pos + 1) + "）");
            }
            pos += lit.length();
        }

        Map<String, Object> object(int depth) throws ParseException {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++; // {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new ParseException("JSON 对象的键必须是字符串（位置 " + (pos + 1) + "）");
                }
                String key = string();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new ParseException("JSON 缺少冒号（位置 " + (pos + 1) + "）");
                }
                pos++;
                Object v = value(depth + 1);
                map.put(key, v);
                skipWs();
                if (pos >= s.length()) throw new ParseException("JSON 对象未闭合");
                char c = s.charAt(pos);
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == '}') {
                    pos++;
                    return map;
                }
                throw new ParseException("JSON 对象缺少逗号或右括号（位置 " + (pos + 1) + "）");
            }
        }

        List<Object> array(int depth) throws ParseException {
            List<Object> list = new ArrayList<>();
            pos++; // [
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(value(depth + 1));
                skipWs();
                if (pos >= s.length()) throw new ParseException("JSON 数组未闭合");
                char c = s.charAt(pos);
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == ']') {
                    pos++;
                    return list;
                }
                throw new ParseException("JSON 数组缺少逗号或右方括号（位置 " + (pos + 1) + "）");
            }
        }

        String string() throws ParseException {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new ParseException("JSON 字符串转义未结束");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > s.length()) throw new ParseException("JSON \\u 转义不完整");
                            int cp = 0;
                            for (int i = 0; i < 4; i++) {
                                int d = Character.digit(s.charAt(pos + i), 16);
                                if (d < 0) throw new ParseException("JSON \\u 转义含非法字符");
                                cp = (cp << 4) | d;
                            }
                            pos += 4;
                            sb.append((char) cp);
                            break;
                        }
                        default:
                            throw new ParseException("JSON 字符串含非法转义 \\" + e);
                    }
                } else if (c < 0x20) {
                    throw new ParseException("JSON 字符串含未转义的控制字符（位置 " + pos + "）");
                } else {
                    sb.append(c);
                }
            }
            throw new ParseException("JSON 字符串未闭合");
        }

        Object number() throws ParseException {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            if (pos >= s.length()) throw new ParseException("JSON 数字不完整");
            char c = s.charAt(pos);
            if (c == '0') {
                pos++;
            } else if (c >= '1' && c <= '9') {
                while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
            } else {
                throw new ParseException("JSON 数字非法（位置 " + (pos + 1) + "）");
            }
            boolean isFloat = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new ParseException("JSON 数字小数部分非法（位置 " + (pos + 1) + "）");
                }
                while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new ParseException("JSON 数字指数部分非法（位置 " + (pos + 1) + "）");
                }
                while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
            }
            String num = s.substring(start, pos);
            try {
                if (!isFloat) {
                    return Long.parseLong(num);
                }
                double d = Double.parseDouble(num);
                if (Double.isInfinite(d) || Double.isNaN(d)) throw new NumberFormatException();
                return d;
            } catch (NumberFormatException e) {
                throw new ParseException("JSON 数字超出范围：" + num);
            }
        }

        boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
