package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CommandItem;

/** Clear all 41 inventory slots, or select matching stacks with an optional per-player limit. */
public final class ClearCommand implements BuiltinCommand {
    private record Change(Player player, int slot, CommandItem before, ItemStack after) {}

    @Override public String name() { return "clear"; }
    @Override public String permission() { return "minecraft.command.clear"; }
    @Override public List<String> aliases() { return List.of(); }
    @Override public String usage() { return "/clear [player] [item_predicate] [maxCount]"; }
    @Override public String description() { return "清理玩家背包中的匹配物品，数量为 0 时只查询"; }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        try {
            final List<Player> targets;
            if (args.length == 0) {
                final Player self = CommandSupport.senderPlayer(sender);
                if (self == null) {
                    return CommandSupport.error(sender,
                            "You must specify a player when running /" + name() + " from the console.");
                }
                targets = List.of(self);
            } else {
                targets = CommandSupport.playerTargets(sender, args[0]);
                if (targets.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
            final var argument = args.length > 1 ? CommandItemPredicate.parse(args, 1) : null;
            final CommandItemPredicate predicate = argument == null ? null : argument.filter();
            int limit = Integer.MAX_VALUE;
            if (argument != null && argument.next() < args.length) {
                if (argument.next() + 1 != args.length) return CommandSupport.usage(sender, this);
                final Integer parsed = CommandSupport.parseInt(args[argument.next()]);
                if (parsed == null || parsed < 0) {
                    throw new IllegalArgumentException("Invalid maximum item count: " + args[argument.next()]);
                }
                limit = parsed;
            }

            // Decode necessary component data and allocate partial stacks before any slot changes.
            final List<Change> edits = new ArrayList<>();
            int total = 0;
            for (final Player player : targets) {
                int left = limit == 0 ? Integer.MAX_VALUE : limit;
                for (int slot = 0; slot < InventoryLayout.SIZE && left > 0; ++slot) {
                    final CommandItem before = ItemCommand.viewSlot(player, slot);
                    if (before == null || (predicate != null && !predicate.accepts(before.id()))) continue;
                    ItemStack copy = predicate != null && predicate.needsComponents()
                            ? ItemCommand.copySlot(player, slot) : null;
                    if (predicate != null && !predicate.test(before.count(), copy)) continue;
                    final int taken = Math.min(left, before.count());
                    if (total > Integer.MAX_VALUE - taken) throw new IllegalArgumentException("Item count overflow");
                    total += taken;
                    left -= taken;
                    if (limit == 0) continue;
                    if (taken < before.count()) {
                        if (copy == null) copy = ItemCommand.copySlot(player, slot);
                        copy.setAmount(before.count() - taken);
                    } else {
                        copy = null;
                    }
                    edits.add(new Change(player, slot, before, copy));
                }
            }
            final String who = targets.size() == 1 ? targets.getFirst().getName() : targets.size() + " players";
            if (predicate != null && total == 0) return CommandSupport.error(sender, "No matching items found on " + who);
            for (final Change change : edits) {
                if (!change.before.equals(ItemCommand.viewSlot(change.player, change.slot))) {
                    throw new IllegalArgumentException("Inventory changed before clearing items");
                }
            }
            for (final Change change : edits) ItemCommand.setSlot(change.player, change.slot, change.after);
            CommandResults.report(total);
            if (predicate == null) CommandSupport.send(sender, "Cleared the inventory of " + who);
            else if (limit == 0) CommandSupport.send(sender, "Found " + total + " matching item(s) on " + who);
            else CommandSupport.send(sender, "Cleared " + total + " item(s) from " + who);
            return true;
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) return CommandSupport.tabPlayerTargets(sender);
        if (args.length == 2) return List.of("*", "#minecraft:logs", "stone", "bread");
        if (args.length == 3) return List.of("0", "1", "64");
        return List.of();
    }
}
