package com.mcchajian.rt.scoreboard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.NameTagVisibility;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * {@link Team} 的<b>真实实现</b>：Java 侧状态 + 774 {@code 0x6B set_player_team} 真实下发。
 *
 * <h2>语义（对照 CraftTeam / vanilla {@code PlayerTeam}）</h2>
 * <ul>
 *   <li>任何参数（displayName/prefix/suffix/color/options/nametagVisibility/collisionRule）
 *       变更 → 立即下发 {@code teamUpsert(modify)}（vanilla 每个 setter 都会广播）。</li>
 *   <li>成员加入/离开 → {@code 0x6B method=join/leave} + 成员表（一次可发多个）。</li>
 *   <li>{@code unregister()} → {@code 0x6B method=remove}；之后多数方法抛
 *       {@link IllegalStateException}（"Unregistered team"）。</li>
 *   <li>{@code DEATH_MESSAGE_VISIBILITY}：vanilla 的 team 包<b>不含</b>该字段（只
 *       存于服务端状态），因此本地保存、不下发（不是漏发）。</li>
 *   <li>{@code audiences()} = 本队里<b>在线</b>的玩家（Team 是 ForwardingAudience）。</li>
 * </ul>
 *
 * <p><b>线程</b>：状态字段不加锁（Bukkit 契约：插件在 tick 线程操作）；{@code getEntries}
 * 返回快照。
 */
public final class McTeam implements Team {

    private final McScoreboard scoreboard;
    private final String name;
    /** entry 集合（插入序稳定，便于诊断/快照）。 */
    private final Set<String> entries = new LinkedHashSet<>();

    private Component displayName = Component.empty();
    private Component prefix = Component.empty();
    private Component suffix = Component.empty();
    private NamedTextColor color;
    private boolean allowFriendlyFire = true;
    private boolean canSeeFriendlyInvisibles = true;
    private NameTagVisibility nameTagVisibility = NameTagVisibility.ALWAYS;
    /** vanilla Team 包的 collisionRule（Bukkit 侧通过 Team.Option 暴露）。 */
    private OptionStatus collisionRule = OptionStatus.ALWAYS;
    /** DEATH_MESSAGE_VISIBILITY 只存服务端状态（包体没有该字段）。 */
    private OptionStatus deathMessageVisibility = OptionStatus.ALWAYS;
    private boolean registered = true;

    McTeam(final McScoreboard scoreboard, final String name) {
        this.scoreboard = scoreboard;
        this.name = name;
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
        if (displayName == null) {
            throw new IllegalArgumentException("Display name cannot be null");
        }
        this.displayName = displayName;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public Component prefix() {
        return prefix;
    }

    @Override
    public void prefix(final Component prefix) {
        requireRegistered();
        if (prefix == null) {
            throw new IllegalArgumentException("Prefix cannot be null");
        }
        this.prefix = prefix;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public Component suffix() {
        return suffix;
    }

    @Override
    public void suffix(final Component suffix) {
        requireRegistered();
        if (suffix == null) {
            throw new IllegalArgumentException("Suffix cannot be null");
        }
        this.suffix = suffix;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public boolean hasColor() {
        return color != null;
    }

    @Override
    public TextColor color() {
        return color;
    }

    @Override
    public void color(final NamedTextColor color) {
        requireRegistered();
        this.color = color;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public String getDisplayName() {
        return McScoreboard.legacyOf(displayName);
    }

    @Override
    public void setDisplayName(final String displayName) {
        displayName(TeamParameters.legacy(displayName));
    }

    @Override
    public String getPrefix() {
        return McScoreboard.legacyOf(prefix);
    }

    @Override
    public void setPrefix(final String prefix) {
        prefix(TeamParameters.legacy(prefix));
    }

    @Override
    public String getSuffix() {
        return McScoreboard.legacyOf(suffix);
    }

    @Override
    public void setSuffix(final String suffix) {
        suffix(TeamParameters.legacy(suffix));
    }

    @Override
    public ChatColor getColor() {
        if (color == null) {
            return ChatColor.RESET;
        }
        final String name = net.kyori.adventure.text.format.NamedTextColor.NAMES.key(color);
        if (name == null) {
            throw new IllegalStateException("Team doesn't have a NamedTextColor");
        }
        return ChatColor.valueOf(name.toUpperCase(java.util.Locale.ROOT));
    }

    @Override
    public void setColor(final ChatColor color) {
        requireRegistered();
        if (color == null) {
            throw new IllegalArgumentException("Color cannot be null");
        }
        if (!color.isColor()) {
            throw new IllegalArgumentException(
                    "Color must be a color not a format (" + color + ")");
        }
        this.color = McScoreboard.namedColor(color);
        scoreboard.onTeamChanged(this);
    }

    // ==================================================================
    // 规则 / 选项
    // ==================================================================

    @Override
    public boolean allowFriendlyFire() {
        return allowFriendlyFire;
    }

    @Override
    public void setAllowFriendlyFire(final boolean allowFriendlyFire) {
        requireRegistered();
        this.allowFriendlyFire = allowFriendlyFire;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public boolean canSeeFriendlyInvisibles() {
        return canSeeFriendlyInvisibles;
    }

    @Override
    public void setCanSeeFriendlyInvisibles(final boolean canSeeFriendlyInvisibles) {
        requireRegistered();
        this.canSeeFriendlyInvisibles = canSeeFriendlyInvisibles;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public NameTagVisibility getNameTagVisibility() {
        return nameTagVisibility;
    }

    @Override
    public void setNameTagVisibility(final NameTagVisibility visibility) {
        requireRegistered();
        if (visibility == null) {
            throw new IllegalArgumentException("NameTagVisibility cannot be null");
        }
        this.nameTagVisibility = visibility;
        scoreboard.onTeamChanged(this);
    }

    @Override
    public OptionStatus getOption(final Option option) {
        if (option == null) {
            throw new IllegalArgumentException("Option cannot be null");
        }
        switch (option) {
            case NAME_TAG_VISIBILITY:
                return optionStatusOf(nameTagVisibility);
            case COLLISION_RULE:
                return collisionRule;
            case DEATH_MESSAGE_VISIBILITY:
                return deathMessageVisibility;
            default:
                throw new IllegalArgumentException("未知 Option " + option);
        }
    }

    @Override
    public void setOption(final Option option, final OptionStatus status) {
        requireRegistered();
        if (option == null) {
            throw new IllegalArgumentException("Option cannot be null");
        }
        if (status == null) {
            throw new IllegalArgumentException("OptionStatus cannot be null");
        }
        switch (option) {
            case NAME_TAG_VISIBILITY:
                nameTagVisibility = visibilityOf(status);
                break;
            case COLLISION_RULE:
                collisionRule = status;
                break;
            case DEATH_MESSAGE_VISIBILITY:
                // 包体没有该字段（vanilla 只存在服务端状态）→ 只更新本地状态，不发包。
                deathMessageVisibility = status;
                return;
            default:
                throw new IllegalArgumentException("未知 Option " + option);
        }
        scoreboard.onTeamChanged(this);
    }

    /** {@code NameTagVisibility} → {@code OptionStatus}（{@link #setOption} 的双向映射）。 */
    static OptionStatus optionStatusOf(final NameTagVisibility visibility) {
        if (visibility == null) {
            return OptionStatus.ALWAYS;
        }
        switch (visibility) {
            case ALWAYS:
                return OptionStatus.ALWAYS;
            case NEVER:
                return OptionStatus.NEVER;
            case HIDE_FOR_OTHER_TEAMS:
                return OptionStatus.FOR_OTHER_TEAMS;
            case HIDE_FOR_OWN_TEAM:
                return OptionStatus.FOR_OWN_TEAM;
            default:
                throw new IllegalArgumentException("未知 NameTagVisibility " + visibility);
        }
    }

    /** {@code OptionStatus} → {@code NameTagVisibility}。 */
    static NameTagVisibility visibilityOf(final OptionStatus status) {
        if (status == null) {
            return NameTagVisibility.ALWAYS;
        }
        switch (status) {
            case ALWAYS:
                return NameTagVisibility.ALWAYS;
            case NEVER:
                return NameTagVisibility.NEVER;
            case FOR_OTHER_TEAMS:
                return NameTagVisibility.HIDE_FOR_OTHER_TEAMS;
            case FOR_OWN_TEAM:
                return NameTagVisibility.HIDE_FOR_OWN_TEAM;
            default:
                throw new IllegalArgumentException("未知 OptionStatus " + status);
        }
    }

    // ==================================================================
    // 成员
    // ==================================================================

    @Override
    public Set<String> getEntries() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(entries));
    }

    @Override
    public int getSize() {
        return entries.size();
    }

    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }

    @Override
    public void addPlayer(final OfflinePlayer player) {
        requireRegistered();
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        addEntry(entry);
    }

    @Override
    public void addEntry(final String entry) {
        requireRegistered();
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        if (entries.add(entry)) {
            scoreboard.onTeamEntriesChanged(this, true, Collections.singleton(entry));
        }
    }

    @Override
    public void addEntries(final Collection<String> entries) {
        requireRegistered();
        if (entries == null) {
            throw new IllegalArgumentException("Entries cannot be null");
        }
        final Set<String> added = new LinkedHashSet<>();
        for (final String entry : entries) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            if (this.entries.add(entry)) {
                added.add(entry);
            }
        }
        scoreboard.onTeamEntriesChanged(this, true, added);
    }

    @Override
    public void addEntries(final String[] entries) {
        if (entries == null) {
            throw new IllegalArgumentException("Entries cannot be null");
        }
        addEntries(java.util.Arrays.asList(entries));
    }

    @Override
    public void addEntity(final Entity entity) {
        addEntry(McScoreboard.entityEntry(entity));
    }

    @Override
    public void addEntities(final Collection<Entity> entities) {
        if (entities == null) {
            throw new IllegalArgumentException("Entities cannot be null");
        }
        final Set<String> mapped = new LinkedHashSet<>();
        for (final Entity entity : entities) {
            mapped.add(McScoreboard.entityEntry(entity));
        }
        addEntries(mapped);
    }

    @Override
    public void addEntities(final Entity[] entities) {
        if (entities == null) {
            throw new IllegalArgumentException("Entities cannot be null");
        }
        addEntities(java.util.Arrays.asList(entities));
    }

    @Override
    public boolean removePlayer(final OfflinePlayer player) {
        requireRegistered();
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        return removeEntry(entry);
    }

    @Override
    public boolean removeEntry(final String entry) {
        requireRegistered();
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        if (!entries.remove(entry)) {
            return false;
        }
        scoreboard.onTeamEntriesChanged(this, false, Collections.singleton(entry));
        return true;
    }

    @Override
    public boolean removeEntries(final Collection<String> entries) {
        requireRegistered();
        if (entries == null) {
            throw new IllegalArgumentException("Entries cannot be null");
        }
        final Set<String> removed = new LinkedHashSet<>();
        for (final String entry : entries) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            if (this.entries.remove(entry)) {
                removed.add(entry);
            }
        }
        scoreboard.onTeamEntriesChanged(this, false, removed);
        return !removed.isEmpty();
    }

    @Override
    public boolean removeEntries(final String[] entries) {
        if (entries == null) {
            throw new IllegalArgumentException("Entries cannot be null");
        }
        return removeEntries(java.util.Arrays.asList(entries));
    }

    @Override
    public boolean removeEntity(final Entity entity) {
        return removeEntry(McScoreboard.entityEntry(entity));
    }

    @Override
    public boolean removeEntities(final Collection<Entity> entities) {
        if (entities == null) {
            throw new IllegalArgumentException("Entities cannot be null");
        }
        final Set<String> mapped = new LinkedHashSet<>();
        for (final Entity entity : entities) {
            mapped.add(McScoreboard.entityEntry(entity));
        }
        return removeEntries(mapped);
    }

    @Override
    public boolean removeEntities(final Entity[] entities) {
        if (entities == null) {
            throw new IllegalArgumentException("Entities cannot be null");
        }
        return removeEntities(java.util.Arrays.asList(entities));
    }

    @Override
    public boolean hasPlayer(final OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        final String entry = player.getName();
        if (entry == null) {
            throw new IllegalArgumentException("OfflinePlayer must have a name");
        }
        return hasEntry(entry);
    }

    @Override
    public boolean hasEntry(final String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        return entries.contains(entry);
    }

    @Override
    public boolean hasEntity(final Entity entity) {
        return hasEntry(McScoreboard.entityEntry(entity));
    }

    /** 队内玩家（Bukkit {@code Team#getPlayers()}：entry 能解析成玩家的那些）。 */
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
        for (final String entry : entries) {
            final Player online = server.getPlayer(entry);
            if (online != null) {
                out.add(online);
                continue;
            }
            final OfflinePlayer cached = server.getOfflinePlayerIfCached(entry);
            if (cached != null) {
                out.add(cached);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    // ==================================================================
    // ForwardingAudience（Team 是受众：队内在线玩家）
    // ==================================================================

    @Override
    public Iterable<? extends Audience> audiences() {
        final List<Audience> out = new ArrayList<>();
        final org.bukkit.Server server;
        try {
            server = org.bukkit.Bukkit.getServer();
        } catch (final IllegalStateException noServer) {
            return Collections.emptyList();
        }
        if (server == null) {
            return Collections.emptyList();
        }
        for (final String entry : entries) {
            final Player online = server.getPlayer(entry);
            if (online != null) {
                out.add(online);
            }
        }
        return out;
    }

    // ==================================================================
    // 生命周期 / 线缆快照
    // ==================================================================

    @Override
    public void unregister() {
        if (!registered) {
            throw new IllegalStateException("Unregistered team");
        }
        registered = false;
        entries.clear();
        scoreboard.onTeamUnregistered(this);
    }

    void requireRegistered() {
        if (!registered) {
            throw new IllegalStateException("Unregistered team");
        }
    }

    /** 当前参数快照（{@code 0x6B} 的 Parameters 段）。 */
    TeamParameters parameters() {
        return new TeamParameters(displayName, prefix, suffix, allowFriendlyFire,
                canSeeFriendlyInvisibles, nameTagVisibility, collisionRule, getColorOrNull());
    }

    /** 颜色（{@code null} = 未设置 → 线缆用 RESET）。 */
    private ChatColor getColorOrNull() {
        if (color == null) {
            return null;
        }
        final String key = net.kyori.adventure.text.format.NamedTextColor.NAMES.key(color);
        if (key == null) {
            throw new IllegalStateException("Team doesn't have a NamedTextColor");
        }
        return ChatColor.valueOf(key.toUpperCase(java.util.Locale.ROOT));
    }

    /** 遍历器（诊断用：成员名迭代）。 */
    Iterator<String> entryIterator() {
        return entries.iterator();
    }

    @Override
    public String toString() {
        return "McTeam{name=" + name + ", entries=" + entries.size()
                + ", color=" + color + ", allowFriendlyFire=" + allowFriendlyFire + "}";
    }
}
