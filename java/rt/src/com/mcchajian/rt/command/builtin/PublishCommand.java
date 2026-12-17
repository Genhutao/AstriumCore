package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;

/**
 * {@code /publish [allowCommands <true|false>] [gamemode <mode>] [port <0..65535>]} —— 局域网发布命令
 * （原版 1.21.11 {@code PublishCommand} / 专用服语义对齐）。
 *
 * <p><b>原版专用服语义（jar 逐字节核对）</b>：
 * <ul>
 *   <li>1.21.11 语法为嵌套链：{@code publish} → {@code allowCommands <bool>} →
 *       {@code gamemode <mode>} → {@code port <0..65535>}（各层都可执行）；</li>
 *   <li>原版 {@code PublishCommand.publish} 先检查 {@code server.isPublished()}；专用服
 *       {@code DedicatedServer.isPublished()} 恒为 {@code true}（已监听端口），于是直接抛
 *       {@code commands.publish.alreadyPublished}：“Multiplayer game is already hosted on port %s”
 *       （端口 = 服务端实际监听端口）；只有非专用（单人集成服）才走 {@code publishServer(...)}
 *       开 LAN 端口，失败时报 “Unable to host local game”。</li>
 * </ul>
 *
 * <p><b>本运行时（专用服）行为</b>：不创建/重绑任何 LAN 监听（服务端已由宿主监听）；
 * {@code Server.getPort()} 可解析到真实监听端口时返回原版
 * {@code Multiplayer game is already hosted on port <port>}；无法获取端口（未启用监听且无配置）时
 * 诚实回退 {@code Unable to host local game}（等价于原版 {@code publishServer()} 返回 false）。
 * 参数语法/范围校验与枚举错误与原版一致；不伪造“发布成功/已托管端口”。
 *
 * <p>权限：{@code minecraft.command.publish}（默认 OP；vanilla 权限等级 4 = LEVEL_OWNERS）。
 */
public final class PublishCommand implements BuiltinCommand {

    private static final String[] GAMEMODES = {"survival", "creative", "adventure", "spectator"};

    @Override
    public String name() {
        return "publish";
    }

    @Override
    public String permission() {
        return "minecraft.command.publish";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/publish [allowCommands <true|false>] [gamemode <survival|creative|adventure|spectator>] [port <0..65535>]";
    }

    @Override
    public String description() {
        return "局域网发布（专用服语义：已托管端口 / 无法托管；不重绑监听）";
    }

    private static Boolean parseBool(final String token) {
        if ("true".equalsIgnoreCase(token)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(token)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static boolean validGamemode(final String token) {
        final String t = token.toLowerCase(Locale.ROOT);
        for (final String mode : GAMEMODES) {
            if (mode.equals(t)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null) {
            return CommandSupport.usage(sender, this);
        }
        // 嵌套链校验：0 / 2 / 4 / 6 个参数，位置关键字固定。
        if (args.length != 0 && args.length != 2 && args.length != 4 && args.length != 6) {
            return CommandSupport.usage(sender, this);
        }
        if (args.length >= 2) {
            if (!"allowcommands".equalsIgnoreCase(args[0])) {
                return CommandSupport.usage(sender, this);
            }
            if (parseBool(args[1]) == null) {
                return CommandSupport.error(sender, "Invalid allowCommands: " + args[1]
                        + " (expected true or false)");
            }
        }
        if (args.length >= 4) {
            if (!"gamemode".equalsIgnoreCase(args[2])) {
                return CommandSupport.usage(sender, this);
            }
            if (!validGamemode(args[3])) {
                return CommandSupport.error(sender, "Invalid gamemode: " + args[3]
                        + " (expected survival, creative, adventure, or spectator)");
            }
        }
        if (args.length >= 6) {
            if (!"port".equalsIgnoreCase(args[4])) {
                return CommandSupport.usage(sender, this);
            }
            final Integer port = CommandSupport.parseInt(args[5]);
            if (port == null || port.intValue() < 0 || port.intValue() > 65535) {
                return CommandSupport.error(sender, "Invalid port: " + args[5]
                        + " (expected 0..65535)");
            }
        }
        // 专用服 isPublished() == true：已由宿主监听端口 → 原版 alreadyPublished 文案。
        final Server server = CommandSupport.server(sender);
        if (server != null) {
            try {
                final int port = server.getPort();
                if (port >= 0 && port <= 65535) {
                    return CommandSupport.error(sender,
                            "Multiplayer game is already hosted on port " + port);
                }
            } catch (final RuntimeException unavailable) {
                // 未启用监听 / 未配置端口：走下方原版 publishServer()==false 的失败文案。
            }
        }
        return CommandSupport.error(sender, "Unable to host local game");
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of("allowCommands");
        }
        switch (args.length) {
            case 1:
                return List.of("allowCommands");
            case 2:
                return List.of("true", "false");
            case 3:
                return List.of("gamemode");
            case 4:
                return List.of(GAMEMODES);
            case 5:
                return List.of("port");
            default:
                return List.of("25565");
        }
    }
}
