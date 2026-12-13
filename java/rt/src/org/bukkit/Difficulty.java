// ============================================================================
//  org.bukkit.Difficulty —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 难度——<b>真实实现</b>（生成壳 3 个方法全部 UOE）。
 *
 * <p>值映射 = 枚举声明序（PEACEFUL=0/EASY=1/NORMAL=2/HARD=3，与原版 Difficulty 一致）；
 * 翻译键 = {@code difficulty.<小写名>}。
 */
public enum Difficulty implements net.kyori.adventure.translation.Translatable {
    PEACEFUL(0),
    EASY(1),
    NORMAL(2),
    HARD(3);

    private final int value;

    private static final Map<Integer, Difficulty> BY_ID = new HashMap<>();

    Difficulty(final int value) {
        this.value = value;
    }

    static {
        for (Difficulty difficulty : values()) {
            BY_ID.put(Integer.valueOf(difficulty.value), difficulty);
        }
    }

    public int getValue() {
        return value;
    }

    @Override
    public String translationKey() {
        return "difficulty." + name().toLowerCase(Locale.ROOT);
    }

    public static Difficulty getByValue(final int p0) {
        return BY_ID.get(Integer.valueOf(p0));
    }
}
