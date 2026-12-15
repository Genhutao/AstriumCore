package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /whitelist <on|off|list|add <player>|remove <player>|reload>} —— 真实白名单管理。
 *
 * <p>数据源（全部为运行时真实状态，与 C++ 登录拦截同一快照）：
 * <ul>
 *   <li>{@code add}/{@code remove}/{@code list}：{@link PlayerBans}（读写
 *       {@code whitelist.json}，落盘成功后才发布）；</li>
 *   <li>{@code on}/{@code off}：{@link Server#hasWhitelist()} / {@link Server#setWhitelist}
 *       （进程内覆盖 + 同步 native 登录拦截快照）；写完回读 native 开关确认真的生效；</li>
 *   <li>{@code reload}：{@link Server#reloadWhitelist()}（重新读 whitelist.json + 重载 native
 *       快照）。</li>
 * </ul>
 *
 * <p>诚实边界：{@code on/off} 不写回 server.properties（与 {@code McServer.setWhitelist}
 * 既有契约一致），重启后恢复文件配置。
 *
 * <p>权限：{@code minecraft.command.whitelist}（默认 OP；vanilla 权限等级 3）。
 */
public final class WhitelistCommand implements BuiltinCommand {

    private static final List<String> ACTIONS =
            List.of("on", "off", "list", "add", "remove", "reload");

    @Override
    public String name() {
        return "whitelist";
    }

    @Override
    public String permission() {
        return "minecraft.command.whitelist";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/whitelist <on|off|list|add <player>|remove <player>|reload>";
    }

    @Override
    public String description() {
        return "管理真实白名单（on/off/list/add/remove/reload）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ENGLISH);
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        switch (action) {
            case "on":
            case "off":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                return toggle(sender, server, "on".equals(action));
            case "list":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                return list(sender);
            case "add":
                if (args.length < 2) {
                    return CommandSupport.usage(sender, this);
                }
                return add(sender, args);
            case "remove":
                if (args.length < 2) {
                    return CommandSupport.usage(sender, this);
                }
                return remove(sender, args);
            case "reload":
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                if (!AdminSupport.ensurePlayerData(sender, "Whitelist data source")) {
                    return false;
                }
                try {
                    server.reloadWhitelist();
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Whitelist reload failed: "
                            + ex.getMessage());
                }
                CommandSupport.send(sender, "Reloaded the whitelist");
                return true;
            default:
                return CommandSupport.error(sender, "Unknown whitelist action: " + args[0]
                        + " (expected on|off|list|add|remove|reload)");
        }
    }

    private static boolean toggle(final CommandSender sender, final Server server,
                                  final boolean enable) {
        if (!AdminSupport.ensurePlayerData(sender, "Whitelist data source")) {
            return false;
        }
        final boolean before;
        try {
            before = server.hasWhitelist();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Whitelist data source unavailable: "
                    + ex.getMessage());
        }
        if (before == enable) {
            return CommandSupport.error(sender,
                    "Whitelist is already turned " + (enable ? "on" : "off"));
        }
        try {
            server.setWhitelist(enable);
            if (PlayerBans.whiteListEnabled() != enable) {
                return CommandSupport.error(sender, "Whitelist switch was not applied to the "
                        + "login gate: " + PlayerBans.lastError());
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Whitelist switch failed: " + ex.getMessage());
        }
        CommandSupport.send(sender, "Whitelist is now turned " + (enable ? "on" : "off"));
        return true;
    }

    private static boolean list(final CommandSender sender) {
        if (!AdminSupport.ensurePlayerData(sender, "Whitelist data source")) {
            return false;
        }
        final List<String> names = new ArrayList<>();
        try {
            for (final String[] entry : PlayerBans.whitelistEntries()) {
                final String name = entry.length > 1 ? entry[1] : "";
                names.add((name == null || name.isEmpty()) ? entry[0] : name);
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not read whitelist: " + ex.getMessage());
        }
        if (names.isEmpty()) {
            CommandSupport.send(sender, "There are no whitelisted players");
            return true;
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        CommandSupport.send(sender, "There are " + names.size() + " whitelisted player(s): "
                + String.join(", ", names));
        return true;
    }

    private static boolean add(final CommandSender sender, final String[] args) {
        if (!AdminSupport.ensurePlayerData(sender, "Whitelist data source")) {
            return false;
        }
        int added = 0;
        int already = 0;
        for (int i = 1; i < args.length; i++) {
            final String nameToken = args[i];
            final OfflinePlayer player = AdminSupport.resolvePlayer(sender, nameToken);
            if (player == null || player.getName() == null || player.getName().isEmpty()) {
                CommandSupport.send(sender, "Player not found: " + nameToken);
                continue;
            }
            final String name = player.getName();
            final UUID uuid = player.getUniqueId();
            try {
                if (PlayerBans.isWhitelisted(uuid, name)) {
                    already++;
                    continue;
                }
                PlayerBans.setWhitelisted(uuid, name, true);
            } catch (RuntimeException ex) {
                return CommandSupport.error(sender, "Could not add " + name + " to the whitelist: "
                        + ex.getMessage());
            }
            added++;
            CommandSupport.send(sender, "Added " + name + " to the whitelist");
        }
        if (added == 0) {
            if (already > 0) {
                return CommandSupport.error(sender, "Player is already whitelisted");
            }
            return CommandSupport.error(sender, "Player not found: " + args[1]);
        }
        return true;
    }

    private static boolean remove(final CommandSender sender, final String[] args) {
        if (!AdminSupport.ensurePlayerData(sender, "Whitelist data source")) {
            return false;
        }
        final List<String[]> entries;
        try {
            entries = PlayerBans.whitelistEntries();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not read whitelist: " + ex.getMessage());
        }
        int removed = 0;
        int notListed = 0;
        for (int i = 1; i < args.length; i++) {
            final String nameToken = args[i];
            String[] match = null;
            for (final String[] entry : entries) {
                final String entryName = entry.length > 1 ? entry[1] : "";
                if (entryName != null && entryName.equalsIgnoreCase(nameToken)) {
                    match = entry;
                    break;
                }
            }
            if (match == null) {
                // 也允许按 UUID 移除
                final UUID id = PlayerBans.parseUuid(nameToken);
                if (id != null) {
                    for (final String[] entry : entries) {
                        if (AdminSupport.canonicalUuid(id).equals(
                                AdminSupport.canonicalUuid(PlayerBans.parseUuid(entry[0])))) {
                            match = entry;
                            break;
                        }
                    }
                }
            }
            if (match == null) {
                notListed++;
                continue;
            }
            final UUID uuid = PlayerBans.parseUuid(match[0]);
            final String entryName = (match.length > 1 && match[1] != null && !match[1].isEmpty())
                    ? match[1] : nameToken;
            if (uuid == null) {
                return CommandSupport.error(sender, "Whitelist entry has invalid UUID: " + match[0]);
            }
            try {
                PlayerBans.setWhitelisted(uuid, entryName, false);
            } catch (RuntimeException ex) {
                return CommandSupport.error(sender, "Could not remove " + entryName
                        + " from the whitelist: " + ex.getMessage());
            }
            removed++;
            CommandSupport.send(sender, "Removed " + entryName + " from the whitelist");
        }
        if (removed == 0) {
            if (notListed > 0) {
                return CommandSupport.error(sender, "Player is not whitelisted");
            }
            return CommandSupport.error(sender, "Player not found: " + args[1]);
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return ACTIONS;
        }
        if (args.length == 2) {
            final String action = (args[0] == null) ? "" : args[0].toLowerCase(Locale.ENGLISH);
            if ("add".equals(action)) {
                return CommandSupport.tabPlayers(sender);
            }
            if ("remove".equals(action)) {
                final List<String> names = new ArrayList<>();
                try {
                    for (final String[] entry : PlayerBans.whitelistEntries()) {
                        if (entry.length > 1 && entry[1] != null && !entry[1].isEmpty()) {
                            names.add(entry[1]);
                        }
                    }
                } catch (RuntimeException unavailable) {
                    return List.of();
                }
                names.sort(String.CASE_INSENSITIVE_ORDER);
                return names;
            }
        }
        return List.of();
    }
}
