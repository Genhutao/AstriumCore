package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * {@code /save-all [flush]} —— 把世界脏区块真实落盘。
 *
 * <p><b>真实路径</b>：{@link World#save()} → {@code McWorld.save()} →
 * {@code NativeBridge.worldSave()}（宿主 worldsave 事务：只写脏区块、.tmp + fsync +
 * 原子 rename；失败抛 {@code IllegalStateException}，绝不静默成功）。
 *
 * <p><b>诚实边界</b>：本运行时玩家数据由 native 会话在断线/停服时落盘，
 * {@code McServer.savePlayers()} 是明确 UOE；因此本命令只保存<b>世界脏区块</b>（不声称
 * 强制写回在线玩家存档）。{@code flush} 参数在 vanilla 中用于强制刷盘；本运行时的
 * {@code worldSave()} 本身是同步 + fsync 落盘，两种形式走同一条真实路径。
 *
 * <p>权限：{@code minecraft.command.save-all}（默认 OP；vanilla 权限等级 4）。
 */
public final class SaveAllCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "save-all";
    }

    @Override
    public String permission() {
        return "minecraft.command.save-all";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/save-all [flush]";
    }

    @Override
    public String description() {
        return "把世界脏区块真实写回存档（worldSave；不含玩家存档强制写回）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        if (args.length == 1 && !"flush".equalsIgnoreCase(args[0])) {
            return CommandSupport.error(sender, "Unknown save-all argument: " + args[0]
                    + " (expected flush)");
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        final List<World> worlds;
        try {
            worlds = server.getWorlds();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to save the game: " + ex.getMessage());
        }
        if (worlds == null || worlds.isEmpty()) {
            return CommandSupport.error(sender, "No world is available.");
        }
        CommandSupport.send(sender, "Saving the game (this may take a moment!)");
        for (final World world : worlds) {
            try {
                world.save();
            } catch (RuntimeException ex) {
                CommandSupport.send(sender, "Unable to save the game (is there enough disk space?)");
                return CommandSupport.error(sender, "World save failed: " + ex.getMessage());
            }
        }
        CommandSupport.send(sender, "Saved the game");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return List.of("flush");
        }
        return List.of();
    }
}
