package org.bukkit.scoreboard;

import com.mcchajian.rt.scoreboard.McCriteria;

import org.bukkit.Material;
import org.bukkit.Statistic;

/**
 * 计分板准则（objective criteria）—— <b>手写真实实现</b>，取代生成器的 athrow 壳
 * （生成壳把 42 个内置准则常量全部置 {@code null}、{@code create} 直接抛 UOE，
 * 无法承载真实计分板）。
 *
 * <p><b>常量语义来源</b>：{@code paper-api-1.21.11} 的 {@code Criteria.class} 静态初始化
 * （{@code javap -c}）逐条导出——注意 Paper 的实现是
 * {@code DUMMY = Bukkit.getScoreboardCriteria("dummy")}；本实现改为直连
 * {@link McCriteria#byName(String)}（同一语义，但不在类初始化期依赖 Server 单例，
 * 避免插件在 Server 尚未注入时触发 {@code Criteria.*} 静态字段导致初始化失败）。
 *
 * <p>准则名是<b>协议外</b>语义键（不进任何 774 包；{@code set_objective} 只带 objective
 * 名/displayName/renderType），因此 Java 侧真实实现即可。
 *
 * <p>{@link #statistic} 需要 {@code Statistic → 准则名}（{@code minecraft.mined:
 * minecraft.stone} 形态）的映射表，依赖 Material/EntityType 注册表与 native 侧统计键表；
 * 本运行时无该数据源 → 明确抛 {@link UnsupportedOperationException}（不伪造准则名）。
 */
public interface Criteria {

    // ------------------------------------------------------------------
    // 内置准则（名字与 paper-api 逐字一致）
    // ------------------------------------------------------------------

    Criteria DUMMY = McCriteria.byName("dummy");
    Criteria TRIGGER = McCriteria.byName("trigger");
    Criteria DEATH_COUNT = McCriteria.byName("deathCount");
    Criteria PLAYER_KILL_COUNT = McCriteria.byName("playerKillCount");
    Criteria TOTAL_KILL_COUNT = McCriteria.byName("totalKillCount");
    Criteria HEALTH = McCriteria.byName("health");
    Criteria FOOD = McCriteria.byName("food");
    Criteria AIR = McCriteria.byName("air");
    Criteria ARMOR = McCriteria.byName("armor");
    Criteria XP = McCriteria.byName("xp");
    Criteria LEVEL = McCriteria.byName("level");

    Criteria TEAM_KILL_BLACK = McCriteria.byName("teamkill.black");
    Criteria TEAM_KILL_DARK_BLUE = McCriteria.byName("teamkill.dark_blue");
    Criteria TEAM_KILL_DARK_GREEN = McCriteria.byName("teamkill.dark_green");
    Criteria TEAM_KILL_DARK_AQUA = McCriteria.byName("teamkill.dark_aqua");
    Criteria TEAM_KILL_DARK_RED = McCriteria.byName("teamkill.dark_red");
    Criteria TEAM_KILL_DARK_PURPLE = McCriteria.byName("teamkill.dark_purple");
    Criteria TEAM_KILL_GOLD = McCriteria.byName("teamkill.gold");
    Criteria TEAM_KILL_GRAY = McCriteria.byName("teamkill.gray");
    Criteria TEAM_KILL_DARK_GRAY = McCriteria.byName("teamkill.dark_gray");
    Criteria TEAM_KILL_BLUE = McCriteria.byName("teamkill.blue");
    Criteria TEAM_KILL_GREEN = McCriteria.byName("teamkill.green");
    Criteria TEAM_KILL_AQUA = McCriteria.byName("teamkill.aqua");
    Criteria TEAM_KILL_RED = McCriteria.byName("teamkill.red");
    Criteria TEAM_KILL_LIGHT_PURPLE = McCriteria.byName("teamkill.light_purple");
    Criteria TEAM_KILL_YELLOW = McCriteria.byName("teamkill.yellow");
    Criteria TEAM_KILL_WHITE = McCriteria.byName("teamkill.white");

    Criteria KILLED_BY_TEAM_BLACK = McCriteria.byName("killedByTeam.black");
    Criteria KILLED_BY_TEAM_DARK_BLUE = McCriteria.byName("killedByTeam.dark_blue");
    Criteria KILLED_BY_TEAM_DARK_GREEN = McCriteria.byName("killedByTeam.dark_green");
    Criteria KILLED_BY_TEAM_DARK_AQUA = McCriteria.byName("killedByTeam.dark_aqua");
    Criteria KILLED_BY_TEAM_DARK_RED = McCriteria.byName("killedByTeam.dark_red");
    Criteria KILLED_BY_TEAM_DARK_PURPLE = McCriteria.byName("killedByTeam.dark_purple");
    Criteria KILLED_BY_TEAM_GOLD = McCriteria.byName("killedByTeam.gold");
    Criteria KILLED_BY_TEAM_GRAY = McCriteria.byName("killedByTeam.gray");
    Criteria KILLED_BY_TEAM_DARK_GRAY = McCriteria.byName("killedByTeam.dark_gray");
    Criteria KILLED_BY_TEAM_BLUE = McCriteria.byName("killedByTeam.blue");
    Criteria KILLED_BY_TEAM_GREEN = McCriteria.byName("killedByTeam.green");
    Criteria KILLED_BY_TEAM_AQUA = McCriteria.byName("killedByTeam.aqua");
    Criteria KILLED_BY_TEAM_RED = McCriteria.byName("killedByTeam.red");
    Criteria KILLED_BY_TEAM_LIGHT_PURPLE = McCriteria.byName("killedByTeam.light_purple");
    Criteria KILLED_BY_TEAM_YELLOW = McCriteria.byName("killedByTeam.yellow");
    Criteria KILLED_BY_TEAM_WHITE = McCriteria.byName("killedByTeam.white");

    /** 准则名（如 {@code "dummy"} / {@code "deathCount"}）。 */
    String getName();

    /** 是否只读（不可由 {@code Score#setScore} 改写；vanilla 的 health/food/… 为只读）。 */
    boolean isReadOnly();

    /** 默认 RenderType（{@code health} 为 {@link RenderType#HEARTS}，其余 INTEGER）。 */
    RenderType getDefaultRenderType();

    /**
     * 按名字创建准则（内置名返回同一实例；自定义名按 Bukkit 语义 readOnly=false/INTEGER）。
     *
     * @throws IllegalArgumentException 名字为空
     */
    static Criteria create(final String name) {
        return McCriteria.byName(name);
    }

    /** 统计类准则：需要 Statistic→准则名映射表（本运行时无该数据源 → 明确 UOE）。 */
    static Criteria statistic(final Statistic statistic, final Material material) {
        throw unsupportedStatistic("Criteria.statistic(Statistic, Material)");
    }

    /** 统计类准则：需要 Statistic→准则名映射表（本运行时无该数据源 → 明确 UOE）。 */
    static Criteria statistic(final Statistic statistic,
                              final org.bukkit.entity.EntityType entityType) {
        throw unsupportedStatistic("Criteria.statistic(Statistic, EntityType)");
    }

    /** 统计类准则：需要 Statistic→准则名映射表（本运行时无该数据源 → 明确 UOE）。 */
    static Criteria statistic(final Statistic statistic) {
        throw unsupportedStatistic("Criteria.statistic(Statistic)");
    }

    /** 三个 statistic 重载的共同拒绝原因（不伪造准则名）。 */
    static UnsupportedOperationException unsupportedStatistic(final String api) {
        return new UnsupportedOperationException(
                "not implemented: " + api + "（缺 Statistic→准则名 映射数据源：需 Material/"
                + "EntityType 注册表 + native 侧统计键表；本运行时无该数据源，不伪造"
                + " \"minecraft.mined:...\" 形式的准则名）");
    }
}
