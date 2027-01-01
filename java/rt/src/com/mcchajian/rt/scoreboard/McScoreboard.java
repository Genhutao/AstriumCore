package com.mcchajian.rt.scoreboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.RenderType;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * {@link Scoreboard} 的<b>真实实现</b>：Java 侧状态 + 774 计分板包真实下发。
 *
 * <h2>语义对齐（CraftScoreboard / vanilla Scoreboard 反汇编）</h2>
 * <ul>
 *   <li>{@code registerNewObjective}：校验（null / 名字 &gt; 32767 字符 / 重名）抛
 *       {@link IllegalArgumentException}，错误文案与 CraftScoreboard 一致；
 *       成功后立即下发 {@code 0x68 set_objective(method=ADD)}。</li>
 *   <li>{@code registerNewTeam}：同样校验（文案一致），成功后下发
 *       {@code 0x6B set_player_team(method=ADD)}（含参数 + 空成员表）。</li>
 *   <li>显示槽：{@code setDisplaySlot} → {@code 0x60 set_display_objective}；
 *       {@code clearSlot} 用空 objective 名（vanilla 的 null → {@code ""}）。</li>
 *   <li>分数：{@code Score#setScore} → {@code 0x6C set_score}；{@code resetScore} →
 *       {@code 0x4D reset_score}；objective 注销后这些操作抛
 *       {@link IllegalStateException}（"Unregistered objective"）。</li>
 *   <li>分数只保存在 objective 上（vanilla 结构：一个 score = (objective, entry) →
 *       value），因此「同一 entry 被重置」= 各 objective 分别 reset。</li>
 * </ul>
 *
 * <h2>线程</h2>
 * 状态字段不加锁（Bukkit 量化板契约：插件在 tick 线程操作）；{@code getScores} 等
 * 读方法返回<b>快照</b>（调用方遍历时并发修改不会 CME）。发包本身可跨线程。
 *
 * <p>未知/无关数据（{@code numberFormat} 等 Paper 扩展）明确 UOE，见各方法。
 */
public final class McScoreboard implements Scoreboard {

    /** objective 名 → objective（插入序稳定）。 */
    private final Map<String, McObjective> objectives = new LinkedHashMap<>();
    /** team 名 → team。 */
    private final Map<String, McTeam> teams = new LinkedHashMap<>();
    // A scoreboard entry belongs to at most one team per board. Combat and
    // projectile candidate checks must not scan all teams for every target.
    private final Map<String, McTeam> entryTeams = new java.util.HashMap<>();
    /** 显示槽 → objective（null 槽值表示已清空）。 */
    private final Map<DisplaySlot, McObjective> displaySlots = new LinkedHashMap<>();

    // ==================================================================
    // 投递作用域（C2：每人计分板按连接定向，主计分板保持广播）
    // ==================================================================

    /** 未挂接任何玩家连接：{@code getNewScoreboard()} 的板在
     *  {@code Player#setScoreboard} 前不向任何客户端发包（Paper 语义）。 */
    private static final int TARGET_UNBOUND = -1;

    /** 广播：主计分板（{@code ServerScoreboard.broadcastAll} 语义）。 */
    private static final int TARGET_BROADCAST = 0;

    /** 是否主计分板（由 {@link McScoreboardManager} 置位；主板变更按 Server 级广播）。 */
    private volatile boolean mainScoreboard;

    /** 投递作用域：{@link #TARGET_UNBOUND} = 不发包；0 = 广播；>0 = 该连接 entityId。 */
    private volatile int clientTarget = TARGET_UNBOUND;

    public McScoreboard() {
    }

    /** 标记为主计分板（{@link McScoreboardManager} 创建主板时调用）：作用域固定广播。 */
    void markMainScoreboard() {
        this.mainScoreboard = true;
        this.clientTarget = TARGET_BROADCAST;
    }

    /**
     * 把本板挂接到 {@code Player#setScoreboard} 的玩家连接（C2）。
     *
     * <p>Paper 语义（{@code ServerScoreboard.broadcastAll} 按「玩家当前使用的板」过滤）：
     * 本板的后续变更只发给使用它的连接。{@code entityId > 0} → 只发该连接；
     * {@code entityId <= 0}（合成回退玩家，无真实连接）→ 保持广播。
     * 主计分板不能被收窄为某一连接，否则其它玩家就收不到主板更新。
     */
    public void attachToClient(final int entityId) {
        if (this.mainScoreboard) {
            return;
        }
        this.clientTarget = (entityId > 0) ? entityId : TARGET_BROADCAST;
    }

    /** 当前投递作用域（诊断/自测用）：-1 = 未挂接，0 = 广播，>0 = 定向连接。 */
    int clientTarget() {
        return this.clientTarget;
    }

    /**
     * 按本板作用域下发一个包（所有状态变更的唯一出口）。
     *
     * <p>未挂接玩家的新板不发包——与 Paper 一致：{@code getNewScoreboard()} 返回的
     * {@code ServerScoreboard} 在 {@code setPlayerBoard} 之前没有任何玩家使用它，
     * {@code ServerScoreboard.broadcastAll} 一个连接都不命中（javap 已证）。
     */
    private void send(final int packetId, final byte[] payload) {
        final int target = this.clientTarget;
        if (target == TARGET_UNBOUND) {
            return;
        }
        ScoreboardBridge.send(target, packetId, payload);
    }

    /** 显式目标下发（换板 retract/resend 用；0 = 广播，>0 = 定向连接）。 */
    private static void sendTo(final int target, final int packetId, final byte[] payload) {
        if (target == TARGET_UNBOUND) {
            return;
        }
        ScoreboardBridge.send(target, packetId, payload);
    }

    // ==================================================================
    // Objective
    // ==================================================================

    @Override
    public Objective registerNewObjective(final String name, final String criteria,
                                          final Component displayName,
                                          final RenderType renderType) {
        return registerNewObjective(name, Criteria.create(criteria), displayName, renderType);
    }

    @Override
    public Objective registerNewObjective(final String name, final String criteria,
                                          final String displayName, final RenderType renderType) {
        return registerNewObjective(name, Criteria.create(criteria),
                TeamParameters.legacy(displayName), renderType);
    }

    @Override
    public Objective registerNewObjective(final String name, final String criteria) {
        return registerNewObjective(name, criteria, Component.empty(), RenderType.INTEGER);
    }

    @Override
    public Objective registerNewObjective(final String name, final String criteria,
                                          final Component displayName) {
        return registerNewObjective(name, criteria, displayName, RenderType.INTEGER);
    }

    @Override
    public Objective registerNewObjective(final String name, final String criteria,
                                          final String displayName) {
        return registerNewObjective(name, criteria, displayName, RenderType.INTEGER);
    }

    @Override
    public Objective registerNewObjective(final String name, final Criteria criteria,
                                          final Component displayName) {
        return registerNewObjective(name, criteria, displayName, RenderType.INTEGER);
    }

    @Override
    public Objective registerNewObjective(final String name, final Criteria criteria,
                                          final Component displayName, final RenderType renderType) {
        if (name == null) {
            throw new IllegalArgumentException("Objective name cannot be null");
        }
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        if (renderType == null) {
            throw new IllegalArgumentException("RenderType cannot be null");
        }
        if (name.length() > ScoreboardWire.MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    "The name '" + name + "' is longer than the limit of "
                    + ScoreboardWire.MAX_STRING_CHARS + " characters (" + name.length() + ")");
        }
        if (objectives.containsKey(name)) {
            throw new IllegalArgumentException(
                    "An objective of name '" + name + "' already exists");
        }
        final McObjective objective = new McObjective(this, name, criteria,
                (displayName != null) ? displayName : Component.empty(), renderType);
        objectives.put(name, objective);
        // 774 客户端 ClientPacketListener#handleAddObjective 反汇编确认：method=0(ADD)
        // 命中已存在同名 objective 时 Scoreboard.addObjective 抛 IllegalArgumentException
        // → 客户端 Network Protocol Error 断开。计分板包在本运行时是全局广播（多玩家
        // 客户端视图是并集），换板/多玩家时客户端可能已残留同名 objective，所以 ADD 前
        // 先发 REMOVE（method=1，只写 name；对不存在的 objective 客户端静默跳过），
        // 让「注册 objective」对任意客户端状态幂等。REMOVE 后紧跟 ADD 同一 tick 生效。
        send(ScoreboardWire.PACKET_SET_OBJECTIVE,
                ScoreboardWire.objectiveRemove(name));
        send(ScoreboardWire.PACKET_SET_OBJECTIVE,
                ScoreboardWire.objective(name, ScoreboardWire.OBJECTIVE_ADD,
                        objective.displayName(), objective.renderTypeOrdinal()));
        return objective;
    }

    @Override
    public Objective getObjective(final String name) {
        return (name == null) ? null : objectives.get(name);
    }

    @Override
    public Objective getObjective(final DisplaySlot slot) {
        return (slot == null) ? null : displaySlots.get(slot);
    }

    @Override
    public Set<Objective> getObjectivesByCriteria(final String criteria) {
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        final Set<Objective> out = new LinkedHashSet<>();
        for (final McObjective objective : objectives.values()) {
            if (criteria.equals(objective.criteriaName())) {
                out.add(objective);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    @Override
    public Set<Objective> getObjectivesByCriteria(final Criteria criteria) {
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        return getObjectivesByCriteria(criteria.getName());
    }

    @Override
    public Set<Objective> getObjectives() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(objectives.values()));
    }

    // ---- 内部：objective 生命周期 / 显示槽 / 分数（供 McObjective/McScore 回调）----

    /** objective 注销（{@code 0x68 method=REMOVE} + 清槽 + 删分数）。 */
    void onObjectiveUnregistered(final McObjective objective) {
        objectives.remove(objective.getName());
        for (final Map.Entry<DisplaySlot, McObjective> entry : displaySlots.entrySet()) {
            if (entry.getValue() == objective) {
                entry.setValue(null);
            }
        }
        send(ScoreboardWire.PACKET_SET_OBJECTIVE,
                ScoreboardWire.objectiveRemove(objective.getName()));
    }

    /** 显示槽变更（{@code 0x60}）；{@code objective == null} = 清槽（空 objective 名）。 */
    void onDisplaySlotChanged(final DisplaySlot slot, final McObjective objective) {
        if (slot == null) {
            throw new IllegalArgumentException("slot cannot be null");
        }
        if (objective != null && !objectives.containsValue(objective)) {
            throw new IllegalStateException("Unregistered objective");
        }
        final McObjective previous = displaySlots.put(slot, objective);
        if (previous != null && previous != objective) {
            previous.notifySlotCleared(slot);
        }
        if (objective != null) {
            objective.notifySlotAssigned(slot);
        }
        send(ScoreboardWire.PACKET_SET_DISPLAY_OBJECTIVE,
                ScoreboardWire.displayObjective(slot.wireOrdinal(),
                        (objective == null) ? "" : objective.getName()));
    }

    /** objective 的 displayName / renderType 变更（{@code 0x68 method=CHANGE}）。 */
    void onObjectiveChanged(final McObjective objective) {
        send(ScoreboardWire.PACKET_SET_OBJECTIVE,
                ScoreboardWire.objective(objective.getName(), ScoreboardWire.OBJECTIVE_CHANGE,
                        objective.displayName(), objective.renderTypeOrdinal()));
    }

    /** 分数写入（{@code 0x6C}）。 */
    void onScoreSet(final McObjective objective, final String entry, final int value,
                    final Component customName) {
        send(ScoreboardWire.PACKET_SET_SCORE,
                ScoreboardWire.score(entry, objective.getName(), value, customName));
    }

    /** 分数清除（{@code 0x4D}）。 */
    void onScoreReset(final String entry, final String objectiveName) {
        send(ScoreboardWire.PACKET_RESET_SCORE,
                ScoreboardWire.resetScore(entry, objectiveName));
    }

    /** team 变更（{@code 0x6B}）。 */
    void onTeamChanged(final McTeam team) {
        send(ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                ScoreboardWire.teamUpsert(team.getName(), false, team.parameters()));
    }

    void onTeamCreated(final McTeam team) {
        // 客户端 handleSetPlayerTeamPacket：同名 team 的 ADD 只打 WARN 并复用已有 team
        // （不踢人），但旧成员表不会清空、参数可能被旧值覆盖。REMOVE → ADD 让建队对
        // 「客户端已残留同名 team」也幂等（客户端对未知 team 的 REMOVE 打一次 WARN 后跳过）。
        send(ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                ScoreboardWire.teamRemove(team.getName()));
        send(ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                ScoreboardWire.teamUpsert(team.getName(), true, team.parameters()));
    }

    void onTeamUnregistered(final McTeam team) {
        teams.remove(team.getName());
        team.entryIterator().forEachRemaining(entry -> entryTeams.remove(entry, team));
        send(ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                ScoreboardWire.teamRemove(team.getName()));
    }

    void onTeamEntriesChanged(final McTeam team, final boolean join,
                              final Set<String> entries) {
        if (entries.isEmpty()) {
            return;
        }
        if (join) {
            Map<McTeam, Set<String>> moved = null;
            for (final String entry : entries) {
                final McTeam old = entryTeams.put(entry, team);
                if (old == null || old == team) continue;
                if (entries.size() == 1) {
                    old.removeEntry(entry);
                } else {
                    if (moved == null) moved = new LinkedHashMap<>();
                    moved.computeIfAbsent(old, ignored -> new LinkedHashSet<>()).add(entry);
                }
            }
            // Send one leave per previous team, then one join. The previous
            // team's callback only removes mappings still owned by that team.
            if (moved != null) moved.forEach((old, names) -> old.removeEntries(names));
        } else {
            for (final String entry : entries) entryTeams.remove(entry, team);
        }
        send(ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                ScoreboardWire.teamEntries(team.getName(), join, entries));
    }

    // ==================================================================
    // Score
    // ==================================================================

    @Override
    public Set<Score> getScores(final OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        return getScores(entry);
    }

    @Override
    public Set<Score> getScores(final String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        final Set<Score> out = new LinkedHashSet<>();
        for (final McObjective objective : objectives.values()) {
            final McScore score = objective.scoreOrNull(entry);
            if (score != null && score.isScoreSet()) {
                out.add(score);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    @Override
    public void resetScores(final OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        resetScores(entry);
    }

    @Override
    public void resetScores(final String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        for (final McObjective objective : new ArrayList<>(objectives.values())) {
            final McScore score = objective.scoreOrNull(entry);
            if (score != null && score.isScoreSet()) {
                score.resetScore();
            }
        }
    }

    @Override
    public Set<Score> getScoresFor(final Entity entity) {
        return getScores(entityEntry(entity));
    }

    @Override
    public void resetScoresFor(final Entity entity) {
        resetScores(entityEntry(entity));
    }

    // ==================================================================
    // Team
    // ==================================================================

    @Override
    public Team registerNewTeam(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("Team name cannot be null");
        }
        if (name.length() > ScoreboardWire.MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    "Team name '" + name + "' is longer than the limit of "
                    + ScoreboardWire.MAX_STRING_CHARS + " characters (" + name.length() + ")");
        }
        if (teams.containsKey(name)) {
            throw new IllegalArgumentException("Team name '" + name + "' is already in use");
        }
        final McTeam team = new McTeam(this, name);
        teams.put(name, team);
        onTeamCreated(team);
        return team;
    }

    @Override
    public Team getTeam(final String name) {
        return (name == null) ? null : teams.get(name);
    }

    @Override
    public Set<Team> getTeams() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(teams.values()));
    }

    @Override
    public Team getPlayerTeam(final OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        return getEntryTeam(entry);
    }

    @Override
    public Team getEntryTeam(final String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        return entryTeams.get(entry);
    }

    @Override
    public Team getEntityTeam(final Entity entity) {
        return getEntryTeam(entityEntry(entity));
    }

    /** Wildcard command holders exclude team-only members and queried but unset scores. */
    public Set<String> scoredEntries() {
        final Set<String> out = new LinkedHashSet<>();
        for (final McObjective objective : objectives.values()) objective.addScoredEntries(out);
        return out;
    }

    @Override
    public Set<String> getEntries() {
        final Set<String> out = scoredEntries();
        for (final McTeam team : teams.values()) {
            out.addAll(team.getEntries());
        }
        return Collections.unmodifiableSet(out);
    }

    /**
     * 被计分板追踪的玩家（Bukkit {@code Scoreboard#getPlayers()} 语义）。
     *
     * <p>实现：{@link #getEntries()} 里每个 entry 经 {@code Server#getOfflinePlayer(name)}
     * 解析成真实 {@link OfflinePlayer}（L-P1-04 已接 usercache / offline-UUID 派生）。
     * 若 Server 单例尚未注入（纯 Java 自测场景），明确返回空集合而不是编造玩家
     * （此时确实没有任何可解析的玩家数据源）。非玩家 entry（如实体 UUID 字符串）不参与。
     */
    @Override
    public Set<OfflinePlayer> getPlayers() {
        final Set<OfflinePlayer> out = new LinkedHashSet<>();
        final org.bukkit.Server server;
        try {
            server = org.bukkit.Bukkit.getServer();
        } catch (final IllegalStateException noServer) {
            return Collections.emptySet();
        }
        if (server == null) {
            return Collections.emptySet();
        }
        for (final String entry : getEntries()) {
            final OfflinePlayer player = server.getOfflinePlayerIfCached(entry);
            if (player != null) {
                out.add(player);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    @Override
    public void clearSlot(final DisplaySlot slot) {
        if (slot == null) {
            return; // Bukkit 语义：null 槽静默忽略
        }
        if (!displaySlots.containsKey(slot) || displaySlots.get(slot) == null) {
            return;
        }
        onDisplaySlotChanged(slot, null);
    }

    // ==================================================================
    // 客户端状态重同步 / 撤回（Player#setScoreboard / 首次挂接用）
    // ==================================================================

    /**
     * 把本计分板「在客户端可见」的状态全部撤回（服务端 Java 状态不变）：
     * 显示槽清空 → {@code 0x68 set_objective(mode=1 REMOVE)} 全部 objective →
     * {@code 0x6B set_player_team(mode=1 REMOVE)} 全部 team。
     *
     * <p>用途：{@code Player#setScoreboard(newBoard)} 换板前对旧板调用。若不移除旧板
     * objective，新板注册同名 objective 时客户端会收到第二个 ADD 并抛
     * {@code IllegalArgumentException}（"An objective with the name '...' already
     * exists!"）→ 以 Network Protocol Error 断开（真实 1.21.11 客户端已复现）。
     *
     * <p>顺序按客户端 {@code ClientPacketListener} 反汇编：REMOVE 只读 name，客户端对
     * 不存在的 objective/team 静默跳过（REMOVE 不发后续 displayName/renderType/
     * numberFormat 字段）；objective REMOVE 会自动清掉指向它的显示槽，这里先显式清槽
     * 与 Paper 的 resync 顺序一致。
     */
    /**
     * 把本计分板「在客户端可见」的状态全部撤回（服务端 Java 状态不变）：
     * 显示槽清空 → {@code 0x68 set_objective(mode=1 REMOVE)} 全部 objective →
     * {@code 0x6B set_player_team(mode=1 REMOVE)} 全部 team。
     *
     * <p>C2：撤回只针对「换板这个玩家的连接」。原实现广播会把 Alice 的
     * objective/team 从 Bob 的客户端一起移除（双真实 774 客户端实测：BotB 也收到
     * REMOVE 包）。未挂接玩家的板（{@code TARGET_UNBOUND}）不发包（Paper 语义：
     * 没有任何连接使用它）。
     */
    public void retractFromClient() {
        retractFromClient(this.clientTarget, null);
    }

    /** 差分撤回（按本板当前投递作用域；未挂接玩家的板不发包）。 */
    public void retractFromClient(final McScoreboard next) {
        retractFromClient(this.clientTarget, next);
    }

    /**
     * 定向差分撤回：{@code next} 中仍存在的 objective/team（以及仍将被占用的显示槽）
     * 不撤，交给 {@link #resendToClient(int)} 的「REMOVE → ADD」覆盖（结果等价，但少发
     * REMOVE 包，且避免对客户端「未知 team」发多余 REMOVE 触发无谓 WARN）。
     *
     * @param target 只发给 {@code PlaySlot::entity_id == target} 的连接；0 = 广播
     *               （合成回退玩家/自测用）
     * @param next   换板后的新板；{@code null} = 全量撤回（不带差分）
     */
    public void retractFromClient(final int target, final McScoreboard next) {
        if (target == TARGET_UNBOUND) {
            return;
        }
        for (final Map.Entry<DisplaySlot, McObjective> entry : displaySlots.entrySet()) {
            if (entry.getValue() == null || !entry.getValue().isRegistered()) {
                continue;
            }
            if (next != null && next.displaySlots.get(entry.getKey()) != null) {
                continue; // 新板会占用同一槽 → resend 会先清槽再 SET
            }
            sendTo(target, ScoreboardWire.PACKET_SET_DISPLAY_OBJECTIVE,
                    ScoreboardWire.displayObjective(entry.getKey().wireOrdinal(), null));
        }
        for (final McObjective objective : new ArrayList<>(objectives.values())) {
            if (!objective.isRegistered()) {
                continue;
            }
            if (next != null && next.objectives.containsKey(objective.getName())) {
                continue; // 同名 objective 由 resend 的 REMOVE → ADD 重建
            }
            // 客户端 removeObjective 会连同它的分数一起移除，无需逐条 reset_score。
            sendTo(target, ScoreboardWire.PACKET_SET_OBJECTIVE,
                    ScoreboardWire.objectiveRemove(objective.getName()));
        }
        for (final McTeam team : new ArrayList<>(teams.values())) {
            if (next != null && next.teams.containsKey(team.getName())) {
                continue; // 同名 team 由 resend 的 REMOVE → ADD 重建
            }
            sendTo(target, ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                    ScoreboardWire.teamRemove(team.getName()));
        }
    }

    /**
     * 把本计分板的完整状态重新下发一遍（对任意客户端状态幂等）：
     * 清显示槽 → 每个 objective REMOVE+ADD → scores(SET) → display slots(SET) →
     * 每个 team REMOVE+ADD+成员 join。
     *
     * <p>C2：{@code Player#setScoreboard} 路径必须按该玩家连接定向下发（Paper 的
     * {@code CraftScoreboardManager.setPlayerBoard} 逐条 {@code ServerPlayer.connection.send}）。
     * 无参重载按本板作用域：主计分板 = 广播（Server 级语义），未挂接玩家的板 = 不发包。
     *
     * <p><b>为什么是 REMOVE→ADD 而不是只 ADD</b>：774 客户端
     * {@code handleAddObjective} 对已存在同名 objective 的 ADD 直接抛异常断线
     * （真实 1.21.11 客户端实测）。重下发前客户端可能已残留同名 objective（同一客户端
     * 之前用过别的板），只 ADD 会重复；REMOVE 对不存在的对象是客户端 no-op，因此这个
     * 序列对「全新客户端」和「已残留状态客户端」两种状态都安全。
     */
    public void resendToClient() {
        resendToClient(this.clientTarget);
    }

    /**
     * 定向全量重下发：{@code target} = 该连接 {@code PlaySlot::entity_id}
     * （0 = 广播，仅主计分板/合成回退玩家）；{@code TARGET_UNBOUND} = 不发包。
     */
    public void resendToClient(final int target) {
        if (target == TARGET_UNBOUND) {
            return;
        }
        // 1) 显示槽先清空（避免槽指向即将被 REMOVE 的 objective；顺序同 Paper resync）。
        for (final Map.Entry<DisplaySlot, McObjective> entry : displaySlots.entrySet()) {
            if (entry.getValue() != null && entry.getValue().isRegistered()) {
                sendTo(target, ScoreboardWire.PACKET_SET_DISPLAY_OBJECTIVE,
                        ScoreboardWire.displayObjective(entry.getKey().wireOrdinal(), null));
            }
        }
        // 2) objective：REMOVE(mode=1，只写 name) → ADD(mode=0，完整字段)。
        for (final McObjective objective : new ArrayList<>(objectives.values())) {
            if (!objective.isRegistered()) {
                continue;
            }
            sendTo(target, ScoreboardWire.PACKET_SET_OBJECTIVE,
                    ScoreboardWire.objectiveRemove(objective.getName()));
            sendTo(target, ScoreboardWire.PACKET_SET_OBJECTIVE,
                    ScoreboardWire.objective(objective.getName(), ScoreboardWire.OBJECTIVE_ADD,
                            objective.displayName(), objective.renderTypeOrdinal()));
        }
        // 3) 分数：objective 重建后按最新值 SET（客户端 set_score 对已存在分数覆盖）。
        for (final McObjective objective : new ArrayList<>(objectives.values())) {
            if (!objective.isRegistered()) {
                continue;
            }
            for (final McScore score : objective.scoresSnapshot()) {
                if (score.isScoreSet()) {
                    sendTo(target, ScoreboardWire.PACKET_SET_SCORE,
                            ScoreboardWire.score(score.getEntry(), objective.getName(),
                                    score.getScore(), score.customName()));
                }
            }
        }
        // 4) 显示槽。
        for (final Map.Entry<DisplaySlot, McObjective> entry : displaySlots.entrySet()) {
            if (entry.getValue() != null && entry.getValue().isRegistered()) {
                sendTo(target, ScoreboardWire.PACKET_SET_DISPLAY_OBJECTIVE,
                        ScoreboardWire.displayObjective(entry.getKey().wireOrdinal(),
                                entry.getValue().getName()));
            }
        }
        // 5) teams：REMOVE → ADD（含参数）→ 逐个 join 成员（客户端按 join 建成员表）。
        for (final McTeam team : new ArrayList<>(teams.values())) {
            sendTo(target, ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                    ScoreboardWire.teamRemove(team.getName()));
            sendTo(target, ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                    ScoreboardWire.teamUpsert(team.getName(), true, team.parameters()));
            for (final String entry : team.getEntries()) {
                sendTo(target, ScoreboardWire.PACKET_SET_PLAYER_TEAM,
                        ScoreboardWire.teamEntries(team.getName(), true,
                                Collections.singleton(entry)));
            }
        }
    }

    /** 诊断：当前已占用的显示槽（自测用）。 */
    public Set<DisplaySlot> occupiedSlots() {
        final Set<DisplaySlot> out = new LinkedHashSet<>();
        for (final Map.Entry<DisplaySlot, McObjective> entry : displaySlots.entrySet()) {
            if (entry.getValue() != null) {
                out.add(entry.getKey());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    // ==================================================================
    // 内部工具
    // ==================================================================

    /** Bukkit {@code LegacyComponentSerializer} 的 § 码序列化（{@code getDisplayName()} 用）。 */
    static String legacyOf(final Component component) {
        return (component == null) ? ""
                : LegacyComponentSerializer.legacySection().serialize(component);
    }

    /** {@link ChatColor} → Adventure {@link net.kyori.adventure.text.format.NamedTextColor}。 */
    static net.kyori.adventure.text.format.NamedTextColor namedColor(final ChatColor color) {
        if (color == null || !color.isColor()) {
            return null;
        }
        return net.kyori.adventure.text.format.NamedTextColor.NAMES
                .value(color.name().toLowerCase(java.util.Locale.ROOT));
    }

    /** Bukkit {@code Entity} 的计分板 entry：玩家用名字，其它实体用 UUID 字符串（vanilla 语义）。 */
    static String entityEntry(final Entity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity cannot be null");
        }
        if (entity instanceof Player) {
            final String name = ((Player) entity).getName();
            if (name != null) {
                return name;
            }
        }
        return entity.getUniqueId().toString();
    }

    /** 诊断：objective 数（自测用）。 */
    public int objectiveCount() {
        return objectives.size();
    }

    /** 诊断：team 数（自测用）。 */
    public int teamCount() {
        return teams.size();
    }

    /** 诊断：已设置的分数的 objective+entry 对数量（自测用）。 */
    public int setScoreCount() {
        int count = 0;
        for (final McObjective objective : objectives.values()) {
            for (final McScore score : objective.scoresSnapshot()) {
                if (score.isScoreSet()) {
                    count++;
                }
            }
        }
        return count;
    }

    @Override
    public String toString() {
        return "McScoreboard{objectives=" + objectives.size() + ", teams=" + teams.size() + "}";
    }
}
