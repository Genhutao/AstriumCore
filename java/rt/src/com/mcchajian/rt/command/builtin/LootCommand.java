package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * {@code /loot <give|spawn|insert|replace> ... [loot] <loot_table>}
 * —— 战利品表命令。
 *
 * <p><b>真实实现</b>：{@code give} 用 {@link LootTables#evaluate} 对启用的数据包/模组 jar 里的
 * loot table 做真实求值（pools/rolls/weighted entries/item/empty/alternatives/group/
 * loot_table/set_count/random_chance；不支持的字段明确报错），逐栈放入玩家背包并走真实背包同步；
 * {@code spawn} 在指定坐标经 {@code World.dropItemNaturally} 生成真实掉落物实体（模组物品走运行时
 * item id）。{@code insert}（round 138）读取容器 BE 真实快照（round 134），把战利品表求值结果按
 * 空槽升序写入容器槽位（版本校验后原子提交），
 * 空槽不足时剩余栈经 {@code World.dropItemNaturally} 掉落在容器位置（真实掉落实体）；
 * 支持 chest/trapped_chest/barrel/shulker_box（含 17 色）/hopper(5 槽)/dispenser(9)/dropper(9)；
 * 熔炉族/酿造台等其它容器明确报不支持；非容器/未加载区块/无宿主明确报错。
 * 诚实边界：仅写入空槽（不与已有未满堆叠合并、不做 vanilla 随机选槽/shuffle 拆分）；
 * 物品仅 id+count（运行时 LootTables 不求值组件载荷，容器槽写回亦仅 id+count）。
 * {@code replace block/entity} 按指定连续槽位替换，指定 count 多于求值结果时清空多余槽位。
 * 玩家参数支持在线玩家名、UUID 与玩家选择器。
 *
 * <p>权限：{@code minecraft.command.loot}（默认 OP）。
 */
public final class LootCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "loot";
    }

    @Override
    public String permission() {
        return "minecraft.command.loot";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/loot <give <player>|spawn <x> <y> <z>|insert <x> <y> <z>|replace"
                + " (block <x> <y> <z>|entity <player>) <slot> [count]> [loot] <loot_table>";
    }

    @Override
    public String description() {
        return "战利品表命令（真实求值：give 入包 / spawn 掉落物实体 / insert 写入容器槽位）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "give":
                return give(sender, args);
            case "spawn":
                return spawn(sender, args);
            case "insert":
                return insert(sender, args);
            case "replace":
                try {
                    return replace(sender, args);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, ex.getMessage());
                }
            default:
                return CommandSupport.error(sender, "Unknown loot action: " + args[0]
                        + " (expected give, spawn, insert, or replace).");
        }
    }

    private static String tableArg(final String[] args, final int start) {
        if (args.length == start + 1) return args[start];
        if (args.length == start + 2 && "loot".equalsIgnoreCase(args[start])) {
            return args[start + 1];
        }
        return null;
    }

    private boolean give(final CommandSender sender, final String[] args) {
        final String tableId = tableArg(args, 2);
        if (tableId == null) {
            return CommandSupport.usage(sender, this);
        }
        // 先验证表存在（错误路径不应悄悄跳过）；实际求值按玩家各掷一次（独立随机）。
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[1]);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "@a".equals(args[1]) ? "No online players matched: @a"
                    : "Player not found: " + args[1]);
        }
        int totalStacks = 0;
        int totalItems = 0;
        int dropped = 0;
        final StringBuilder who = new StringBuilder();
        for (final Player target : targets) {
            final List<ItemStack> stacks;
            try {
                stacks = LootTables.evaluate(tableId);
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
            if (stacks.isEmpty()) {
                if (who.length() > 0) {
                    who.append(", ");
                }
                who.append(target.getName()).append(" (nothing)");
                continue;
            }
            for (final ItemStack stack : stacks) {
                final ItemDelivery.Receipt receipt = ItemDelivery.give(target, stack);
                totalItems += receipt.delivered();
                dropped += receipt.dropped();
                if (receipt.error() != null) {
                    return CommandSupport.error(sender, receipt.failure(target)
                            + " after completing " + totalStacks + " stack(s)");
                }
                totalStacks++;
            }
            if (who.length() > 0) {
                who.append(", ");
            }
            who.append(target.getName());
        }
        CommandResults.report(totalStacks);
        if (totalStacks == 0) {
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty).");
            return true;
        }
        CommandSupport.send(sender, "Gave " + totalStacks + " item stack(s) (" + totalItems
                + " item(s)) from loot table " + tableId + " to " + targets.size()
                + " player(s) [" + who + "]" + (dropped == 0 ? "" : " (" + dropped + " dropped for owner)"));
        return true;
    }

    private boolean spawn(final CommandSender sender, final String[] args) {
        final String tableId = tableArg(args, 4);
        if (tableId == null) {
            return CommandSupport.usage(sender, this);
        }
        final Location position;
        try {
            position = ExecuteCommand.containerPosition(sender, args, 1);
        } catch (IllegalArgumentException invalid) {
            return CommandSupport.error(sender, invalid.getMessage().startsWith("Invalid coordinate:")
                    ? "Invalid coordinates: expected integer x y z." : invalid.getMessage());
        }
        final int x = position.getBlockX(), y = position.getBlockY(), z = position.getBlockZ();
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final List<ItemStack> stacks;
        try {
            stacks = LootTables.evaluate(tableId);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (stacks.isEmpty()) {
            CommandResults.report(0);
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty); nothing spawned.");
            return true;
        }
        int dropped = 0;
        try {
            for (final ItemStack stack : stacks) {
                McWorld.dropForDimension(world, new Location(world, x + 0.5d, y + 0.5d, z + 0.5d),
                        stack, ExecuteCommand.commandDimension(sender));
                dropped++;
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Failed to spawn loot item after " + dropped
                    + " stack(s): " + ex.getMessage());
        }
        CommandResults.report(dropped);
        CommandSupport.send(sender, "Dropped " + dropped + " item stack(s) from loot table "
                + tableId + " at " + x + " " + y + " " + z);
        return true;
    }

    private static ContainerItems container(final CommandSender sender, final int x, final int y,
                                            final int z, final String action) {
        try {
            return ContainerItems.open(ExecuteCommand.commandDimension(sender), x, y, z);
        } catch (final LinkageError unavailable) {
            throw new IllegalArgumentException("Container write bridge unavailable (requires a"
                    + " running host); nothing was inserted.");
        } catch (final IllegalArgumentException ex) {
            if ("The target block is not a block entity".equals(ex.getMessage())) {
                throw new IllegalArgumentException("Loot " + action + " target at " + x + ", " + y
                        + ", " + z + " is not a container");
            }
            throw ex;
        }
    }

    private boolean replace(final CommandSender sender, final String[] args) {
        if (args.length < 5) return CommandSupport.usage(sender, this);
        final boolean block = "block".equalsIgnoreCase(args[1]);
        if (!block && !"entity".equalsIgnoreCase(args[1])) {
            return CommandSupport.error(sender, "Unknown loot replace target: " + args[1]);
        }
        final int slotArg = block ? 5 : 3;
        if (args.length < slotArg + 2) return CommandSupport.usage(sender, this);
        final String token = CommandSupport.lower(args[slotArg]);
        final Integer slot = block ? CommandSupport.parseInt(token.startsWith("container.")
                ? token.substring(10) : token) : ItemCommand.parseSlot(token);
        if (slot == null || (block && slot < 0)) {
            return CommandSupport.error(sender, "Unknown item slot: " + token);
        }
        int pos = slotArg + 1;
        final Integer count = CommandSupport.parseInt(args[pos]);
        if (count != null) {
            if (count <= 0) return CommandSupport.error(sender, "Invalid slot count: " + count);
            pos++;
        }
        final String tableId = tableArg(args, pos);
        if (tableId == null) return CommandSupport.usage(sender, this);
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final ContainerItems target;
        final List<Player> players;
        final int capacity;
        if (block) {
            final Location location = ExecuteCommand.containerPosition(sender, args, 2);
            if (CommandSupport.world(sender) == null) {
                return CommandSupport.error(sender, "No world is available.");
            }
            target = container(sender, location.getBlockX(), location.getBlockY(), location.getBlockZ(), "replace");
            players = List.of();
            capacity = target.size;
        } else {
            target = null;
            players = CommandSupport.playerTargets(sender, args[2]);
            if (players.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[2]);
            // The selected hand is a virtual single slot, not the start of the hotbar.
            capacity = slot == -1 ? 0 : 41;
        }
        final List<ItemStack> stacks = LootTables.evaluate(tableId);
        final int n = count == null ? stacks.size() : count;
        if (slot >= capacity || n > capacity - slot) {
            return CommandSupport.error(sender, "Slot range out of bounds: " + token
                    + " + " + n + "; nothing was modified");
        }
        if (block) {
            for (int i = 0; i < n; i++) {
                target.replace(slot + i, i < stacks.size() ? stacks.get(i) : null);
            }
            if (n > 0) target.commitSlots();
        } else {
            for (final Player player : players) {
                if (player.getInventory() instanceof PlayerInventoryImpl inventory) {
                    inventory.replaceCommandSlots(slot, n, stacks);
                    continue;
                }
                for (int i = 0; i < n; i++) {
                    ItemCommand.setSlot(player, slot + i, i < stacks.size()
                            ? stacks.get(i).clone() : null);
                }
            }
        }
        final int copies = block ? 1 : players.size();
        CommandResults.report(Math.min(n, stacks.size()) * copies);
        CommandSupport.send(sender, "Replaced " + (n * copies) + " slot(s) from loot table "
                + tableId + " starting at " + token);
        return true;
    }

    private boolean insert(final CommandSender sender, final String[] args) {
        final String tableId = tableArg(args, 4);
        if (tableId == null) {
            return CommandSupport.usage(sender, this);
        }
        final Location pos;
        try {
            pos = ExecuteCommand.containerPosition(sender, args, 1);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage().startsWith("Invalid coordinate:")
                    ? "Invalid coordinates: expected integer x y z." : ex.getMessage());
        }
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final int bx = pos.getBlockX();
        final int by = pos.getBlockY();
        final int bz = pos.getBlockZ();
        final ContainerItems block;
        try {
            block = container(sender, bx, by, bz, "insert");
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (!ContainerItems.storageContainer(block.kind)) {
            return CommandSupport.error(sender, "Loot insert is not supported for container "
                    + block.kind + " at " + bx + ", " + by + ", " + bz
                    + " (supported: chest, trapped_chest, barrel, shulker_box, hopper,"
                    + " dispenser, dropper)");
        }
        final List<ItemStack> stacks;
        try {
            stacks = LootTables.evaluate(tableId);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (stacks.isEmpty()) {
            CommandResults.report(0);
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty); nothing inserted.");
            return true;
        }
        int next = 0;
        int insertedStacks = 0;
        int insertedItems = 0;
        int droppedStacks = 0;
        int droppedItems = 0;
        try {
            // LootTables already splits rolls at the item prototype stack limit.
            for (final ItemStack stack : stacks) {
                while (next < block.size && block.occupied(next)) next++;
                if (next == block.size) break;
                block.replace(next++, stack);
                insertedStacks++;
                insertedItems += stack.getAmount();
            }
            block.commitSlots();
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        for (int i = insertedStacks; i < stacks.size(); i++) {
            final ItemStack stack = stacks.get(i);
            try {
                McWorld.dropForDimension(world, new Location(world, bx + 0.5d, by + 0.5d, bz + 0.5d),
                        stack, ExecuteCommand.commandDimension(sender));
            } catch (final RuntimeException ex) {
                return CommandSupport.error(sender, "Failed to drop overflow loot after inserting "
                        + insertedStacks + " item stack(s): " + ex.getMessage());
            }
            droppedStacks++;
            droppedItems += stack.getAmount();
        }
        CommandResults.report(insertedStacks);
        final StringBuilder msg = new StringBuilder("Inserted ").append(insertedStacks)
                .append(" item stack(s) (").append(insertedItems)
                .append(" item(s)) from loot table ").append(tableId).append(" into ")
                .append(bx).append(", ").append(by).append(", ").append(bz);
        if (droppedStacks > 0) {
            msg.append("; dropped ").append(droppedStacks).append(" overflow stack(s) (")
                    .append(droppedItems).append(" item(s)) at container position");
        }
        CommandSupport.send(sender, msg.toString());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0 || args.length == 1) {
            return List.of("give", "spawn", "insert", "replace");
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        if (args.length > 1 && "loot".equalsIgnoreCase(args[args.length - 2])) {
            return filter(LootTables.listIds(), args[args.length - 1]);
        }
        if (action.equals("replace")) {
            if (args.length == 2) return List.of("block", "entity");
            if ("entity".equalsIgnoreCase(args[1])) {
                if (args.length == 3) return CommandSupport.tabPlayerTargets(sender);
                if (args.length == 4) return List.of("weapon.mainhand", "weapon.offhand", "hotbar.0");
            } else if (args.length == 6) {
                return List.of("container.0");
            }
            return List.of("loot");
        }
        if (action.equals("give")) {
            if (args.length == 2) {
                return CommandSupport.tabPlayers(sender);
            }
            if (args.length == 3) {
                return filter(LootTables.listIds(), args[2]);
            }
        } else if (args.length == 5) {
            return filter(LootTables.listIds(), args[4]);
        }
        return List.of();
    }

    private static List<String> filter(final List<String> values, final String prefix) {
        final String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        final List<String> out = new ArrayList<String>();
        for (final String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(value);
            }
        }
        return out;
    }
}
