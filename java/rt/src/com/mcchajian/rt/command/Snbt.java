package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.mcchajian.rt.inventory.Nbt;

/**
 * SNBT（字符串化 NBT）解析/序列化 + NBT 路径求值（{@code /data} 用）。
 *
 * <p><b>支持</b>：Compound {@code {k:v,...}}、List {@code [v,...]}、类型数组 {@code [B;...]} /
 * {@code [I;...]} / {@code [L;...]}、字符串（双引号/单引号 + 常见转义、无引号安全串）、数值后缀
 * {@code b/s/l/f/d}、布尔 {@code true/false}（byte 1/0）；NBT 路径：键（{@code a.b}）、列表下标
 * （{@code a[0]}）、列表全元素（{@code a[]}，仅 get/from 读取用；写入/删除明确拒绝）。
 *
 * <p><b>不支持（明确报错）</b>：路径复合过滤 {@code [{k:v}]}、引号键（路径里）、十六进制/特殊
 * 浮点字面量；SNBT 字符串内的空格在命令层会先被空白分词拆开（命令分词器不做引号处理，见
 * {@code /data} 审计边界），因此含空格的字符串值无法经命令参数传入。
 *
 * <p>序列化输出为无空格 SNBT 文本（如 {@code {Health:10.0f,Pos:[0.5d,-59.0d,0.5d]}}），与
 * 原版 `TextComponentTagVisitor` 的着色组件不同（本运行时命令回复为纯文本）。
 */
public final class Snbt {

    private Snbt() {
    }

    private static final String SAFE_STRING = "[A-Za-z0-9._+-]+";
    private static final String NUMERIC_RE =
            "[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?";

    public static String typeName(final Nbt.Tag tag) {
        if (tag == null) {
            return "end";
        }
        switch (tag.id()) {
            case Nbt.TAG_BYTE:
                return "byte";
            case Nbt.TAG_SHORT:
                return "short";
            case Nbt.TAG_INT:
                return "int";
            case Nbt.TAG_LONG:
                return "long";
            case Nbt.TAG_FLOAT:
                return "float";
            case Nbt.TAG_DOUBLE:
                return "double";
            case Nbt.TAG_BYTE_ARRAY:
                return "byte_array";
            case Nbt.TAG_STRING:
                return "string";
            case Nbt.TAG_LIST:
                return "list";
            case Nbt.TAG_COMPOUND:
                return "compound";
            case Nbt.TAG_INT_ARRAY:
                return "int_array";
            case Nbt.TAG_LONG_ARRAY:
                return "long_array";
            default:
                return "tag(" + tag.id() + ")";
        }
    }

    // ==================================================================
    //  SNBT 解析
    // ==================================================================

    public static Nbt.Tag parse(final String text) {
        if (text == null) {
            throw new IllegalArgumentException("SNBT 为空");
        }
        final Parser p = new Parser(text);
        final Nbt.Tag tag = p.value();
        p.ws();
        if (!p.eof()) {
            throw p.err("SNBT 尾部有多余内容");
        }
        return tag;
    }

    public static Nbt.CompoundTag parseCompound(final String text) {
        final Nbt.Tag tag = parse(text);
        if (!(tag instanceof Nbt.CompoundTag)) {
            throw new IllegalArgumentException("Expected a compound tag, got " + typeName(tag));
        }
        return (Nbt.CompoundTag) tag;
    }

    private static final class Parser {
        final String s;
        int pos;

        Parser(final String text) {
            this.s = text;
        }

        boolean eof() {
            return pos >= s.length();
        }

        char peek() {
            return pos < s.length() ? s.charAt(pos) : '\0';
        }

        void ws() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        IllegalArgumentException err(final String msg) {
            return new IllegalArgumentException(msg + " (at " + pos + " in '" + s + "')");
        }

        void expect(final char c) {
            if (peek() != c) {
                throw err("期望 '" + c + "'，实际 '" + peek() + "'");
            }
            pos++;
        }

        Nbt.Tag value() {
            ws();
            final char c = peek();
            if (c == '{') {
                return compound();
            }
            if (c == '[') {
                return listOrArray();
            }
            if (c == '"' || c == '\'') {
                return new Nbt.StringTag(quoted(c));
            }
            final String tok = unquoted();
            if (tok.isEmpty()) {
                throw err("缺少值");
            }
            return scalar(tok);
        }

        Nbt.CompoundTag compound() {
            expect('{');
            final Nbt.CompoundTag out = new Nbt.CompoundTag();
            ws();
            if (peek() == '}') {
                pos++;
                return out;
            }
            while (true) {
                ws();
                final String key;
                if (peek() == '"' || peek() == '\'') {
                    key = quoted(peek());
                } else {
                    key = unquoted();
                    if (key.isEmpty()) {
                        throw err("缺少 compound 键");
                    }
                }
                ws();
                expect(':');
                final Nbt.Tag val = value();
                if (out.get(key) != null) {
                    throw err("重复的 compound 键: " + key);
                }
                out.put(key, val);
                ws();
                final char c = peek();
                if (c == ',') {
                    pos++;
                    ws();
                    if (peek() == '}') {
                        throw err("compound 末尾多余逗号");
                    }
                    continue;
                }
                if (c == '}') {
                    pos++;
                    return out;
                }
                throw err("compound 中期望 ',' 或 '}'");
            }
        }

        Nbt.Tag listOrArray() {
            expect('[');
            ws();
            // 类型数组前缀：[B; / [I; / [L;
            if ((peek() == 'B' || peek() == 'I' || peek() == 'L') && pos + 1 < s.length()
                    && s.charAt(pos + 1) == ';') {
                final char kind = s.charAt(pos);
                pos += 2;
                ws();
                if (kind == 'B') {
                    final List<Byte> vals = new ArrayList<Byte>();
                    while (true) {
                        ws();
                        if (peek() == ']') {
                            pos++;
                            break;
                        }
                        final Nbt.Tag t = value();
                        if (!(t instanceof Nbt.ByteTag)) {
                            throw err("byte 数组元素必须是 byte: " + typeName(t));
                        }
                        vals.add(((Nbt.ByteTag) t).value());
                        ws();
                        if (peek() == ',') {
                            pos++;
                            continue;
                        }
                        expect(']');
                        break;
                    }
                    final byte[] arr = new byte[vals.size()];
                    for (int i = 0; i < arr.length; i++) {
                        arr[i] = vals.get(i);
                    }
                    return new Nbt.ByteArrayTag(arr);
                }
                if (kind == 'I') {
                    final List<Integer> vals = new ArrayList<Integer>();
                    while (true) {
                        ws();
                        if (peek() == ']') {
                            pos++;
                            break;
                        }
                        final Nbt.Tag t = value();
                        if (!(t instanceof Nbt.IntTag)) {
                            throw err("int 数组元素必须是 int: " + typeName(t));
                        }
                        vals.add(((Nbt.IntTag) t).value());
                        ws();
                        if (peek() == ',') {
                            pos++;
                            continue;
                        }
                        expect(']');
                        break;
                    }
                    final int[] arr = new int[vals.size()];
                    for (int i = 0; i < arr.length; i++) {
                        arr[i] = vals.get(i);
                    }
                    return new Nbt.IntArrayTag(arr);
                }
                final List<Long> vals = new ArrayList<Long>();
                while (true) {
                    ws();
                    if (peek() == ']') {
                        pos++;
                        break;
                    }
                    final Nbt.Tag t = value();
                    if (!(t instanceof Nbt.LongTag)) {
                        throw err("long 数组元素必须是 long: " + typeName(t));
                    }
                    vals.add(((Nbt.LongTag) t).value());
                    ws();
                    if (peek() == ',') {
                        pos++;
                        continue;
                    }
                    expect(']');
                    break;
                }
                final long[] arr = new long[vals.size()];
                for (int i = 0; i < arr.length; i++) {
                    arr[i] = vals.get(i);
                }
                return new Nbt.LongArrayTag(arr);
            }
            final List<Nbt.Tag> values = new ArrayList<Nbt.Tag>();
            byte elemId = 0;
            ws();
            if (peek() == ']') {
                pos++;
                return new Nbt.ListTag(elemId, values);
            }
            while (true) {
                final Nbt.Tag t = value();
                if (values.isEmpty()) {
                    elemId = t.id();
                } else if (t.id() != elemId) {
                    throw err("list 元素类型不一致: 期望 " + elemId + "，实际 " + t.id());
                }
                values.add(t);
                ws();
                final char c = peek();
                if (c == ',') {
                    pos++;
                    ws();
                    if (peek() == ']') {
                        throw err("list 末尾多余逗号");
                    }
                    continue;
                }
                if (c == ']') {
                    pos++;
                    return new Nbt.ListTag(elemId, values);
                }
                throw err("list 中期望 ',' 或 ']'");
            }
        }

        String quoted(final char quote) {
            expect(quote);
            final StringBuilder sb = new StringBuilder();
            while (true) {
                if (eof()) {
                    throw err("字符串未闭合");
                }
                final char c = s.charAt(pos++);
                if (c == quote) {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (eof()) {
                    throw err("转义未完成");
                }
                final char e = s.charAt(pos++);
                switch (e) {
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case '"':
                        sb.append('"');
                        break;
                    case '\'':
                        sb.append('\'');
                        break;
                    case 'u': {
                        if (pos + 4 > s.length()) {
                            throw err("\\u 转义不完整");
                        }
                        try {
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        } catch (final NumberFormatException ex) {
                            throw err("非法 \\u 转义");
                        }
                        pos += 4;
                        break;
                    }
                    default:
                        throw err("不支持的转义: \\" + e);
                }
            }
        }

        String unquoted() {
            final int start = pos;
            while (pos < s.length()) {
                final char c = s.charAt(pos);
                if (Character.isWhitespace(c) || c == ',' || c == ']' || c == '}'
                        || c == ':' || c == '{' || c == '[' || c == '=' || c == '"'
                        || c == '\'') {
                    break;
                }
                pos++;
            }
            return s.substring(start, pos);
        }

        Nbt.Tag scalar(final String tok) {
            if ("true".equals(tok)) {
                return new Nbt.ByteTag((byte) 1);
            }
            if ("false".equals(tok)) {
                return new Nbt.ByteTag((byte) 0);
            }
            final char last = tok.charAt(tok.length() - 1);
            final String body = (tok.length() > 1 && "bBsSlLfFdD".indexOf(last) >= 0)
                    ? tok.substring(0, tok.length() - 1) : tok;
            final boolean hasSuffix = body.length() != tok.length();
            if (hasSuffix || body.matches(NUMERIC_RE)) {
                try {
                    switch (hasSuffix ? Character.toLowerCase(last) : ' ') {
                        case 'b': {
                            final int v = Integer.parseInt(body);
                            if (v < -128 || v > 127) {
                                throw err("byte 越界: " + tok);
                            }
                            return new Nbt.ByteTag((byte) v);
                        }
                        case 's': {
                            final int v = Integer.parseInt(body);
                            if (v < -32768 || v > 32767) {
                                throw err("short 越界: " + tok);
                            }
                            return new Nbt.ShortTag((short) v);
                        }
                        case 'l':
                            return new Nbt.LongTag(Long.parseLong(body));
                        case 'f':
                            if (!body.matches(NUMERIC_RE)) {
                                throw err("非法 float: " + tok);
                            }
                            return new Nbt.FloatTag(Float.parseFloat(body));
                        case 'd':
                            if (!body.matches(NUMERIC_RE)) {
                                throw err("非法 double: " + tok);
                            }
                            return new Nbt.DoubleTag(Double.parseDouble(body));
                        default:
                            if (body.indexOf('.') >= 0 || body.indexOf('e') >= 0
                                    || body.indexOf('E') >= 0) {
                                return new Nbt.DoubleTag(Double.parseDouble(body));
                            }
                            try {
                                return new Nbt.IntTag(Integer.parseInt(body));
                            } catch (final NumberFormatException ex) {
                                throw err("int 越界（long 需加 L 后缀）: " + tok);
                            }
                    }
                } catch (final NumberFormatException ex) {
                    throw err("非法数值: " + tok);
                }
            }
            if (!tok.matches(SAFE_STRING)) {
                throw err("非法无引号字符串（含特殊字符需加引号）: " + tok);
            }
            return new Nbt.StringTag(tok);
        }
    }

    // ==================================================================
    //  SNBT 序列化
    // ==================================================================

    public static String stringify(final Nbt.Tag tag) {
        final StringBuilder sb = new StringBuilder();
        write(sb, tag);
        return sb.toString();
    }

    private static void write(final StringBuilder sb, final Nbt.Tag tag) {
        if (tag == null) {
            sb.append("null");
            return;
        }
        switch (tag.id()) {
            case Nbt.TAG_BYTE:
                sb.append(((Nbt.ByteTag) tag).value()).append('b');
                break;
            case Nbt.TAG_SHORT:
                sb.append(((Nbt.ShortTag) tag).value()).append('s');
                break;
            case Nbt.TAG_INT:
                sb.append(((Nbt.IntTag) tag).value());
                break;
            case Nbt.TAG_LONG:
                sb.append(((Nbt.LongTag) tag).value()).append('L');
                break;
            case Nbt.TAG_FLOAT:
                sb.append(Float.toString(((Nbt.FloatTag) tag).value())).append('f');
                break;
            case Nbt.TAG_DOUBLE:
                sb.append(Double.toString(((Nbt.DoubleTag) tag).value())).append('d');
                break;
            case Nbt.TAG_STRING:
                writeString(sb, ((Nbt.StringTag) tag).value());
                break;
            case Nbt.TAG_BYTE_ARRAY: {
                final byte[] arr = ((Nbt.ByteArrayTag) tag).value();
                sb.append("[B;");
                for (int i = 0; i < arr.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(arr[i]).append('b');
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_INT_ARRAY: {
                final int[] arr = ((Nbt.IntArrayTag) tag).value();
                sb.append("[I;");
                for (int i = 0; i < arr.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(arr[i]);
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_LONG_ARRAY: {
                final long[] arr = ((Nbt.LongArrayTag) tag).value();
                sb.append("[L;");
                for (int i = 0; i < arr.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(arr[i]).append('L');
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_LIST: {
                final Nbt.ListTag list = (Nbt.ListTag) tag;
                sb.append('[');
                for (int i = 0; i < list.values().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    write(sb, list.values().get(i));
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_COMPOUND: {
                final Nbt.CompoundTag c = (Nbt.CompoundTag) tag;
                sb.append('{');
                boolean first = true;
                for (final java.util.Map.Entry<String, Nbt.Tag> e : c.entries().entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    writeString(sb, e.getKey());
                    sb.append(':');
                    write(sb, e.getValue());
                }
                sb.append('}');
                break;
            }
            default:
                sb.append("<unsupported:").append(tag.id()).append('>');
        }
    }

    private static void writeString(final StringBuilder sb, final String value) {
        final boolean safe = value.matches(SAFE_STRING)
                && !"true".equals(value) && !"false".equals(value)
                && !value.matches(NUMERIC_RE);
        if (safe) {
            sb.append(value);
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20 || c > 0x7E) {
                        sb.append(String.format(Locale.ROOT, "\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ==================================================================
    //  NBT 路径（键 / [n] / []）
    // ==================================================================

    public static final class PathNode {
        public final String key;
        public final Integer index;
        public final boolean all;

        PathNode(final String key, final Integer index, final boolean all) {
            this.key = key;
            this.index = index;
            this.all = all;
        }
    }

    /** 解析 NBT 路径；不支持复合过滤 {@code [{...}]} 与引号键。 */
    public static List<PathNode> parsePath(final String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("NBT 路径为空");
        }
        final List<PathNode> nodes = new ArrayList<PathNode>();
        int pos = 0;
        final int n = raw.length();
        if (raw.charAt(0) == '[') {
            // 根为列表（data 根恒为 compound，明确报错比误解析好）。
            throw new IllegalArgumentException("NBT 路径不能以 '[' 开头（data 根是 compound）: " + raw);
        }
        while (pos < n) {
            final char c = raw.charAt(pos);
            if (c == '.') {
                pos++;
                if (pos >= n) {
                    throw new IllegalArgumentException("NBT 路径以 '.' 结尾: " + raw);
                }
                continue;
            }
            if (c == '[') {
                final int end = raw.indexOf(']', pos);
                if (end < 0) {
                    throw new IllegalArgumentException("NBT 路径 '[' 未闭合: " + raw);
                }
                final String inside = raw.substring(pos + 1, end).trim();
                if (inside.isEmpty()) {
                    nodes.add(new PathNode(null, null, true));
                } else {
                    if (inside.indexOf('{') >= 0 || inside.indexOf('"') >= 0
                            || inside.indexOf('\'') >= 0) {
                        throw new IllegalArgumentException("不支持复合过滤/引号列表路径: [" + inside
                                + "]（仅支持 [n] 与 []）");
                    }
                    final int idx;
                    try {
                        idx = Integer.parseInt(inside);
                    } catch (final NumberFormatException ex) {
                        throw new IllegalArgumentException("非法列表下标: [" + inside + "]");
                    }
                    if (idx < 0) {
                        throw new IllegalArgumentException("列表下标不能为负: [" + inside + "]");
                    }
                    nodes.add(new PathNode(null, Integer.valueOf(idx), false));
                }
                pos = end + 1;
                continue;
            }
            final int start = pos;
            while (pos < n) {
                final char k = raw.charAt(pos);
                if (k == '.' || k == '[') {
                    break;
                }
                if (k == '{' || k == '}' || k == '"' || k == '\'' || k == ']') {
                    throw new IllegalArgumentException("NBT 路径含不支持的字符 '" + k + "'（复合过滤/"
                            + "引号键不支持）: " + raw);
                }
                pos++;
            }
            final String key = raw.substring(start, pos);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("NBT 路径有空键: " + raw);
            }
            nodes.add(new PathNode(key, null, false));
        }
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("NBT 路径为空: " + raw);
        }
        return nodes;
    }

    /** 求值：返回所有匹配的 tag（路径不存在 → 空列表）。 */
    public static List<Nbt.Tag> get(final Nbt.Tag root, final List<PathNode> nodes) {
        List<Nbt.Tag> current = new ArrayList<Nbt.Tag>();
        current.add(root);
        for (final PathNode node : nodes) {
            final List<Nbt.Tag> next = new ArrayList<Nbt.Tag>();
            for (final Nbt.Tag tag : current) {
                if (node.key != null) {
                    if (tag instanceof Nbt.CompoundTag) {
                        final Nbt.Tag child = ((Nbt.CompoundTag) tag).get(node.key);
                        if (child != null) {
                            next.add(child);
                        }
                    }
                } else if (tag instanceof Nbt.ListTag) {
                    final List<Nbt.Tag> values = ((Nbt.ListTag) tag).values();
                    if (node.all) {
                        next.addAll(values);
                    } else if (node.index.intValue() < values.size()) {
                        next.add(values.get(node.index.intValue()));
                    }
                }
            }
            current = next;
            if (current.isEmpty()) {
                break;
            }
        }
        return current;
    }

    /**
     * 删除路径上的 tag（仅最后节点为键或下标；{@code []} 明确报错）。
     *
     * @return 删除数量
     */
    public static int remove(final Nbt.Tag root, final List<PathNode> nodes) {
        if (nodes.isEmpty()) {
            return 0;
        }
        final PathNode last = nodes.get(nodes.size() - 1);
        if (last.all) {
            throw new IllegalArgumentException("删除操作不支持 []（需指定键或下标）");
        }
        final List<PathNode> parents = nodes.subList(0, nodes.size() - 1);
        final List<Nbt.Tag> targets = get(root, parents);
        int removed = 0;
        for (final Nbt.Tag parent : targets) {
            if (last.key != null) {
                if (parent instanceof Nbt.CompoundTag
                        && ((Nbt.CompoundTag) parent).entries().remove(last.key) != null) {
                    removed++;
                }
            } else if (parent instanceof Nbt.ListTag) {
                final List<Nbt.Tag> values = ((Nbt.ListTag) parent).values();
                if (last.index.intValue() < values.size()) {
                    values.remove(last.index.intValue());
                    removed++;
                }
            }
        }
        return removed;
    }

    /** 数值 tag → double；非数值返回 null。 */
    public static Double numericValue(final Nbt.Tag tag) {
        if (tag instanceof Nbt.ByteTag) {
            return Double.valueOf(((Nbt.ByteTag) tag).value());
        }
        if (tag instanceof Nbt.ShortTag) {
            return Double.valueOf(((Nbt.ShortTag) tag).value());
        }
        if (tag instanceof Nbt.IntTag) {
            return Double.valueOf(((Nbt.IntTag) tag).value());
        }
        if (tag instanceof Nbt.LongTag) {
            return Double.valueOf(((Nbt.LongTag) tag).value());
        }
        if (tag instanceof Nbt.FloatTag) {
            return Double.valueOf(((Nbt.FloatTag) tag).value());
        }
        if (tag instanceof Nbt.DoubleTag) {
            return Double.valueOf(((Nbt.DoubleTag) tag).value());
        }
        return null;
    }
}
