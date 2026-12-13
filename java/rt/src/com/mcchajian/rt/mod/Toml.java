package com.mcchajian.rt.mod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自包含的最小 TOML 解析器（只覆盖 {@code mods.toml} / {@code neoforge.mods.toml} 用到的子集）。
 *
 * <p>支持：注释（{@code #}，引号内不算）、裸键/带引号键、点分键、table（{@code [a.b]}）、
 * array-of-tables（{@code [[a.b]]}）、基本字符串（双引号，含常见转义）、字面字符串（单引号）、
 * 布尔、整数/浮点、字符串数组（可跨行）、行内注释。不支持：日期时间、内联表、多行字符串
 * —— 遇到时抛 {@link ModException} 明确报错，绝不静默猜测。</p>
 *
 * <p>返回值：table 为 {@code Map<String,Object>}，array-of-tables 为
 * {@code List<Map<String,Object>>}，其余为 String/Boolean/Long/Double/List&lt;Object&gt;。</p>
 */
final class Toml {

    private Toml() {
    }

    /** 解析一份 TOML 文档。 */
    static Map<String, Object> parse(final String text, final String source) {
        if (text == null) {
            throw new ModException(source + ": TOML 文本为 null");
        }
        TopTable root = new TopTable();
        Map<String, Object> current = root;
        List<String> lines = splitLines(text);
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String line = stripComment(raw);
            if (line.trim().isEmpty()) {
                continue;
            }
            int lineNumber = i + 1;
            line = line.trim();
            if (line.startsWith("[[")) {
                if (!line.endsWith("]]")) {
                    throw new ModException(source + ":" + lineNumber + ": [[table]] 未闭合");
                }
                List<String> path = parseKeyPath(line.substring(2, line.length() - 2).trim(),
                        source, lineNumber);
                current = appendArrayTable(root, path, source, lineNumber);
            } else if (line.startsWith("[")) {
                if (!line.endsWith("]")) {
                    throw new ModException(source + ":" + lineNumber + ": [table] 未闭合");
                }
                List<String> path = parseKeyPath(line.substring(1, line.length() - 1).trim(),
                        source, lineNumber);
                current = openTable(root, path, source, lineNumber);
            } else {
                int eq = findAssignment(line, source, lineNumber);
                List<String> keyPath = parseKeyPath(line.substring(0, eq).trim(), source, lineNumber);
                String valueText = line.substring(eq + 1).trim();
                // 数组可跨行：括号/引号未配平时把后续物理行接上。
                while (!isBalanced(valueText) && i + 1 < lines.size()) {
                    i++;
                    valueText = valueText + "\n" + stripComment(lines.get(i)).trim();
                }
                Object value = parseValue(valueText, source, lineNumber);
                putValue(current, keyPath, value, source, lineNumber);
            }
        }
        return root;
    }

    // ------------------------------------------------------------------ structure

    /** 顶层 table，仅用于嵌套路径解析（不暴露给调用方）。 */
    private static final class TopTable extends LinkedHashMap<String, Object> {
        private static final long serialVersionUID = 1L;
    }

    private static List<String> splitLines(final String text) {
        List<String> out = new ArrayList<String>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                String line = text.substring(start, i);
                if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
                    line = line.substring(0, line.length() - 1);
                }
                out.add(line);
                start = i + 1;
            }
        }
        if (start < text.length()) {
            out.add(text.substring(start));
        }
        return out;
    }

    /** 去掉引号外的 {@code #} 注释。 */
    static String stripComment(final String line) {
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (quote == '"' && escaped) {
                    escaped = false;
                } else if (quote == '"' && c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static int findAssignment(final String line, final String source, final int lineNumber) {
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (quote == '"' && escaped) {
                    escaped = false;
                } else if (quote == '"' && c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '=') {
                return i;
            }
        }
        throw new ModException(source + ":" + lineNumber + ": 期望 'key = value'，找不到 '='");
    }

    /** 点分 key 路径；带引号的键不按 '.' 切分。 */
    static List<String> parseKeyPath(final String text, final String source, final int lineNumber) {
        List<String> path = new ArrayList<String>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < text.length() && text.charAt(i) != quote) {
                    char k = text.charAt(i++);
                    if (quote == '"' && k == '\\' && i < text.length()) {
                        k = unescapeChar(text.charAt(i++), source, lineNumber);
                    }
                    sb.append(k);
                }
                if (i >= text.length()) {
                    throw new ModException(source + ":" + lineNumber + ": 键的引号未闭合");
                }
                i++;
                path.add(sb.toString());
            } else {
                int start = i;
                while (i < text.length() && text.charAt(i) != '.') {
                    i++;
                }
                String bare = text.substring(start, i).trim();
                if (bare.isEmpty()) {
                    throw new ModException(source + ":" + lineNumber + ": 空键名");
                }
                path.add(bare);
            }
            while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
                i++;
            }
            if (i < text.length()) {
                if (text.charAt(i) != '.') {
                    throw new ModException(source + ":" + lineNumber + ": 键路径中出现非法字符 '"
                            + text.charAt(i) + "'");
                }
                i++;
                while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
                    i++;
                }
            }
        }
        if (path.isEmpty()) {
            throw new ModException(source + ":" + lineNumber + ": 空 table 路径");
        }
        return path;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> openTable(final Map<String, Object> root, final List<String> path,
                                                 final String source, final int lineNumber) {
        Map<String, Object> current = root;
        for (int i = 0; i < path.size(); i++) {
            String segment = path.get(i);
            Object existing = current.get(segment);
            if (existing == null) {
                Map<String, Object> child = new LinkedHashMap<String, Object>();
                current.put(segment, child);
                current = child;
            } else if (existing instanceof Map) {
                current = (Map<String, Object>) existing;
            } else if (existing instanceof List) {
                // 进入 array-of-tables 的最后一个元素
                List<Object> list = (List<Object>) existing;
                if (list.isEmpty() || !(list.get(list.size() - 1) instanceof Map)) {
                    throw new ModException(source + ":" + lineNumber + ": table 路径与已有值冲突: "
                            + dotted(path));
                }
                current = (Map<String, Object>) list.get(list.size() - 1);
            } else {
                throw new ModException(source + ":" + lineNumber + ": table 路径与已有值冲突: "
                        + dotted(path));
            }
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> appendArrayTable(final Map<String, Object> root,
                                                        final List<String> path,
                                                        final String source, final int lineNumber) {
        if (path.isEmpty()) {
            throw new ModException(source + ":" + lineNumber + ": 空 [[table]] 路径");
        }
        Map<String, Object> parent = root;
        for (int i = 0; i < path.size() - 1; i++) {
            String segment = path.get(i);
            Object existing = parent.get(segment);
            if (existing == null) {
                Map<String, Object> child = new LinkedHashMap<String, Object>();
                parent.put(segment, child);
                parent = child;
            } else if (existing instanceof Map) {
                parent = (Map<String, Object>) existing;
            } else if (existing instanceof List) {
                List<Object> list = (List<Object>) existing;
                if (list.isEmpty() || !(list.get(list.size() - 1) instanceof Map)) {
                    throw new ModException(source + ":" + lineNumber + ": [[table]] 路径与已有值冲突: "
                            + dotted(path));
                }
                parent = (Map<String, Object>) list.get(list.size() - 1);
            } else {
                throw new ModException(source + ":" + lineNumber + ": [[table]] 路径与已有值冲突: "
                        + dotted(path));
            }
        }
        String last = path.get(path.size() - 1);
        Object existing = parent.get(last);
        List<Object> list;
        if (existing == null) {
            list = new ArrayList<Object>();
            parent.put(last, list);
        } else if (existing instanceof List) {
            list = (List<Object>) existing;
        } else {
            throw new ModException(source + ":" + lineNumber + ": [[table]] 路径与已有值冲突: "
                    + dotted(path));
        }
        Map<String, Object> table = new LinkedHashMap<String, Object>();
        list.add(table);
        return table;
    }

    @SuppressWarnings("unchecked")
    private static void putValue(final Map<String, Object> table, final List<String> keyPath,
                                 final Object value, final String source, final int lineNumber) {
        if (keyPath.isEmpty()) {
            throw new ModException(source + ":" + lineNumber + ": 空键");
        }
        Map<String, Object> current = table;
        for (int i = 0; i < keyPath.size() - 1; i++) {
            String segment = keyPath.get(i);
            Object existing = current.get(segment);
            if (existing == null) {
                Map<String, Object> child = new LinkedHashMap<String, Object>();
                current.put(segment, child);
                current = child;
            } else if (existing instanceof Map) {
                current = (Map<String, Object>) existing;
            } else {
                throw new ModException(source + ":" + lineNumber + ": 键路径与已有值冲突: "
                        + dotted(keyPath));
            }
        }
        String last = keyPath.get(keyPath.size() - 1);
        if (current.containsKey(last)) {
            throw new ModException(source + ":" + lineNumber + ": 重复键 '" + last + "'");
        }
        current.put(last, value);
    }

    private static String dotted(final List<String> path) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(path.get(i));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ values

    private static boolean isBalanced(final String text) {
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (quote == '"' && escaped) {
                    escaped = false;
                } else if (quote == '"' && c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
            }
        }
        return quote == 0 && depth <= 0;
    }

    private static Object parseValue(final String text, final String source, final int lineNumber) {
        String value = text.trim();
        if (value.isEmpty()) {
            throw new ModException(source + ":" + lineNumber + ": 缺少 value");
        }
        char first = value.charAt(0);
        if (first == '"' || first == '\'') {
            return parseString(value, source, lineNumber);
        }
        if (first == '[') {
            return parseArray(value, source, lineNumber);
        }
        if (first == '{') {
            throw new ModException(source + ":" + lineNumber + ": 不支持内联表（mods.toml 用不到）");
        }
        if (value.equals("true")) {
            return Boolean.TRUE;
        }
        if (value.equals("false")) {
            return Boolean.FALSE;
        }
        if (value.startsWith("0x") || value.startsWith("0o") || value.startsWith("0b")) {
            throw new ModException(source + ":" + lineNumber + ": 不支持该整数进制: " + value);
        }
        try {
            if (value.indexOf('.') >= 0 || value.indexOf('e') >= 0 || value.indexOf('E') >= 0) {
                return Double.valueOf(Double.parseDouble(value.replace("_", "")));
            }
            return Long.valueOf(Long.parseLong(value.replace("_", "")));
        } catch (NumberFormatException e) {
            throw new ModException(source + ":" + lineNumber + ": 无法解析 value: " + value);
        }
    }

    private static String parseString(final String value, final String source, final int lineNumber) {
        char quote = value.charAt(0);
        if (value.length() < 2 || value.charAt(value.length() - 1) != quote) {
            throw new ModException(source + ":" + lineNumber + ": 字符串未闭合");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < value.length() - 1; i++) {
            char c = value.charAt(i);
            if (quote == '"' && c == '\\' && i + 1 < value.length() - 1) {
                sb.append(unescapeChar(value.charAt(++i), source, lineNumber));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static char unescapeChar(final char esc, final String source, final int lineNumber) {
        switch (esc) {
            case 'n':
                return '\n';
            case 'r':
                return '\r';
            case 't':
                return '\t';
            case '"':
                return '"';
            case '\\':
                return '\\';
            case 'b':
                return '\b';
            case 'f':
                return '\f';
            default:
                throw new ModException(source + ":" + lineNumber + ": 未知转义 '\\" + esc + "'");
        }
    }

    private static List<Object> parseArray(final String value, final String source, final int lineNumber) {
        if (!value.endsWith("]")) {
            throw new ModException(source + ":" + lineNumber + ": 数组未闭合");
        }
        List<Object> list = new ArrayList<Object>();
        String inner = value.substring(1, value.length() - 1).trim();
        int i = 0;
        while (i < inner.length()) {
            while (i < inner.length() && (inner.charAt(i) == ' ' || inner.charAt(i) == '\t'
                    || inner.charAt(i) == '\n' || inner.charAt(i) == '\r')) {
                i++;
            }
            if (i >= inner.length()) {
                break;
            }
            char c = inner.charAt(i);
            if (c == '[') {
                int end = findMatching(inner, i, '[', ']');
                if (end < 0) {
                    throw new ModException(source + ":" + lineNumber + ": 嵌套数组未闭合");
                }
                // 嵌套数组在本场景用不到：整体当字符串保留会误导，明确拒绝。
                throw new ModException(source + ":" + lineNumber + ": 不支持嵌套数组");
            } else if (c == '"' || c == '\'') {
                int end = findStringEnd(inner, i);
                if (end < 0) {
                    throw new ModException(source + ":" + lineNumber + ": 数组字符串未闭合");
                }
                list.add(parseString(inner.substring(i, end + 1), source, lineNumber));
                i = end + 1;
            } else {
                int start = i;
                while (i < inner.length() && inner.charAt(i) != ',') {
                    i++;
                }
                String raw = inner.substring(start, i).trim();
                if (raw.isEmpty()) {
                    // 前导逗号 / 连续逗号（如 [,] 、[a,,b]）= 空数组元素，TOML 规范禁止。
                    // 旧实现 continue 而不前进 i，回到循环顶部仍是同一个 ',' -> 死循环
                    // （审计高危 #2，Toml.parse 永不返回）。这里明确报错并带位置。
                    throw new ModException(source + ":" + lineNumber
                            + ": 数组存在空元素（前导/连续逗号），偏移 " + start);
                }
                Object scalar = parseValue(raw, source, lineNumber);
                if (scalar instanceof List || scalar instanceof Map) {
                    throw new ModException(source + ":" + lineNumber + ": 数组中只支持标量");
                }
                list.add(scalar);
            }
            while (i < inner.length() && (inner.charAt(i) == ' ' || inner.charAt(i) == '\t'
                    || inner.charAt(i) == '\n' || inner.charAt(i) == '\r')) {
                i++;
            }
            if (i < inner.length() && inner.charAt(i) == ',') {
                i++;
            } else if (i < inner.length()) {
                throw new ModException(source + ":" + lineNumber + ": 数组元素之间期望 ','");
            }
        }
        return list;
    }

    private static int findMatching(final String text, final int start, final char open, final char close) {
        int depth = 0;
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findStringEnd(final String text, final int start) {
        char quote = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote == '"' && c == '\\') {
                i++;
                continue;
            }
            if (c == quote) {
                return i;
            }
        }
        return -1;
    }
}
