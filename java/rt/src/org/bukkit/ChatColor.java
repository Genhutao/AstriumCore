package org.bukkit;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 聊天颜色/格式码——<b>真实实现</b>，取代生成器壳（生成壳 12 个方法全部
 * {@code throw UOE("stub")}，枚举常量顺序与 paper-api 一致）。
 *
 * <p>颜色/格式码是 Minecraft 协议里<b>固定的常量</b>（§0..§f 颜色、§k..§o 格式、§r 重置），
 * 不是运行期数据，因此可直接真实实现。所有方法语义与 Bukkit/Paper 的
 * {@code ChatColor} 对齐：{@link #stripColor}、{@link #translateAlternateColorCodes}、
 * {@link #getLastColors}、{@link #getByChar(char)}。
 */
public enum ChatColor {
    BLACK('0', false),
    DARK_BLUE('1', false),
    DARK_GREEN('2', false),
    DARK_AQUA('3', false),
    DARK_RED('4', false),
    DARK_PURPLE('5', false),
    GOLD('6', false),
    GRAY('7', false),
    DARK_GRAY('8', false),
    BLUE('9', false),
    GREEN('a', false),
    AQUA('b', false),
    RED('c', false),
    LIGHT_PURPLE('d', false),
    YELLOW('e', false),
    WHITE('f', false),
    MAGIC('k', true),
    BOLD('l', true),
    STRIKETHROUGH('m', true),
    UNDERLINE('n', true),
    ITALIC('o', true),
    RESET('r', true);

    /** 颜色前缀字符（§）。 */
    public static final char COLOR_CHAR = '\u00a7';
    /** 剥色正则：{@code §[0-9a-fk-or]}（大小写不敏感）。 */
    private static final Pattern STRIP_COLOR_PATTERN =
            Pattern.compile("(?i)" + COLOR_CHAR + "[0-9A-FK-OR]");
    /** 可翻译的合法颜色/格式字符表（小写）。 */
    private static final String ALL_CODES = "0123456789abcdefklmnor";

    private final int intCode;
    private final char code;
    private final boolean isFormat;
    private final String toString;

    private static final Map<Integer, ChatColor> BY_ID = new HashMap<>();
    private static final Map<Character, ChatColor> BY_CHAR = new HashMap<>();

    ChatColor(final char code, final boolean isFormat) {
        this.intCode = ordinal();
        this.code = code;
        this.isFormat = isFormat;
        this.toString = String.valueOf(COLOR_CHAR) + code;
        // 注意：枚举常量的构造早于本类静态字段初始化，不能在这里写 BY_ID/BY_CHAR
        // （否则 NPE）；索引表在下方 static 块里一次性填充。
    }

    static {
        for (ChatColor color : values()) {
            BY_ID.put(Integer.valueOf(color.intCode), color);
            BY_CHAR.put(Character.valueOf(color.code), color);
        }
    }

    /** 转成 BungeeCord 同名颜色对象（md_5 ChatColor 在依赖里是真实实现）。 */
    public net.md_5.bungee.api.ChatColor asBungee() {
        final net.md_5.bungee.api.ChatColor bungee =
                net.md_5.bungee.api.ChatColor.getByChar(code);
        if (bungee == null) {
            throw new UnsupportedOperationException(
                    "not implemented: ChatColor.asBungee（md_5 ChatColor 无该字符映射：§" + code + "）");
        }
        return bungee;
    }

    /** 颜色/格式字符（不含 § 前缀）。 */
    public char getChar() {
        return code;
    }

    /** 含 § 前缀的字符串形式。 */
    @Override
    public String toString() {
        return toString;
    }

    /** 是否为格式码（§k..§o、§r）。 */
    public boolean isFormat() {
        return isFormat;
    }

    /** 是否为颜色码（§0..§f）。 */
    public boolean isColor() {
        return !isFormat && this != RESET;
    }

    /** 按颜色字符取枚举；未知返回 {@code null}。 */
    public static ChatColor getByChar(final char p0) {
        return BY_CHAR.get(Character.valueOf(p0));
    }

    /** 按颜色字符串首字符取枚举；空串返回 {@code null}。 */
    public static ChatColor getByChar(final String p0) {
        if (p0 == null || p0.isEmpty()) {
            return null;
        }
        return getByChar(p0.charAt(0));
    }

    /** 去掉所有颜色/格式码；null 返回 null。 */
    public static String stripColor(final String p0) {
        if (p0 == null) {
            return null;
        }
        return STRIP_COLOR_PATTERN.matcher(p0).replaceAll("");
    }

    /**
     * 把 {@code altColorChar} 前缀的伪颜色码翻译成 § 前缀（插件常见 {@code &a} 写法）。
     * 只翻译合法的颜色/格式字符，其余保持原样。
     */
    public static String translateAlternateColorCodes(final char p0, final String p1) {
        if (p1 == null) {
            return null;
        }
        final char[] b = p1.toCharArray();
        for (int i = 0; i < b.length - 1; i++) {
            if (b[i] == p0 && ALL_CODES.indexOf(Character.toLowerCase(b[i + 1])) > -1) {
                b[i] = COLOR_CHAR;
                b[i + 1] = Character.toLowerCase(b[i + 1]);
            }
        }
        return new String(b);
    }

    /**
     * 取字符串末尾仍然生效的颜色/格式码（从尾部向前找，遇到第一个颜色码即停止）。
     */
    public static String getLastColors(final String p0) {
        if (p0 == null) {
            return null;
        }
        final StringBuilder result = new StringBuilder();
        final int length = p0.length();
        for (int index = length - 1; index > -1; index--) {
            final char section = p0.charAt(index);
            if (section == COLOR_CHAR && index < length - 1) {
                final ChatColor color = getByChar(p0.charAt(index + 1));
                if (color != null) {
                    result.insert(0, color.toString());
                    // 找到颜色码或重置码后，更早的格式码不再影响末尾状态
                    if (color.isColor() || color == RESET) {
                        break;
                    }
                }
            }
        }
        return result.toString();
    }
}
