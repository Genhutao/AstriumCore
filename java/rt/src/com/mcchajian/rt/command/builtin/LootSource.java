package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** Capture a single read-only loot source before modifying any destination slots. */
record LootSource(String id, Supplier<List<ItemStack>> generator, boolean tableRequired) {
    private static LootSource source(CommandSender sender, String id, Location origin, LootTables.ToolInfo tool,
                                     Supplier<List<ItemStack>> contextual) {
        int dimension = ExecuteCommand.commandDimension(sender);
        Supplier<List<ItemStack>> roll = contextual == null ? () -> LootTables.evaluate(id) : contextual;
        return new LootSource(id, () -> LootTables.commandRoll(tool,
                condition -> PredicateLocation.matchesLoot(condition, dimension,
                        origin == null ? ExecuteCommand.commandOrigin(sender) : origin), roll), contextual == null);
    }

    private static int loadedState(CommandSender sender, Location pos) {
        int x = pos.getBlockX(), y = pos.getBlockY(), z = pos.getBlockZ();
        int state;
        try {
            state = NativeBridge.worldStateInDimension(ExecuteCommand.commandDimension(sender), x, y, z);
        } catch (LinkageError missing) {
            throw new IllegalArgumentException("Loot source requires a running world");
        }
        if (state < 0) throw new IllegalArgumentException("Loot source is not loaded at " + x + ", " + y + ", " + z);
        return state;
    }

    private static Location center(Location block) {
        return new Location(block.getWorld(), block.getBlockX() + .5, block.getBlockY() + .5, block.getBlockZ() + .5);
    }

    static LootSource parse(CommandSender sender, String[] args, int start) {
        if (start >= args.length) return null;
        if ("fish".equalsIgnoreCase(args[start])) {
            if (args.length < start + 5) return null;
            var pos = ExecuteCommand.containerPosition(sender, args, start + 2);
            var tool = tool(sender, args, start + 5, "fishing");
            loadedState(sender, pos);
            return source(sender, args[start + 1], center(pos), tool, null);
        }
        if ("kill".equalsIgnoreCase(args[start])) {
            if (args.length != start + 2) return null;
            var target = EntityQueries.single(sender, args[start + 1], "/loot kill");
            String key = EntityQueries.type(target);
            if (!(target instanceof LivingEntity) || target instanceof Player) {
                throw new IllegalArgumentException("Entity has no kill loot table: " + key);
            }
            String table = LootTables.entityTableId(key);
            if (table == null) throw new IllegalArgumentException("Entity has no kill loot table: " + key);
            Player actor = CommandSupport.senderPlayer(sender);
            ItemStack hand = actor == null ? null : hand(actor, EquipmentSlot.HAND);
            int looting = hand == null ? 0 : hand.getEnchantmentLevel(Enchantment.LOOTING);
            boolean smelts = hand != null && hand.getEnchantmentLevel(Enchantment.FIRE_ASPECT) > 0;
            // The native mob view does not expose a burning state. Never apply
            // damage, consume durability or dispatch a death event for a loot query.
            return source(sender, table, null, null, () -> {
                var stacks = LootTables.evaluateEntity(key, actor != null, looting, false, smelts);
                if (stacks == null) throw new IllegalArgumentException("Unknown loot table: " + table);
                return stacks;
            });
        }
        if ("mine".equalsIgnoreCase(args[start])) {
            if (args.length < start + 4) return null;
            var pos = ExecuteCommand.containerPosition(sender, args, start + 1);
            var tool = tool(sender, args, start + 4, "mining");
            int state = loadedState(sender, pos);
            String key = BlockStates.blockIdOfState(state);
            if (key == null || key.isEmpty()) throw new IllegalArgumentException("Unknown block state " + state);
            if (key.indexOf(':') < 0) key = "minecraft:" + key;
            int separator = key.indexOf(':') + 1;
            String table = key.substring(0, separator) + "blocks/" + key.substring(separator);
            String block = key;
            var properties = BlockStates.statePropsOf(state);
            boolean known = BlockStates.statePropsKnown(state);
            return source(sender, table, center(pos), tool, () -> {
                var stacks = LootTables.evaluateBlock(block, properties, tool, known);
                if (stacks != null) return stacks;
                // Non-dropping vanilla blocks (air, bedrock, liquids) have no block table.
                if (block.startsWith("minecraft:")) return List.of();
                throw new IllegalArgumentException("Unknown loot table: " + table);
            });
        }
        if (start + 2 == args.length && "loot".equalsIgnoreCase(args[start])) start++;
        if (start + 1 != args.length) return null;
        return source(sender, args[start], null, null, null);
    }

    private static LootTables.ToolInfo tool(CommandSender sender, String[] args, int index, String purpose) {
        if (args.length == index) return null;
        String token = args[index];
        boolean main = "mainhand".equalsIgnoreCase(token);
        ItemStack tool;
        if (main || "offhand".equalsIgnoreCase(token)) {
            if (args.length != index + 1) throw new IllegalArgumentException("Only one " + purpose + " tool is allowed");
            if (!(sender instanceof Player player)) {
                throw new IllegalArgumentException("A player is required to read the " + purpose + " hand");
            }
            tool = hand(player, main ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND);
        } else {
            var input = ItemArgument.input(args, index);
            if (input == null || input.amount() != null) throw new IllegalArgumentException("Expected one " + purpose + " tool");
            tool = ItemArgument.parse(input.item(), true);
        }
        return LootTables.ToolInfo.forCommand(tool);
    }

    private static ItemStack hand(Player player, EquipmentSlot hand) {
        var inventory = player.getInventory();
        if (inventory instanceof PlayerInventoryImpl live) {
            var slot = live.handSlot(hand);
            if (slot == null) throw new IllegalArgumentException("Cannot inspect the held item components");
            return slot.before();
        }
        return hand == EquipmentSlot.HAND ? inventory.getItemInMainHand() : inventory.getItemInOffHand();
    }

    boolean exists() {
        return !tableRequired || LootTables.exists(id);
    }

    List<ItemStack> evaluate() {
        return generator.get();
    }
}
