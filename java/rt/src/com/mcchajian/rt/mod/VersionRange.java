package com.mcchajian.rt.mod;

import java.util.ArrayList;
import java.util.List;

/**
 * 版本约束求值（Fabric {@code depends} 谓词 + Forge/NeoForge {@code versionRange}）。
 *
 * <p>支持的形式：</p>
 * <ul>
 *   <li>Fabric 单谓词：{@code >=0.15.0}、{@code <1.22}、{@code =1.0.0}、{@code ~1.21.11}、
 *       {@code ^1.2.3}、{@code 1.21.x}、{@code 1.21.*}、{@code *}；</li>
 *   <li>Fabric 多谓词（空格分隔 = AND）：{@code >=1.20 <1.22}；</li>
 *   <li>Maven/Forge 区间：{@code [47,)}、{@code [1.0,2.0)}、{@code (,1.0]}、{@code [1.0]}。</li>
 * </ul>
 *
 * <p>解析不了的形式抛 {@link ModException}（由调用方转成该 mod 的明确失败原因），
 * <b>不会</b>把未知约束当成"满足"。</p>
 */
final class VersionRange {

    private VersionRange() {
    }

    /** 版本约束是否满足；{@code range} 为空表示不约束。 */
    static boolean matches(final String range, final String version) {
        String text = range == null ? "" : range.trim();
        if (text.isEmpty()) {
            return true;
        }
        if (text.charAt(0) == '[' || text.charAt(0) == '(') {
            return matchMavenRange(text, version);
        }
        String[] tokens = text.split("\\s+");
        for (String token : tokens) {
            if (!token.isEmpty() && !matchToken(token, version)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ forms

    private static boolean matchMavenRange(final String text, final String version) {
        char open = text.charAt(0);
        char close = text.charAt(text.length() - 1);
        if (close != ']' && close != ')') {
            throw new ModException("无法解析版本区间 '" + text + "'：缺少 ']' 或 ')'");
        }
        String inner = text.substring(1, text.length() - 1).trim();
        String lower = "";
        String upper = "";
        int comma = inner.indexOf(',');
        if (comma < 0) {
            if (open == '(' || close == ')') {
                throw new ModException("无法解析版本区间 '" + text + "'：单版本必须写成 [x]");
            }
            lower = inner;
            upper = inner;
        } else {
            if (inner.indexOf(',', comma + 1) >= 0) {
                throw new ModException("无法解析版本区间 '" + text
                        + "'：不支持多段并集（只支持 [lo,hi) 形式）");
            }
            lower = inner.substring(0, comma).trim();
            upper = inner.substring(comma + 1).trim();
        }
        if (!lower.isEmpty()) {
            int cmp = compare(version, lower);
            if (cmp < 0 || (cmp == 0 && open == '(')) {
                return false;
            }
        } else if (open == '[') {
            throw new ModException("无法解析版本区间 '" + text + "'：'[' 需要下界");
        }
        if (!upper.isEmpty()) {
            int cmp = compare(version, upper);
            if (cmp > 0 || (cmp == 0 && close == ')')) {
                return false;
            }
        } else if (close == ']') {
            throw new ModException("无法解析版本区间 '" + text + "'：']' 需要上界");
        }
        return true;
    }

    private static boolean matchToken(final String token, final String version) {
        String text = token.trim();
        if (text.isEmpty()) {
            return true;
        }
        if (text.equals("*") || text.equalsIgnoreCase("x")) {
            return true;
        }
        String operator;
        String operand;
        if (text.startsWith(">=") || text.startsWith("<=") || text.startsWith("==")) {
            operator = text.substring(0, 2);
            operand = text.substring(2).trim();
        } else if (text.startsWith(">") || text.startsWith("<") || text.startsWith("=")
                || text.startsWith("~") || text.startsWith("^")) {
            operator = text.substring(0, 1);
            operand = text.substring(1).trim();
        } else {
            operator = "";
            operand = text;
        }
        if (operand.isEmpty()) {
            throw new ModException("无法解析版本约束 '" + token + "'：运算符后缺少版本号");
        }
        if (isWildcard(operand)) {
            return matchWildcard(operand, version);
        }
        int cmp = compare(version, operand);
        switch (operator) {
            case ">=":
                return cmp >= 0;
            case "<=":
                return cmp <= 0;
            case ">":
                return cmp > 0;
            case "<":
                return cmp < 0;
            case "=":
            case "==":
                return cmp == 0;
            case "~":
                return cmp >= 0 && compare(version, tildeUpperBound(operand)) < 0;
            case "^":
                return cmp >= 0 && compare(version, caretUpperBound(operand)) < 0;
            default:
                return cmp == 0;
        }
    }

    private static boolean isWildcard(final String version) {
        String[] parts = version.split("\\.");
        for (String part : parts) {
            if (part.equalsIgnoreCase("x") || part.equals("*")) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchWildcard(final String pattern, final String version) {
        String[] patternParts = pattern.split("\\.");
        String[] versionParts = version.split("\\.");
        for (int i = 0; i < patternParts.length; i++) {
            String part = patternParts[i];
            if (part.equalsIgnoreCase("x") || part.equals("*")) {
                return true;
            }
            if (i >= versionParts.length) {
                return false;
            }
            if (!numericOrTextEquals(part, versionParts[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean numericOrTextEquals(final String left, final String right) {
        if (left.equals(right)) {
            return true;
        }
        try {
            return Long.parseLong(left) == Long.parseLong(right);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** {@code ~1.2.3} 的上界 1.3.0；{@code ~1.2} -> 1.3.0；{@code ~1} -> 2.0.0。 */
    static String tildeUpperBound(final String version) {
        long[] numeric = numericPrefix(version);
        if (numeric.length >= 2) {
            return (numeric[0]) + "." + (numeric[1] + 1) + ".0";
        }
        long major = numeric.length >= 1 ? numeric[0] : 0L;
        return (major + 1) + ".0.0";
    }

    /** {@code ^1.2.3} 的上界 2.0.0；{@code ^0.2.3} -> 0.3.0；{@code ^0.0.3} -> 0.0.4。 */
    static String caretUpperBound(final String version) {
        long[] numeric = numericPrefix(version);
        long major = numeric.length >= 1 ? numeric[0] : 0L;
        long minor = numeric.length >= 2 ? numeric[1] : 0L;
        long patch = numeric.length >= 3 ? numeric[2] : 0L;
        if (major > 0) {
            return (major + 1) + ".0.0";
        }
        if (minor > 0) {
            return "0." + (minor + 1) + ".0";
        }
        return "0.0." + (patch + 1);
    }

    private static long[] numericPrefix(final String version) {
        String core = version;
        int cut = core.indexOf('-');
        if (cut < 0) {
            cut = core.indexOf('+');
        }
        if (cut >= 0) {
            core = core.substring(0, cut);
        }
        String[] parts = core.split("\\.");
        List<Long> numbers = new ArrayList<Long>();
        for (String part : parts) {
            if (part.isEmpty()) {
                break;
            }
            try {
                numbers.add(Long.valueOf(Long.parseLong(part)));
            } catch (NumberFormatException e) {
                break;
            }
        }
        long[] out = new long[numbers.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = numbers.get(i).longValue();
        }
        return out;
    }

    // ------------------------------------------------------------------ comparison

    /**
     * 版本比较（数值段按数值比，语义段按字符串比；缺省段视为 0；release 大于 prerelease）。
     *
     * @return 负数 / 0 / 正数，语义同 {@link Comparable#compareTo(Object)}
     */
    static int compare(final String left, final String right) {
        // SemVer：构建元数据（'+' 之后，如 1.1.0+mc1.21.11）不参与优先级比较。
        // 旧实现把 "mc1.21.11" 当成额外的 prerelease token，导致 1.1.0+mc1.21.11 < 1.1.0，
        // 真实模组 depends ">=1.1.0 <2" 因此误判失败（graveyard 4.0.0 实测）。
        List<Token> a = tokenize(stripBuild(left));
        List<Token> b = tokenize(stripBuild(right));
        int max = Math.max(a.size(), b.size());
        for (int i = 0; i < max; i++) {
            Token tokenA = i < a.size() ? a.get(i) : Token.MISSING;
            Token tokenB = i < b.size() ? b.get(i) : Token.MISSING;
            int cmp = tokenA.compareToToken(tokenB);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    /** 去掉 SemVer 构建元数据（第一个 '+' 及其后内容）；null 原样返回。 */
    private static String stripBuild(final String version) {
        if (version == null) {
            return null;
        }
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    private static List<Token> tokenize(final String version) {
        List<Token> tokens = new ArrayList<Token>();
        if (version == null) {
            return tokens;
        }
        int i = 0;
        while (i < version.length()) {
            char c = version.charAt(i);
            if (c == '.' || c == '-' || c == '_' || c == '+') {
                i++;
                continue;
            }
            int start = i;
            if (Character.isDigit(c)) {
                while (i < version.length() && (Character.isDigit(version.charAt(i))
                        || version.charAt(i) == '_')) {
                    i++;
                }
                String raw = version.substring(start, i).replace("_", "");
                try {
                    tokens.add(Token.number(Long.parseLong(raw)));
                } catch (NumberFormatException e) {
                    tokens.add(Token.number(Long.MAX_VALUE));
                }
            } else if (Character.isLetter(c)) {
                while (i < version.length() && Character.isLetter(version.charAt(i))) {
                    i++;
                }
                tokens.add(Token.text(version.substring(start, i)));
            } else {
                // 既不是数字 / 字母，也不是 .-_+ 分隔符的字符（空格、'~'、'!'、'('、
                // 中文标点、emoji…）：一律当分隔符跳过。
                //
                // 关键：这里**必须让 i 前进**。旧实现把它并进文本分支，而文本分支的
                // while 对这类字符一步不走 -> 每轮追加空文本 token 且 i 不变，
                // tokenize 永不返回、tokens 无限增长直到 OOM（审计高危 #1，
                // ModLoader.start() 主线程永久挂死）。跳过等价于 "1.0.0 beta" 与
                // "1.0.0-beta" 同语义：支持的输入集合只扩大、不缩小。
                i++;
            }
        }
        return tokens;
    }

    /** 版本 token：missing / number / text。 */
    private static final class Token {
        static final Token MISSING = new Token(true, 0L, null);

        private final boolean missing;
        private final long number;
        private final String text;

        private Token(final boolean missing, final long number, final String text) {
            this.missing = missing;
            this.number = number;
            this.text = text;
        }

        static Token number(final long value) {
            return new Token(false, value, null);
        }

        static Token text(final String value) {
            return new Token(false, 0L, value);
        }

        int compareToToken(final Token other) {
            if (missing && other.missing) {
                return 0;
            }
            if (missing) {
                // 缺失段视为 0；对方是 prerelease 文本时，release 更大。
                return other.text != null ? 1 : Long.compare(0L, other.number);
            }
            if (other.missing) {
                return text != null ? -1 : Long.compare(number, 0L);
            }
            if (text != null && other.text != null) {
                return text.compareTo(other.text);
            }
            if (text != null) {
                return -1;   // 文本(prerelease) < 数字(release)
            }
            if (other.text != null) {
                return 1;
            }
            return Long.compare(number, other.number);
        }
    }
}
