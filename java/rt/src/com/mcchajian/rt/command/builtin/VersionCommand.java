package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;

/**
 * {@code /version} —— 输出真实服务器版本信息。
 *
 * <p>数据源（宿主在 JVM 创建前导出，缺失时明确报错，不编造版本号）：
 * <ul>
 *   <li>{@code MCCHAJIAN_MC_VERSION} → {@link Server#getMinecraftVersion()}
 *       （如 {@code 1.21.11}）；</li>
 *   <li>{@code MCCHAJIAN_API_VERSION} → {@link Server#getVersion()} /
 *       {@link Server#getBukkitVersion()}（如 {@code 1.21.11-R0.1-SNAPSHOT}）；</li>
 *   <li>网络协议：本运行时固定 774（1.21.11；{@code functional_probe.py PROTOCOL=774}
 *       与 native {@code kPlay*} 包 ID 均按 774 对齐），十六进制 {@code 0x306}。</li>
 * </ul>
 *
 * <p>权限：{@code bukkit.command.version}（默认 OP；仅 Bukkit 命名空间注册）。
 */
public final class VersionCommand implements BuiltinCommand {

    /** 本运行时服务的网络协议版本（1.21.11；见类注释）。 */
    private static final int PROTOCOL_VERSION = 774;

    @Override
    public String name() {
        return "version";
    }

    @Override
    public String permission() {
        return "bukkit.command.version";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/version";
    }

    @Override
    public String description() {
        return "输出服务器版本与协议信息（真实构建元数据）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        final String minecraft;
        final String api;
        try {
            minecraft = server.getMinecraftVersion();
            api = server.getVersion();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Server version unavailable: " + ex.getMessage());
        }
        CommandSupport.send(sender, "Server version info:");
        CommandSupport.send(sender, "name = " + minecraft);
        CommandSupport.send(sender, "protocol = " + PROTOCOL_VERSION + " (0x"
                + Integer.toHexString(PROTOCOL_VERSION) + ")");
        CommandSupport.send(sender, "bukkit = " + api);
        return true;
    }
}
