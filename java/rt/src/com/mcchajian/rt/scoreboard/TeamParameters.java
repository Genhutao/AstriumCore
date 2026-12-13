package com.mcchajian.rt.scoreboard;

import net.kyori.adventure.text.Component;

import org.bukkit.ChatColor;
import org.bukkit.scoreboard.NameTagVisibility;
import org.bukkit.scoreboard.Team;

import com.mcchajian.rt.chat.MessageBridge;

/**
 * Team 的「服务端参数」快照（{@link ScoreboardWire#teamUpsert} 的输入）。
 *
 * <p>与 vanilla {@code ClientboundSetPlayerTeamPacket$Parameters} 一一对应：
 * displayName / options / nametagVisibility / collisionRule / color / prefix / suffix。
 * 两个 Bukkit 入口（Adventure {@code Component} 与 legacy {@code String}）在这里归一化，
 * 保证「同一个 Team 状态只有一种线缆表示」。
 *
 * <p>序数映射（反汇编冻结）：
 * <pre>
 *   nametagVisibility: ALWAYS=0, NEVER=1, HIDE_FOR_OTHER_TEAMS=2, HIDE_FOR_OWN_TEAM=3
 *   collisionRule:     ALWAYS=0, NEVER=1, PUSH_OTHER_TEAMS=2, PUSH_OWN_TEAM=3
 *   color:             ChatFormatting 序数（BLACK=0 .. WHITE=15；无颜色用 RESET=21）
 *   options:           bit0 = allowFriendlyFire, bit1 = seeFriendlyInvisibles
 * </pre>
 * （vanilla 侧 {@code Team$Visibility}/{@code Team$CollisionRule} 的 STREAM_CODEC =
 * {@code ByteBufCodecs.idMapper} → VarInt 序数；{@code ChatFormatting} 用 {@code writeEnum}。
 * 实测字节见 {@code build/tmp/p108/p108.txt} 的 "set_player_team (0x6B)" 段：
 * {@code 02 74 31 00 | 08 00 05 "Team1" | 01 | 00 02 0C | 08 00 01 "[" | 08 00 01 "]" | 00}。）
 */
public final class TeamParameters {

    /** ChatFormatting.RESET 的序数（无颜色时使用；vanilla PlayerTeam 默认即 RESET）。 */
    public static final int COLOR_RESET = 21;

    public final Component displayName;
    public final Component prefix;
    public final Component suffix;
    public final int optionsBits;
    public final int nametagVisibilityOrdinal;
    public final int collisionRuleOrdinal;
    public final int colorOrdinal;

    public TeamParameters(final Component displayName, final Component prefix, final Component suffix,
                   final boolean allowFriendlyFire, final boolean seeFriendlyInvisibles,
                   final NameTagVisibility nametagVisibility,
                   final Team.OptionStatus collisionRule,
                   final ChatColor color) {
        this.displayName = (displayName != null) ? displayName : Component.empty();
        this.prefix = (prefix != null) ? prefix : Component.empty();
        this.suffix = (suffix != null) ? suffix : Component.empty();
        int options = 0;
        if (allowFriendlyFire) {
            options |= 1;
        }
        if (seeFriendlyInvisibles) {
            options |= 2;
        }
        this.optionsBits = options;
        this.nametagVisibilityOrdinal = visibilityOrdinal(nametagVisibility);
        this.collisionRuleOrdinal = collisionOrdinal(collisionRule);
        this.colorOrdinal = colorOrdinal(color);
    }

    /** {@code NameTagVisibility} → vanilla {@code Team$Visibility} 序数。 */
    static int visibilityOrdinal(final NameTagVisibility visibility) {
        if (visibility == null) {
            return 0; // ALWAYS（vanilla PlayerTeam 默认 ALWAYS）
        }
        switch (visibility) {
            case ALWAYS:
                return 0;
            case NEVER:
                return 1;
            case HIDE_FOR_OTHER_TEAMS:
                return 2;
            case HIDE_FOR_OWN_TEAM:
                return 3;
            default:
                throw new IllegalArgumentException("TeamWire: 未知 NameTagVisibility " + visibility);
        }
    }

    /** Bukkit {@code Team.OptionStatus} → vanilla {@code Team$CollisionRule} 序数。 */
    static int collisionOrdinal(final Team.OptionStatus collisionRule) {
        if (collisionRule == null) {
            return 0; // ALWAYS（vanilla 默认）
        }
        switch (collisionRule) {
            case ALWAYS:
                return 0;
            case NEVER:
                return 1;
            case FOR_OTHER_TEAMS: // = pushOtherTeams
                return 2;
            case FOR_OWN_TEAM:    // = pushOwnTeam
                return 3;
            default:
                throw new IllegalArgumentException("TeamWire: 未知 OptionStatus " + collisionRule);
        }
    }

    /**
     * {@link ChatColor} → vanilla {@code ChatFormatting} 序数。
     *
     * <p>Bukkit 的 Team 颜色只允许 16 种颜色（CraftTeam：{@code Color must be a color not a
     * format}）；格式码（BOLD 等）在这里同样拒绝（不静默降级为 RESET）。
     */
    static int colorOrdinal(final ChatColor color) {
        if (color == null) {
            return COLOR_RESET;
        }
        switch (color) {
            case BLACK:
                return 0;
            case DARK_BLUE:
                return 1;
            case DARK_GREEN:
                return 2;
            case DARK_AQUA:
                return 3;
            case DARK_RED:
                return 4;
            case DARK_PURPLE:
                return 5;
            case GOLD:
                return 6;
            case GRAY:
                return 7;
            case DARK_GRAY:
                return 8;
            case BLUE:
                return 9;
            case GREEN:
                return 10;
            case AQUA:
                return 11;
            case RED:
                return 12;
            case LIGHT_PURPLE:
                return 13;
            case YELLOW:
                return 14;
            case WHITE:
                return 15;
            case RESET:
                return COLOR_RESET;
            default:
                throw new IllegalArgumentException("Color must be a color not a format (" + color + ")");
        }
    }

    /** legacy 字符串入口（{@code Team#setPrefix(String)} 等）→ Component。 */
    static Component legacy(final String text) {
        return (text == null) ? Component.empty() : MessageBridge.legacyComponent(text);
    }
}
