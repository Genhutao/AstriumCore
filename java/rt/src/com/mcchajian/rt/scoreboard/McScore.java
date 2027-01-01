package com.mcchajian.rt.scoreboard;

import net.kyori.adventure.text.Component;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * {@link Score} 的<b>真实实现</b>：一个 (objective, entry) 的分数值。
 *
 * <h2>语义（对照 CraftScore）</h2>
 * <ul>
 *   <li>{@code setScore(int)} → 下发 {@code 0x6C set_score}；objective 注销后抛
 *       {@link IllegalStateException}（"Unregistered objective"）。</li>
 *   <li>{@code resetScore()} → 下发 {@code 0x4D reset_score}；<b>未设置</b>时抛
 *       {@link IllegalStateException}（"Cannot reset a score that is not set"）。</li>
 *   <li>{@code isScoreSet()} 反映"是否真的写过分数"（与 Bukkit 契约一致；
 *       {@code Objective#getScore} 只创建句柄、不发包）。</li>
 *   <li>{@code customName(Component)} 支持下线：随 {@code 0x6C} 的 Optional display 字段
 *       下发（实测 {@code ... 2A 01 08 00 02 68 69 00}）。</li>
 * </ul>
 *
 * <p><b>明确未实现</b>：{@code numberFormat}（Paper 数字格式子系统未接线，UOE 带原因）。
 */
public final class McScore implements Score {

    private final McObjective objective;
    private final String entry;
    private int value;
    private boolean scoreSet;
    private boolean triggerable;
    private boolean unregistered;
    private Component customName;

    McScore(final McObjective objective, final String entry) {
        this.objective = objective;
        this.entry = entry;
    }

    @Override
    public OfflinePlayer getPlayer() {
        // Bukkit 契约：返回该分数对应的 OfflinePlayer；名字型 entry 走真实离线解析。
        final org.bukkit.Server server = org.bukkit.Bukkit.getServer();
        return server.getOfflinePlayer(entry);
    }

    @Override
    public String getEntry() {
        return entry;
    }

    @Override
    public Objective getObjective() {
        return objective;
    }

    @Override
    public int getScore() {
        // Bukkit 语义：未设置时返回 0（真实默认值，不是编造）
        return value;
    }

    @Override
    public void setScore(final int score) {
        requireWritable();
        this.value = score;
        this.scoreSet = true;
        ((McScoreboard) objective.getScoreboard()).onScoreSet(objective, entry, score, customName);
    }

    @Override
    public boolean isScoreSet() {
        return scoreSet;
    }

    @Override
    public Scoreboard getScoreboard() {
        return objective.getScoreboard();
    }

    @Override
    public void resetScore() {
        requireWritable();
        if (!scoreSet) {
            throw new IllegalStateException("Cannot reset a score that is not set");
        }
        scoreSet = false;
        triggerable = false;
        value = 0;
        ((McScoreboard) objective.getScoreboard()).onScoreReset(entry, objective.getName());
    }

    @Override
    public boolean isTriggerable() {
        objective.requireRegistered();
        return scoreSet && triggerable;
    }

    @Override
    public void setTriggerable(final boolean enabled) {
        if (!"trigger".equals(objective.getCriteria())) {
            throw new IllegalArgumentException("The criteria isn't 'trigger'");
        }
        requireWritable();
        if (!scoreSet) setScore(0);
        triggerable = enabled;
    }

    @Override
    public Component customName() {
        return customName;
    }

    @Override
    public void customName(final Component customName) {
        this.customName = customName;
        if (scoreSet) {
            // 自定义名是 0x6C 的组成部分：已设置的分数需要重发才能让客户端看到新名字。
            ((McScoreboard) objective.getScoreboard())
                    .onScoreSet(objective, entry, value, customName);
        }
    }

    @Override
    public io.papermc.paper.scoreboard.numbers.NumberFormat numberFormat() {
        throw new UnsupportedOperationException(
                "not implemented: Score.numberFormat（缺 scoreboard number-format 子系统："
                + "0x6C 的 Optional NumberFormat 字段未接线（当前恒发 empty））");
    }

    @Override
    public void numberFormat(final io.papermc.paper.scoreboard.numbers.NumberFormat format) {
        throw new UnsupportedOperationException(
                "not implemented: Score.numberFormat(format)（缺 scoreboard number-format "
                + "子系统：0x6C 的 Optional NumberFormat 字段未接线）");
    }

    /** objective 注销时由 {@link McObjective} 标记（之后写分数抛 IllegalStateException）。 */
    void markUnregistered() {
        unregistered = true;
    }

    private void requireWritable() {
        if (unregistered) {
            throw new IllegalStateException("Unregistered objective");
        }
        objective.requireRegistered();
        if (!objective.isModifiable()) {
            throw new IllegalStateException(
                    "Cannot modify a read-only criteria objective (criteria="
                    + objective.getCriteria() + ")");
        }
    }

    /** 诊断：玩家型 entry 是否对应在线玩家（自测用）。 */
    boolean isOnlinePlayerEntry() {
        final Player player = org.bukkit.Bukkit.getPlayer(entry);
        return player != null;
    }

    @Override
    public String toString() {
        return "McScore{entry=" + entry + ", objective=" + objective.getName()
                + ", value=" + value + ", set=" + scoreSet + "}";
    }
}
