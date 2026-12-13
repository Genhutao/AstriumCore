// ============================================================================
//  org.bukkit.GameMode —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏模式——<b>真实实现</b>（生成壳 4 个方法全部 UOE）。
 *
 * <p>值映射来自原版 NMS {@code GameType}：SURVIVAL=0、CREATIVE=1、ADVENTURE=2、
 * SPECTATOR=3（协议固定常量）；翻译键 = {@code gameMode.<小写名>}。
 */
public enum GameMode implements net.kyori.adventure.translation.Translatable {
    CREATIVE(1),
    SURVIVAL(0),
    ADVENTURE(2),
    SPECTATOR(3);

    private final int value;
    private final String translationKey;

    private static final Map<Integer, GameMode> BY_ID = new HashMap<>();

    GameMode(final int value) {
        this.value = value;
        this.translationKey = "gameMode." + name().toLowerCase(Locale.ROOT);
    }

    static {
        for (GameMode mode : values()) {
            BY_ID.put(Integer.valueOf(mode.value), mode);
        }
    }

    @Override
    public String translationKey() {
        return translationKey;
    }

    public int getValue() {
        return value;
    }

    public static GameMode getByValue(final int p0) {
        return BY_ID.get(Integer.valueOf(p0));
    }

    /** CREATIVE / SPECTATOR 无敌（原版 GameType.isInvulnerable）。 */
    public boolean isInvulnerable() {
        return this == CREATIVE || this == SPECTATOR;
    }
}
