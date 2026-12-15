package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.permission.PermissionService;

/**
 * {@code /op <player>} 与 {@code /deop <player>} —— 真实管理员名单读写。
 *
 * <p><b>数据源</b>：{@code PermissionService} → {@code OpsJsonSource}（真实
 * {@code ops.json}，原子写回 + 保留未知字段；在线玩家走 {@code OpsOperator}，写完
 * 立即 {@code recalculatePermissions} 使权限变化当 tick 生效）。离线玩家按在线 /
 * usercache / 离线模式 UUID 解析后写入同一名单。
 *
 * <p>消息对齐 vanilla：{@code Made <name> a server operator} /
 * {@code Made <name> no longer a server operator}；无变化时
 * {@code Nothing changed. The player already is an operator} /
 * {@code Nothing changed. The player isn't an operator}。
 *
 * <p>权限：{@code minecraft.command.op} / {@code minecraft.command.deop}（默认 OP）。
 */
public final class OperatorCommand implements BuiltinCommand {

    private final String name;

    public OperatorCommand(final String name) {
        this.name = name;
    }

    private boolean op() {
        return "op".equals(name);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String permission() {
        return "minecraft.command." + name;
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/" + name + " <player>";
    }

    @Override
    public String description() {
        return op() ? "将玩家设为服务器管理员（写回 ops.json）" : "撤销玩家管理员权限（写回 ops.json）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        int changed = 0;
        String noChange = null;
        for (final String nameToken : args) {
            final OfflinePlayer target = AdminSupport.resolvePlayer(sender, nameToken);
            if (target == null || target.getName() == null || target.getName().isEmpty()) {
                return CommandSupport.error(sender, "Player not found: " + nameToken);
            }
            final String playerName = target.getName();
            final boolean currentlyOp;
            try {
                currentlyOp = target.isOp();
            } catch (RuntimeException ex) {
                return CommandSupport.error(sender, "Could not read ops.json: " + ex.getMessage());
            }
            if (op()) {
                if (currentlyOp) {
                    noChange = "Nothing changed. The player already is an operator";
                    continue;
                }
                try {
                    target.setOp(true);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Could not update ops.json: "
                            + ex.getMessage());
                }
                changed++;
                CommandSupport.send(sender, "Made " + playerName + " a server operator");
            } else {
                if (!currentlyOp) {
                    noChange = "Nothing changed. The player isn't an operator";
                    continue;
                }
                try {
                    target.setOp(false);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Could not update ops.json: "
                            + ex.getMessage());
                }
                changed++;
                CommandSupport.send(sender, "Made " + playerName + " no longer a server operator");
            }
        }
        if (changed == 0) {
            return CommandSupport.error(sender, noChange != null ? noChange
                    : "Nothing changed");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        if (op()) {
            return CommandSupport.tabPlayers(sender);
        }
        // deop：真实 ops.json 里 level > 0 的名字
        final List<String> names = new ArrayList<>();
        try {
            for (final com.mcchajian.rt.permission.OpsJsonSource.Entry entry
                    : PermissionService.getOpEntries()) {
                if (entry.isOp() && entry.getName() != null && !entry.getName().isEmpty()) {
                    names.add(entry.getName());
                }
            }
        } catch (RuntimeException unavailable) {
            return List.of();
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }
}
