package org.bukkit.scoreboard;

import java.util.List;
import java.util.Locale;

import net.kyori.adventure.util.Index;

/**
 * 计分板显示位置—— <b>手写真实实现</b>，取代生成器壳（生成壳的枚举常量顺序正确，
 * 但 {@code getId()} / {@code toString()} / {@code NAMES} 全部是 stub）。
 *
 * <p><b>语义来源</b>：{@code paper-api-1.21.11} 的 {@code DisplaySlot.class}
 * （{@code javap -c} 反汇编，含 {@code getName/id} 与 {@code toString() = getId()}）。
 *
 * <p><b>线缆序数（冻结）</b>：{@code 0x60 set_display_objective} 的 slot 字段 = 枚举
 * <b>序数</b>（vanilla {@code FriendlyByteBuf.writeById}），与 vanilla
 * {@code net.minecraft.world.scores.DisplaySlot} 一一对应：
 * <pre>
 *   0 LIST | 1 SIDEBAR | 2 BELOW_NAME
 *   3..18 TEAM_BLACK..TEAM_WHITE（按 ChatFormatting 颜色顺序）
 * </pre>
 * 实测字节（{@code build/tmp/p108/p108.txt}）：SIDEBAR→{@code 01}、BELOW_NAME→{@code 02}、
 * LIST→{@code 00}、TEAM_RED→{@code 0F}。本枚举常量顺序与上表相同（{@link #wireOrdinal()}）。
 */
public enum DisplaySlot {
    PLAYER_LIST("list"),
    SIDEBAR("sidebar"),
    BELOW_NAME("below_name"),
    SIDEBAR_TEAM_BLACK("sidebar.team.black"),
    SIDEBAR_TEAM_DARK_BLUE("sidebar.team.dark_blue"),
    SIDEBAR_TEAM_DARK_GREEN("sidebar.team.dark_green"),
    SIDEBAR_TEAM_DARK_AQUA("sidebar.team.dark_aqua"),
    SIDEBAR_TEAM_DARK_RED("sidebar.team.dark_red"),
    SIDEBAR_TEAM_DARK_PURPLE("sidebar.team.dark_purple"),
    SIDEBAR_TEAM_GOLD("sidebar.team.gold"),
    SIDEBAR_TEAM_GRAY("sidebar.team.gray"),
    SIDEBAR_TEAM_DARK_GRAY("sidebar.team.dark_gray"),
    SIDEBAR_TEAM_BLUE("sidebar.team.blue"),
    SIDEBAR_TEAM_GREEN("sidebar.team.green"),
    SIDEBAR_TEAM_AQUA("sidebar.team.aqua"),
    SIDEBAR_TEAM_RED("sidebar.team.red"),
    SIDEBAR_TEAM_LIGHT_PURPLE("sidebar.team.light_purple"),
    SIDEBAR_TEAM_YELLOW("sidebar.team.yellow"),
    SIDEBAR_TEAM_WHITE("sidebar.team.white");

    /** 名字 → 枚举 的双向索引（Paper 语义：{@code Index.create(DisplaySlot::getId, values())}）。 */
    public static final Index<String, DisplaySlot> NAMES =
            Index.create(DisplaySlot::getId, List.of(values()));

    private final String id;

    DisplaySlot(final String id) {
        this.id = id;
    }

    /** {@code "sidebar"} / {@code "below_name"} / {@code "sidebar.team.red"} 等。 */
    public String getId() {
        return id;
    }

    /**
     * 774 {@code set_display_objective} 的 slot 字段值 = 本枚举序数（vanilla 序数同表，
     * 见类注释；0=LIST … 18=TEAM_WHITE）。
     */
    public int wireOrdinal() {
        return ordinal();
    }

    /** Paper 语义：{@code toString() = getId()}。 */
    @Override
    public String toString() {
        return id;
    }

    /**
     * 由 {@code "sidebar.team.red"} 之类 id 反查（{@code null} = 未知 id）。
     *
     * <p>小写规范化后走 {@link #NAMES}（id 全小写，与 vanilla 一致）。
     */
    public static DisplaySlot byId(final String id) {
        if (id == null) {
            return null;
        }
        return NAMES.value(id.toLowerCase(Locale.ROOT));
    }
}
