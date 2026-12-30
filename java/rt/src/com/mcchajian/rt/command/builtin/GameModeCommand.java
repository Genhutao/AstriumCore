package com.mcchajian.rt.command.builtin;

import java.util.List;

import com.mcchajian.rt.command.CommandResults;

import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /gamemode <mode> [player]} —— 真实修改 {@link Player#setGameMode(GameMode)}
 * （{@code McPlayer} 的 Java 侧真实字段，读回用 {@link Player#getGameMode()}）。
 *
 * <p>参数：{@code survival|creative|adventure|spectator} 及其短名 {@code s|c|a|sp}、
 * 数字 {@code 0|1|2|3}（vanilla 字面量语义）。错误路径全部明确报错：
 * 未知模式、玩家不存在、控制台缺目标玩家。
 *
 * <p>权限：{@code minecraft.command.gamemode}（由适配器统一检查，默认 OP）。
 */
public final class GameModeCommand implements BuiltinCommand {

    /** vanilla 模式字面量（补全候选顺序）。 */
    private static final List<String> MODES =
            List.of("survival", "creative", "adventure", "spectator");

    @Override
    public String name() {
        return "gamemode";
    }

    @Override
    public String permission() {
        return "minecraft.command.gamemode";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/gamemode <mode> [player]";
    }

    @Override
    public String description() {
        return "设置玩家游戏模式";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final GameMode mode = parseMode(args[0]);
        if (mode == null) {
            return CommandSupport.error(sender, "Unknown gamemode: " + args[0]
                    + " (expected survival|creative|adventure|spectator)");
        }
        final Player self = CommandSupport.senderPlayer(sender);
        final List<Player> targets;
        if (args.length == 2) {
            try {
                targets = CommandSupport.playerTargets(sender, args[1]);
            } catch (IllegalArgumentException invalid) {
                return CommandSupport.error(sender, invalid.getMessage());
            }
            if (targets.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[1]);
        } else {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            targets = List.of(self);
        }
        int accepted = 0;
        Player first = null;
        for (Player target : targets) {
            if (target instanceof com.mcchajian.rt.bukkit.McPlayer live) {
                if (!live.setCommandGameMode(mode, sender)) continue;
            } else {
                target.setGameMode(mode);
                if (target.getGameMode() != mode) continue;
            }
            if (first == null) first = target;
            ++accepted;
        }
        if (accepted == 0) return CommandSupport.error(sender, "Game mode change cancelled");
        CommandResults.report(accepted);
        if (accepted > 1) {
            CommandSupport.send(sender, "Set game mode to " + displayName(mode) + " mode for "
                    + accepted + " players");
        } else if (CommandSupport.samePlayer(first, self)) {
            CommandSupport.send(sender, "Set own game mode to " + displayName(mode) + " mode");
        } else {
            CommandSupport.send(sender, "Set " + first.getName() + "'s game mode to "
                    + displayName(mode) + " mode");
        }
        return true;
    }

    /** vanilla 显示名（{@code gameMode.<name>} 的英文译名；enum name() 是全大写，不用于文案）。 */
    private static String displayName(final GameMode mode) {
        switch (mode) {
            case SURVIVAL:
                return "Survival";
            case CREATIVE:
                return "Creative";
            case ADVENTURE:
                return "Adventure";
            case SPECTATOR:
                return "Spectator";
            default:
                return mode.name();
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return MODES;
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }

    /**
     * 解析模式：名字 / 短名 / 数字。
     *
     * @return 模式；非法返回 null（调用方报 {@code Unknown gamemode}）
     */
    private static GameMode parseMode(final String raw) {
        final String value = CommandSupport.lower(raw);
        switch (value) {
            case "survival":
            case "s":
            case "0":
                return GameMode.SURVIVAL;
            case "creative":
            case "c":
            case "1":
                return GameMode.CREATIVE;
            case "adventure":
            case "a":
            case "2":
                return GameMode.ADVENTURE;
            case "spectator":
            case "sp":
            case "3":
                return GameMode.SPECTATOR;
            default:
                return null;
        }
    }
}
