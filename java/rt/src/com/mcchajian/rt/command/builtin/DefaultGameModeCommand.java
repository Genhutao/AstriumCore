package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;

/**
 * {@code /defaultgamemode <survival|creative|adventure|spectator>} —— 设置默认游戏模式。
 *
 * <p><b>真实路径</b>：{@link Server#setDefaultGameMode(GameMode)} →
 * {@code McServer.setDefaultGameMode} 写入进程内覆盖值，{@code getDefaultGameMode()}
 * 读回同一份（{@code McServer.defaultGameModeOverride}）。原版 {@code server.properties}
 * 的 gamemode 通过只读快照读取，本运行时没有写回 server.properties 的 API；
 * 因此这里明确告知：生效范围是<b>进程内默认游戏模式覆盖</b>，不改写配置文件，
 * 也尚未被 native Join Game 消费（不伪造"已持久化/新玩家已生效"）。
 *
 * <p>权限：{@code minecraft.command.defaultgamemode}（默认 OP）。
 */
public final class DefaultGameModeCommand implements BuiltinCommand {

    private static final List<String> MODES =
            List.of("survival", "creative", "adventure", "spectator");

    @Override
    public String name() {
        return "defaultgamemode";
    }

    @Override
    public String permission() {
        return "minecraft.command.defaultgamemode";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/defaultgamemode <survival|creative|adventure|spectator>";
    }

    @Override
    public String description() {
        return "设置默认游戏模式（进程内覆盖；不改写 server.properties）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length != 1) {
            return CommandSupport.usage(sender, this);
        }
        final GameMode mode = parseMode(args[0]);
        if (mode == null) {
            return CommandSupport.error(sender, "Unknown gamemode: " + args[0]
                    + " (expected survival|creative|adventure|spectator)");
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        try {
            server.setDefaultGameMode(mode);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set the default game mode: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Set the default game mode to " + displayName(mode)
                + " mode (in-process override; server.properties is not rewritten and"
                + " native Join Game does not apply it yet)");
        return true;
    }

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

    private static GameMode parseMode(final String raw) {
        switch (CommandSupport.lower(raw)) {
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

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args != null && args.length == 1) {
            return MODES;
        }
        return List.of();
    }
}
