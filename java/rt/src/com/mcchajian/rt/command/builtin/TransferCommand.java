package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /transfer <hostname> [port] <players>} —— 把在线玩家转移到另一台服务器
 * （真实发送 774 {@code ClientboundTransfer(0x7F)} 包：hostname Utf + port VarInt，随后断开当前连接）。
 *
 * <p><b>原版语义对齐（1.21.11 Paper {@code TransferCommand}）</b>：
 * <ul>
 *   <li>参数：{@code <hostname> [port] <players>}，port 缺省 {@code 25565}，合法范围 1..65535；</li>
 *   <li>{@code <players>} 为实体选择器/玩家名（{@code @a}/{@code @s}/{@code @p}/{@code @r}/名字/UUID），
 *       与 vanilla 的 {@code EntityArgument.players()} 同范围；</li>
 *   <li>每个目标走 {@link Player#transfer(String, int)}（{@code McPlayer.transfer}：编码并写
 *       Transfer 包 → 标记已转移 → 发送 Disconnect(0x20)），与原版 Paper
 *       {@code PlayerGameConnection.transfer} 的 "Transfer + disconnect" 顺序一致；</li>
 *   <li>服务端不做任何本地"迁移"：目标玩家的数据仍在本连接离开时按正常退服写回；客户端收到
 *       Transfer 后自行重连目标地址（探针验证 Transfer 包字节与目标服可重新加入）。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.transfer}（默认 OP）。
 */
public final class TransferCommand implements BuiltinCommand {

    private static final int DEFAULT_PORT = 25565;
    private static final int MAX_HOST_LEN = 255;

    @Override
    public String name() {
        return "transfer";
    }

    @Override
    public String permission() {
        return "minecraft.command.transfer";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/transfer <hostname> [port] <players>";
    }

    @Override
    public String description() {
        return "把在线玩家转移到另一台服务器（真实 Transfer 0x7F 包 + 断开）";
    }

    /** 校验 hostname：1..255 个可打印非空白 ASCII 字符（不允许空格/控制字符）。 */
    static String validateHost(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return "Invalid hostname: must not be empty";
        }
        if (raw.length() > MAX_HOST_LEN) {
            return "Invalid hostname: longer than " + MAX_HOST_LEN + " characters";
        }
        for (int i = 0; i < raw.length(); i++) {
            final char c = raw.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return "Invalid hostname '" + raw + "': must not contain spaces or control characters";
            }
        }
        return null;
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String host = args[0];
        final String hostError = validateHost(host);
        if (hostError != null) {
            return CommandSupport.error(sender, hostError);
        }
        final int port;
        final String playersToken;
        if (args.length == 2) {
            port = DEFAULT_PORT;
            playersToken = args[1];
        } else {
            final Integer parsed = CommandSupport.parseInt(args[1]);
            if (parsed == null || parsed.intValue() < 1 || parsed.intValue() > 65535) {
                return CommandSupport.error(sender, "Invalid port: " + args[1]
                        + " (expected 1..65535)");
            }
            port = parsed.intValue();
            playersToken = args[2];
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, playersToken);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "No players matched: " + playersToken);
        }
        final List<String> succeeded = new ArrayList<String>();
        final List<String> failed = new ArrayList<String>();
        String firstError = null;
        for (final Player target : targets) {
            try {
                target.transfer(host, port);
                succeeded.add(target.getName());
            } catch (IllegalArgumentException | IllegalStateException ex) {
                failed.add(target.getName() + " (" + ex.getMessage() + ")");
                if (firstError == null) {
                    firstError = ex.getMessage();
                }
            }
        }
        if (succeeded.isEmpty()) {
            return CommandSupport.error(sender, "Could not transfer " + playersToken + " to "
                    + host + ":" + port + ": " + (firstError == null ? "unknown error" : firstError));
        }
        if (succeeded.size() == 1 && failed.isEmpty()) {
            CommandSupport.send(sender, "Transferred " + succeeded.get(0) + " to " + host + ":"
                    + port);
        } else {
            CommandSupport.send(sender, "Transferred " + succeeded.size() + " player(s) to "
                    + host + ":" + port + " [" + String.join(", ", succeeded) + "]"
                    + (failed.isEmpty() ? "" : " (failed: " + String.join("; ", failed) + ")"));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length <= 1) {
            return List.of();
        }
        if (args.length == 2) {
            // 第二参可能是 port 或缺省 port 后的玩家：给出玩家名（含选择器）。
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
