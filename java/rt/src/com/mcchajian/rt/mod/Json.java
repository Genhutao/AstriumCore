package com.mcchajian.rt.mod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自包含的最小 JSON 解析器（模组元数据用）。
 *
 * <p>为什么不复用 {@code MixinConfigParser} 里的解析器：它是 private 嵌套类，只服务
 * mixins.json。这里同样不引入 Gson/Jackson —— 转换器运行时 classpath 上的 JSON 库不保证
 * 存在，模组加载器必须零第三方依赖（ASM 除外）。</p>
 *
 * <p>只实现元数据需要的子集：object / array / string（含 {@code \\uXXXX} 与常见转义）/
 * number / true / false / null。解析失败抛 {@link ModException} 并带出行列与来源标签
 * （{@code fabric.mod.json} 损坏要能明确指出是哪个文件）。</p>
 */
final class Json {

    private Json() {
    }

    /** 解析一个 JSON 文档；根为 object 时返回 {@code Map<String,Object>}。 */
    static Object parse(final String text, final String source) {
        if (text == null) {
            throw new ModException(source + ": JSON 文本为 null");
        }
        Reader reader = new Reader(text, source);
        reader.skipWhitespace();
        Object value = reader.readValue();
        reader.skipWhitespace();
        if (!reader.atEnd()) {
            throw reader.error("JSON 结束后仍有残留内容");
        }
        return value;
    }

    // ------------------------------------------------------------------ typed helpers

    static Map<String, Object> asObject(final Object value, final String what, final String source) {
        if (!(value instanceof Map)) {
            throw new ModException(source + ": '" + what + "' 必须是 JSON object，实际是 "
                    + describeType(value));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        return map;
    }

    static List<Object> asArray(final Object value, final String what, final String source) {
        if (!(value instanceof List)) {
            throw new ModException(source + ": '" + what + "' 必须是 JSON array，实际是 "
                    + describeType(value));
        }
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) value;
        return list;
    }

    static String asString(final Object value, final String what, final String source) {
        if (!(value instanceof String)) {
            throw new ModException(source + ": '" + what + "' 必须是字符串，实际是 "
                    + describeType(value));
        }
        return (String) value;
    }

    static String describeType(final Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Map) {
            return "object";
        }
        if (value instanceof List) {
            return "array";
        }
        if (value instanceof String) {
            return "string";
        }
        if (value instanceof Boolean) {
            return "boolean";
        }
        return "number";
    }

    // ------------------------------------------------------------------ reader

    private static final class Reader {
        private final String text;
        private final String source;
        private int pos;

        Reader(final String text, final String source) {
            this.text = text;
            this.source = source;
        }

        boolean atEnd() {
            return pos >= text.length();
        }

        void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\uFEFF') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        /**
         * 读一个 JSON 值。
         *
         * <p>容器（object/array）用**显式栈**迭代，不再递归：10000 层嵌套
         * {@code [[[[...]]]]} 也不会 StackOverflowError（审计：原实现无深度上限，
         * 深嵌套直接 SOE 会被 {@code ModLoader} 的 {@code catch (Throwable)} 接住并
         * 让整个 mods 发现失败）。错误消息、行列位置与原递归实现逐条保持一致。</p>
         */
        Object readValue() {
            ArrayList<Frame> stack = new ArrayList<Frame>();
            while (true) {
                skipWhitespace();
                if (atEnd()) {
                    throw error("期望 JSON 值但已到文档末尾");
                }
                Object value;
                char c = text.charAt(pos);
                if (c == '{') {
                    Map<String, Object> map = new LinkedHashMap<String, Object>();
                    pos++;
                    skipWhitespace();
                    if (peek() == '}') {
                        pos++;
                        value = map;
                    } else {
                        if (peek() != '"') {
                            throw error("object key 必须是字符串");
                        }
                        String key = readString();
                        skipWhitespace();
                        expect(':');
                        stack.add(new Frame(map, key));
                        continue;   // 继续读这个 key 的值
                    }
                } else if (c == '[') {
                    List<Object> list = new ArrayList<Object>();
                    pos++;
                    skipWhitespace();
                    if (peek() == ']') {
                        pos++;
                        value = list;
                    } else {
                        stack.add(new Frame(list));
                        continue;   // 继续读数组元素
                    }
                } else {
                    value = readScalarValue(c);
                }
                // 刚读完一个值：挂到栈顶容器，并按 ',' ']' '}' 决定下一步。
                while (true) {
                    if (stack.isEmpty()) {
                        return value;
                    }
                    Frame frame = stack.get(stack.size() - 1);
                    if (frame.map != null) {
                        frame.map.put(frame.key, value);
                    } else {
                        frame.list.add(value);
                    }
                    skipWhitespace();
                    char sep = peek();
                    if (frame.map != null) {
                        if (sep == ',') {
                            pos++;
                            skipWhitespace();
                            if (peek() != '"') {
                                throw error("object key 必须是字符串");
                            }
                            frame.key = readString();
                            skipWhitespace();
                            expect(':');
                            break;      // 继续读下一个值
                        }
                        if (sep == '}') {
                            pos++;
                            stack.remove(stack.size() - 1);
                            value = frame.map;
                            continue;   // 该 object 完成，继续向上挂
                        }
                        throw error("object 中期望 ',' 或 '}'，实际 '" + sep + "'");
                    }
                    if (sep == ',') {
                        pos++;
                        break;          // 继续读下一个元素
                    }
                    if (sep == ']') {
                        pos++;
                        stack.remove(stack.size() - 1);
                        value = frame.list;
                        continue;       // 该 array 完成，继续向上挂
                    }
                    throw error("array 中期望 ',' 或 ']'，实际 '" + sep + "'");
                }
            }
        }

        /** 读标量值（容器由 {@link #readValue()} 的显式栈处理）。 */
        private Object readScalarValue(final char c) {
            switch (c) {
                case '"':
                    return readString();
                case 't':
                    expectLiteral("true");
                    return Boolean.TRUE;
                case 'f':
                    expectLiteral("false");
                    return Boolean.FALSE;
                case 'n':
                    expectLiteral("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return readNumber();
                    }
                    throw error("非法 JSON 值起始字符 '" + c + "'");
            }
        }

        /** 显式栈帧：object 帧带当前 key；array 帧 map 为 null。 */
        private static final class Frame {
            private final Map<String, Object> map;
            private final List<Object> list;
            private String key;

            Frame(final Map<String, Object> map, final String key) {
                this.map = map;
                this.list = null;
                this.key = key;
            }

            Frame(final List<Object> list) {
                this.map = null;
                this.list = list;
                this.key = null;
            }
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw error("字符串未闭合");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    if (c < 0x20) {
                        throw error("字符串中出现未转义控制字符 0x" + Integer.toHexString(c));
                    }
                    sb.append(c);
                    continue;
                }
                if (atEnd()) {
                    throw error("字符串转义未完成");
                }
                char esc = text.charAt(pos++);
                switch (esc) {
                    case '"':
                        sb.append('"');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case '/':
                        sb.append('/');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'u':
                        sb.append(readUnicodeEscape());
                        break;
                    default:
                        throw error("字符串中出现未知转义 '\\" + esc + "'");
                }
            }
        }

        private char readUnicodeEscape() {
            if (pos + 4 > text.length()) {
                throw error("\\u 转义不足 4 位十六进制");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                char c = text.charAt(pos + i);
                int digit = Character.digit(c, 16);
                if (digit < 0) {
                    throw error("\\u 转义含非十六进制字符 '" + c + "'");
                }
                value = (value << 4) | digit;
            }
            pos += 4;
            return (char) value;
        }

        private Object readNumber() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            boolean isDouble = false;
            if (!atEnd() && text.charAt(pos) == '.') {
                isDouble = true;
                pos++;
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            if (!atEnd() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                isDouble = true;
                pos++;
                if (!atEnd() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                    pos++;
                }
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            String raw = text.substring(start, pos);
            if (raw.isEmpty() || raw.equals("-")) {
                throw error("非法数字字面量");
            }
            try {
                if (isDouble) {
                    return Double.valueOf(Double.parseDouble(raw));
                }
                return Long.valueOf(Long.parseLong(raw));
            } catch (NumberFormatException e) {
                throw error("数字字面量无法解析: " + raw);
            }
        }

        private void expectLiteral(final String literal) {
            if (!text.startsWith(literal, pos)) {
                throw error("期望字面量 '" + literal + "'");
            }
            pos += literal.length();
        }

        private void expect(final char expected) {
            if (atEnd() || text.charAt(pos) != expected) {
                throw error("期望 '" + expected + "'");
            }
            pos++;
        }

        private char peek() {
            if (atEnd()) {
                throw error("文档意外结束");
            }
            return text.charAt(pos);
        }

        ModException error(final String message) {
            int line = 1;
            int column = 1;
            for (int i = 0; i < pos && i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    line++;
                    column = 1;
                } else {
                    column++;
                }
            }
            return new ModException(source + ":" + line + ":" + column + ": " + message);
        }
    }
}
