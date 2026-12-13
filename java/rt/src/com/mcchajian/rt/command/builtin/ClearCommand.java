package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /clear [player]} —— 清空玩家<b>真实背包</b>（41 槽：36 主背包 + 4 护甲 + 1 副手）。
 *
 * <p>数据源：{@link Player#getInventory()}{@code .clear()}（{@code PlayerInventoryImpl}
 * 的真实存储，与网络层读取的是同一份）。
 *
 * <p>权限：{@code minecraft.command.clear}（默认 OP）。
 */
public final class ClearCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "clear";
    }

    @Override
    public String permission() {
        return "minecraft.command.clear";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/clear [player]";
    }

    @Override
    public String description() {
        return "清空玩家背包";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        final Player self = CommandSupport.senderPlayer(sender);
        final Player target;
        if (args.length == 1) {
            target = CommandSupport.onlinePlayer(sender, args[0]);
            if (target == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
        } else {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            target = self;
        }
        target.getInventory().clear();
        CommandSupport.send(sender, "Cleared the inventory of " + target.getName());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }
}
