package com.mcchajian.rt.scoreboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.kyori.adventure.text.Component;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.RenderType;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * {@link Objective} 的<b>真实实现</b>。
 *
 * <h2>语义（对照 CraftObjective / vanilla {@code net.minecraft.world.scores.Objective}）</h2>
 * <ul>
 *   <li>{@code getCriteria()} = 准则名字符串；{@code getTrackedCriteria()} = {@link Criteria}。</li>
 *   <li>{@code isModifiable()} = {@code !criteria.isReadOnly()}（vanilla {@code ObjectiveCriteria}
 *       的 readOnly 标记；health/food/… 为只读）。</li>
 *   <li>{@code setDisplaySlot(slot)} 委托 {@link McScoreboard#onDisplaySlotChanged}（下发
 *       {@code 0x60}）；{@code setDisplaySlot(null)} 清掉本 objective 当前槽。</li>
 *   <li>{@code unregister()} 后再调用多数方法抛 {@link IllegalStateException}
 *       （"Unregistered objective"，与 CraftObjective 一致）。</li>
 *   <li>{@code getScore(entry)} 返回<b>未设置</b>的 {@link Score}（第一次 setScore 才发包，
 *       与 Bukkit 语义一致）；{@code getScores()} 是快照。</li>
 * </ul>
 *
 * <p><b>明确未实现（UOE，带原因）</b>：{@code numberFormat}（Paper 的数字格式子系统未接线）、
 * {@code willAutoUpdateDisplay}/{@code setAutoUpdateDisplay}（需 criteria→生命值/饥饿值的
 * tick 自动更新数据源，本运行时没有该接线；不返回"已启用"的假状态）。
 */
public final class McObjective implements Objective {

    private final McScoreboard scoreboard;
    private final String name;
    private final Criteria criteria;
    /** entry → score（插入序稳定）。 */
    private final Map<String, McScore> scores = new LinkedHashMap<>();
    private Component displayName;
    private RenderType renderType;
    private DisplaySlot displaySlot;
    private boolean registered = true;

    McObjective(final McScoreboard scoreboard, final String name, final Criteria criteria,
                final Component displayName, final RenderType renderType) {
        this.scoreboard = scoreboard;
        this.name = name;
        this.criteria = criteria;
        this.displayName = displayName;
        this.renderType = renderType;
    }

    // ==================================================================
    // 基本属性
    // ==================================================================

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Component displayName() {
        return displayName;
    }

    @Override
    public void displayName(final Component displayName) {
        requireRegistered();
        this.displayName = (displayName != null) ? displayName : Component.empty();
        scoreboard.onObjectiveChanged(this);
    }

    @Override
    public String getDisplayName() {
        return McScoreboard.legacyOf(displayName);
    }

    @Override
    public void setDisplayName(final String displayName) {
        requireRegistered();
        this.displayName = (displayName != null) ? TeamParameters.legacy(displayName) : Component.empty();
        scoreboard.onObjectiveChanged(this);
    }

    @Override
    public String getCriteria() {
        return criteria.getName();
    }

    /** 准则名（{@link org.bukkit.scoreboard.Scoreboard#getObjectivesByCriteria(String)} 用）。 */
    String criteriaName() {
        return criteria.getName();
    }

    @Override
    public Criteria getTrackedCriteria() {
        return criteria;
    }

    @Override
    public boolean isModifiable() {
        return !criteria.isReadOnly();
    }

    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }

    @Override
    public RenderType getRenderType() {
        return renderType;
    }

    @Override
    public void setRenderType(final RenderType renderType) {
        requireRegistered();
        if (renderType == null) {
            throw new IllegalArgumentException("RenderType cannot be null");
        }
        this.renderType = renderType;
        scoreboard.onObjectiveChanged(this);
    }

    // ==================================================================
    // 显示槽
    // ==================================================================

    @Override
    public void setDisplaySlot(final DisplaySlot slot) {
        requireRegistered();
        if (slot == null) {
            if (displaySlot != null) {
                scoreboard.clearSlot(displaySlot);
            }
            return;
        }
        scoreboard.onDisplaySlotChanged(slot, this);
    }

    @Override
    public DisplaySlot getDisplaySlot() {
        return displaySlot;
    }

    /** 由 {@link McScoreboard} 在槽变更时回调（保证双向状态一致）。 */
    void notifySlotAssigned(final DisplaySlot slot) {
        this.displaySlot = slot;
    }

    /** 由 {@link McScoreboard} 在别的 objective 抢占该槽时回调。 */
    void notifySlotCleared(final DisplaySlot slot) {
        if (displaySlot == slot) {
            displaySlot = null;
        }
    }

    // ==================================================================
    // 分数
    // ==================================================================

    @Override
    public Score getScore(final OfflinePlayer player) {
        requireRegistered();
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        return getScore(entry);
    }

    @Override
    public Score getScore(final String entry) {
        requireRegistered();
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        McScore score = scores.get(entry);
        if (score == null) {
            score = new McScore(this, entry);
            scores.put(entry, score);
        }
        return score;
    }

    @Override
    public Score getScoreFor(final Entity entity) {
        return getScore(McScoreboard.entityEntry(entity));
    }

    /** 已存在的 {@link Score}（不创建）；无 → {@code null}（内部/诊断用）。 */
    public McScore scoreOrNull(final String entry) {
        requireRegistered();
        return scores.get(entry);
    }

    void addScoredEntries(final Set<String> destination) {
        for (final McScore score : scores.values()) {
            if (score.isScoreSet()) destination.add(score.getEntry());
        }
    }

    /** 所有 {@link Score} 的快照（含未设置的）。 */
    List<McScore> scoresSnapshot() {
        return Collections.unmodifiableList(new ArrayList<>(scores.values()));
    }

    // ==================================================================
    // 生命周期
    // ==================================================================

    @Override
    public void unregister() {
        if (!registered) {
            throw new IllegalStateException("Unregistered objective");
        }
        unregisterInternal();
    }

    /** {@link #unregister()} 的幂等版本（{@link McScoreboard} 清理时用）。 */
    void unregisterInternal() {
        if (!registered) {
            return;
        }
        registered = false;
        for (final McScore score : scores.values()) {
            score.markUnregistered();
        }
        scores.clear();
        displaySlot = null;
        scoreboard.onObjectiveUnregistered(this);
    }

    /** objective 是否仍注册。 */
    boolean isRegistered() {
        return registered;
    }

    void requireRegistered() {
        if (!registered) {
            throw new IllegalStateException("Unregistered objective");
        }
    }

    /** RenderType 的线缆序数（vanilla {@code ObjectiveCriteria$RenderType}: INTEGER=0, HEARTS=1）。 */
    int renderTypeOrdinal() {
        switch (renderType) {
            case INTEGER:
                return 0;
            case HEARTS:
                return 1;
            default:
                throw new IllegalStateException("未知 RenderType " + renderType);
        }
    }

    /** 被 {@link McTeam} 加入 entry 时同步 score 的 entry 名（不创建 score，仅诊断语义）。 */
    Set<String> trackedEntries() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(scores.keySet()));
    }

    // ==================================================================
    // Paper 扩展（明确未实现 → UOE 带原因）
    // ==================================================================

    @Override
    public boolean willAutoUpdateDisplay() {
        throw new UnsupportedOperationException(
                "not implemented: Objective.willAutoUpdateDisplay（缺 criteria→实体数值 的 tick"
                + " 自动更新数据源：本运行时未把生命值/饥饿值/经验值的 tick 变化接到计分板；"
                + "不返回假的自动更新状态）");
    }

    @Override
    public void setAutoUpdateDisplay(final boolean autoUpdateDisplay) {
        throw new UnsupportedOperationException(
                "not implemented: Objective.setAutoUpdateDisplay（缺 criteria→实体数值 的 tick"
                + " 自动更新数据源：无法保证设定后真的自动刷新，故明确拒绝而非静默 no-op）");
    }

    @Override
    public io.papermc.paper.scoreboard.numbers.NumberFormat numberFormat() {
        throw new UnsupportedOperationException(
                "not implemented: Objective.numberFormat（缺 scoreboard number-format 子系统："
                + "0x68 的 Optional NumberFormat 字段未接线（当前恒发 empty）；不伪造格式）");
    }

    @Override
    public void numberFormat(final io.papermc.paper.scoreboard.numbers.NumberFormat format) {
        throw new UnsupportedOperationException(
                "not implemented: Objective.numberFormat(format)（缺 scoreboard number-format "
                + "子系统：0x68 的 Optional NumberFormat 字段未接线；不伪造格式）");
    }

    @Override
    public String toString() {
        return "McObjective{name=" + name + ", criteria=" + criteria.getName()
                + ", renderType=" + renderType + ", slot=" + displaySlot + "}";
    }
}
