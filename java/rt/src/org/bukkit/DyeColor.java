// ============================================================================
//  org.bukkit.DyeColor —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 16 种染料色——<b>真实实现</b>（生成壳 9 个方法全部 UOE）。
 *
 * <p>数据取自 paper-api {@code org.bukkit.DyeColor} 的字节码常量（javap 逐项解析）：
 * 每种颜色的 (woolData, dyeData, Color, FireworkColor)。legacy 数据号 = 枚举声明序
 * （wool=ordinal，dye=15-ordinal，与 1.12- 协议一致）。
 */
public enum DyeColor {

    WHITE(0, 15, 0xF9FFFE, 0xF0F0F0),
    ORANGE(1, 14, 0xF9801D, 0xEB8844),
    MAGENTA(2, 13, 0xC74EBD, 0xC354CD),
    LIGHT_BLUE(3, 12, 0x3AB3DA, 0x6689D3),
    YELLOW(4, 11, 0xFED83D, 0xDECF2A),
    LIME(5, 10, 0x80C71F, 0x41CD34),
    PINK(6, 9, 0xF38BAA, 0xD88198),
    GRAY(7, 8, 0x474F52, 0x434343),
    LIGHT_GRAY(8, 7, 0x9D9D97, 0xABABAB),
    CYAN(9, 6, 0x169C9C, 0x287697),
    PURPLE(10, 5, 0x8932B8, 0x7B2FBE),
    BLUE(11, 4, 0x3C44AA, 0x253192),
    BROWN(12, 3, 0x835432, 0x51301A),
    GREEN(13, 2, 0x5E7C16, 0x3B511A),
    RED(14, 1, 0xB02E26, 0xB3312C),
    BLACK(15, 0, 0x1D1D21, 0x1E1B1B);

    private final byte woolData;
    private final byte dyeData;
    private final org.bukkit.Color color;
    private final org.bukkit.Color firework;

    private static final Map<org.bukkit.Color, org.bukkit.DyeColor> BY_COLOR = new HashMap<>();
    private static final Map<org.bukkit.Color, org.bukkit.DyeColor> BY_FIREWORK = new HashMap<>();
    private static final org.bukkit.DyeColor[] BY_WOOL_DATA = new org.bukkit.DyeColor[16];
    private static final org.bukkit.DyeColor[] BY_DYE_DATA = new org.bukkit.DyeColor[16];

    DyeColor(final int woolData, final int dyeData, final int color, final int firework) {
        this.woolData = (byte) woolData;
        this.dyeData = (byte) dyeData;
        this.color = org.bukkit.Color.fromRGB(color);
        this.firework = org.bukkit.Color.fromRGB(firework);
        // 注意：枚举常量先于本类静态字段初始化，索引表在下方 static 块一次性填充。
    }

    static {
        for (DyeColor color : values()) {
            BY_WOOL_DATA[color.woolData & 0xFF] = color;
            BY_DYE_DATA[color.dyeData & 0xFF] = color;
            BY_COLOR.put(color.color, color);
            BY_FIREWORK.put(color.firework, color);
        }
    }

    public byte getWoolData() {
        return woolData;
    }

    public byte getDyeData() {
        return dyeData;
    }

    public org.bukkit.Color getColor() {
        return color;
    }

    public org.bukkit.Color getFireworkColor() {
        return firework;
    }

    public static org.bukkit.DyeColor getByWoolData(final byte p0) {
        final int index = p0 & 0xFF;
        return index < BY_WOOL_DATA.length ? BY_WOOL_DATA[index] : null;
    }

    public static org.bukkit.DyeColor getByDyeData(final byte p0) {
        final int index = p0 & 0xFF;
        return index < BY_DYE_DATA.length ? BY_DYE_DATA[index] : null;
    }

    public static org.bukkit.DyeColor getByColor(final org.bukkit.Color p0) {
        return p0 == null ? null : BY_COLOR.get(p0);
    }

    public static org.bukkit.DyeColor getByFireworkColor(final org.bukkit.Color p0) {
        return p0 == null ? null : BY_FIREWORK.get(p0);
    }

    /** legacy 名称解析（"SILVER" → LIGHT_GRAY、"PINK" 保持等，Bukkit 1.12 命名兼容）。 */
    public static org.bukkit.DyeColor legacyValueOf(final String p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("name cannot be null");
        }
        final String name = p0.toUpperCase(Locale.ROOT);
        switch (name) {
            case "SILVER":
                return LIGHT_GRAY;
            case "LIGHTBLUE":
                return LIGHT_BLUE;
            case "LIGHTGRAY":
                return LIGHT_GRAY;
            case "PINK":
                return PINK;
            default:
                return valueOf(name);
        }
    }
}
