package com.mcchajian.rt.scoreboard;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.RenderType;

/**
 * {@link Criteria} 的<b>真实实现</b>：vanilla {@code ObjectiveCriteria} 的最小映射。
 *
 * <h2>数据来源（反汇编冻结，不按记忆猜）</h2>
 * {@code net.minecraft.world.scores.criteria.ObjectiveCriteria} 的 {@code static {}}：
 * 内置准则名与 {@code (name, …readOnly…, RenderType)} 三元组：
 * <pre>
 *   dummy / trigger / deathCount / playerKillCount / totalKillCount → readOnly = false
 *   health            → readOnly = true,  RenderType = HEARTS
 *   food/air/armor/xp/level（及 teamkill.* / killedByTeam.*）→ readOnly = true, INTEGER
 * </pre>
 * 这些名字是<b>协议外</b>的语义键（不进任何线缆包：{@code set_objective} 只带
 * objective 名/displayName/renderType，不带 criteria），因此本地实现即可，无需 native 数据源。
 *
 * <p>{@code Criteria.statistic(...)} 需要 Statistic→准则名 的映射表（{@code minecraft.mined:
 * minecraft.stone} 这类，依赖 Material/EntityType 注册表 <b>及 native 侧统计键表</b>），
 * 本运行时没有该数据源 → 在 {@link Criteria#statistic} 明确抛 UOE（不伪造准则名）。
 *
 * <p><b>线程</b>：不可变对象（除无状态缓存外），线程安全；{@link #byName} 用
 * {@link LinkedHashMap} + 类锁填充（只发生一次，之后纯 map 读）。
 */
public final class McCriteria implements Criteria {

    /** 内置准则注册表（名字 → 实例；顺序稳定，便于诊断）。 */
    private static final Map<String, McCriteria> BUILTIN = new LinkedHashMap<>();

    static {
        // dummy / trigger：无默认 renderType 偏好（INTEGER）
        register("dummy", false, RenderType.INTEGER);
        register("trigger", false, RenderType.INTEGER);
        register("deathCount", false, RenderType.INTEGER);
        register("playerKillCount", false, RenderType.INTEGER);
        register("totalKillCount", false, RenderType.INTEGER);
        register("health", true, RenderType.HEARTS);
        register("food", true, RenderType.INTEGER);
        register("air", true, RenderType.INTEGER);
        register("armor", true, RenderType.INTEGER);
        register("xp", true, RenderType.INTEGER);
        register("level", true, RenderType.INTEGER);
        final String[] colors = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
            "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red",
            "light_purple", "yellow", "white"};
        for (final String color : colors) {
            register("teamkill." + color, true, RenderType.INTEGER);
            register("killedByTeam." + color, true, RenderType.INTEGER);
        }
    }

    private final String name;
    private final boolean readOnly;
    private final RenderType defaultRenderType;

    private McCriteria(final String name, final boolean readOnly,
                       final RenderType defaultRenderType) {
        this.name = name;
        this.readOnly = readOnly;
        this.defaultRenderType = defaultRenderType;
    }

    private static void register(final String name, final boolean readOnly,
                                 final RenderType renderType) {
        BUILTIN.put(name, new McCriteria(name, readOnly, renderType));
    }

    /**
     * 按准则名取 {@link Criteria}（内置名返回同一实例；自定义名按 Bukkit
     * {@code Criteria.create} 语义创建 readOnly=false / INTEGER 的准则）。
     *
     * @throws IllegalArgumentException name 为空
     */
    public static Criteria byName(final String name) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Criteria name cannot be null/empty");
        }
        synchronized (McCriteria.class) {
            final McCriteria builtin = BUILTIN.get(name);
            if (builtin != null) {
                return builtin;
            }
            final McCriteria custom = new McCriteria(name, false, RenderType.INTEGER);
            BUILTIN.put(name, custom);
            return custom;
        }
    }

    /** 内置准则名清单（诊断/自测用，只读快照）。 */
    public static String[] builtinNames() {
        synchronized (McCriteria.class) {
            return BUILTIN.keySet().toArray(new String[0]);
        }
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean isReadOnly() {
        return readOnly;
    }

    @Override
    public RenderType getDefaultRenderType() {
        return defaultRenderType;
    }

    @Override
    public String toString() {
        return "McCriteria{" + name + ", readOnly=" + readOnly
                + ", renderType=" + defaultRenderType + "}";
    }
}
