package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.command.CommandResults;

/** Give to each selected player's storage, then publish any excess as owner-restricted drops. */
public final class GiveCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "give";
    }

    @Override
    public String permission() {
        return "minecraft.command.give";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/give <player> <item> [count]";
    }

    @Override
    public String description() {
        return "给予玩家物品";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        return give(sender, this, args, 0);
    }

    static boolean give(final CommandSender sender, final BuiltinCommand command,
                        final String[] args, final int start) {
        try {
            final ItemArgument.Input input = ItemArgument.input(args, start + 1);
            if (input == null) return CommandSupport.usage(sender, command);
            final List<Player> targets = CommandSupport.playerTargets(sender, args[start]);
            if (targets.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[start]);
            final ItemStack stack = ItemArgument.parse(input.item(), false);
            final int limit = Math.min(64, stack.getMaxStackSize()) * 100;
            final int count = input.count(limit);
            stack.setAmount(count);
            final String name = ItemArgument.display(stack);
            int dropped = 0;
            int total = 0;
            int completed = 0;
            for (final Player target : targets) {
                final ItemDelivery.Receipt receipt = ItemDelivery.give(target, stack);
                total += receipt.delivered();
                dropped += receipt.dropped();
                if (receipt.error() != null) {
                    return CommandSupport.error(sender, receipt.failure(target)
                            + " after completing " + completed + " player(s)");
                }
                ++completed;
            }
            final String who = completed == 1 ? targets.getFirst().getName() : completed + " players";
            CommandResults.report(completed);
            CommandSupport.send(sender, "Gave " + total + " " + name + " to " + who
                    + (dropped == 0 ? "" : " (" + dropped + " dropped for owner)"));
            return true;
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        // 物料候选来自 Material 枚举（2121 项），补全层已有 100 条上限但每次枚举成本高；
        // 这里不返回候选（插件/客户端仍可输入全名），不消耗热路径。
        return List.of();
    }
}
