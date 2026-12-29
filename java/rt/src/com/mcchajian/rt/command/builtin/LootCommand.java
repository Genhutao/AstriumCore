package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/**
 * {@code /loot <give <player> <loot_table>|spawn <x> <y> <z> <loot_table>|insert <x> <y> <z> <loot_table>>}
 * —— 战利品表命令。
 *
 * <p><b>真实实现</b>：{@code give} 用 {@link LootTables#evaluate} 对启用的数据包/模组 jar 里的
 * loot table 做真实求值（pools/rolls/weighted entries/item/empty/alternatives/group/
 * loot_table/set_count/random_chance；不支持的字段明确报错），逐栈放入玩家背包并走真实背包同步；
 * {@code spawn} 在指定坐标经 {@code World.dropItemNaturally} 生成真实掉落物实体（模组物品走运行时
 * item id）。{@code insert}（round 138）读取容器 BE 真实快照（round 134），把战利品表求值结果按
 * 空槽升序写入容器槽位（native {@code mc_container_set_slot} 真实 commit；每栈上限 64 自动拆分），
 * 空槽不足时剩余栈经 {@code World.dropItemNaturally} 掉落在容器位置（真实掉落实体）；
 * 支持 chest/trapped_chest/barrel/shulker_box（含 17 色）/hopper(5 槽)/dispenser(9)/dropper(9)；
 * 熔炉族/酿造台等其它容器明确报不支持；非容器/未加载区块/无宿主明确报错。
 * 诚实边界：仅写入空槽（不与已有未满堆叠合并、不做 vanilla 随机选槽/shuffle 拆分）；
 * 物品仅 id+count（运行时 LootTables 不求值组件载荷，容器槽写回亦仅 id+count）。
 * 玩家参数支持 {@code @s}、{@code @a} 与在线玩家名。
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
        return "/loot <give <player> <loot_table>|spawn <x> <y> <z> <loot_table>|insert <x> <y> <z> <loot_table>>";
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
            default:
                return CommandSupport.error(sender, "Unknown loot action: " + args[0]
                        + " (expected give, spawn, or insert).");
        }
    }

    /** 解析玩家目标：@s（需选择器权限）、@a（全部在线玩家）或在线玩家名；失败返回 null。 */
    private static Object resolveTargets(final CommandSender sender, final String token) {
        if ("@s".equals(token)) {
            if (!CommandSupport.canUseSelectors(sender)) {
                return "You do not have permission to use entity selectors.";
            }
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return "Player not found: @s";
            }
            return List.of(self);
        }
        if ("@a".equals(token)) {
            if (!CommandSupport.canUseSelectors(sender)) {
                return "You do not have permission to use entity selectors.";
            }
            final List<Player> all = new ArrayList<Player>();
            for (final Player online : Bukkit.getOnlinePlayers()) {
                all.add(online);
            }
            if (all.isEmpty()) {
                return "No online players matched: @a";
            }
            return all;
        }
        final Player target = CommandSupport.onlinePlayer(sender, token);
        if (target == null) {
            return "Player not found: " + token;
        }
        return List.of(target);
    }

    @SuppressWarnings("unchecked")
    private boolean give(final CommandSender sender, final String[] args) {
        if (args.length != 3) {
            return CommandSupport.usage(sender, this);
        }
        final String tableId = args[2];
        // 先验证表存在（错误路径不应悄悄跳过）；实际求值按玩家各掷一次（独立随机）。
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final Object resolved = resolveTargets(sender, args[1]);
        if (resolved instanceof String) {
            return CommandSupport.error(sender, (String) resolved);
        }
        final List<Player> targets = (List<Player>) resolved;
        int totalStacks = 0;
        int totalItems = 0;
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
                final int amount = stack.getAmount();
                final Map<Integer, ItemStack> leftover = target.getInventory()
                        .addItem(new ItemStack[] {stack});
                int remaining = 0;
                for (final ItemStack rest : leftover.values()) {
                    if (rest != null) {
                        remaining += rest.getAmount();
                    }
                }
                totalStacks += 1;
                totalItems += (amount - remaining);
                if (remaining > 0) {
                    CommandSupport.send(sender, "Inventory full for " + target.getName()
                            + ": " + remaining + " x " + LootTables.describe(stack)
                            + " did not fit.");
                }
            }
            if (who.length() > 0) {
                who.append(", ");
            }
            who.append(target.getName());
        }
        if (totalStacks == 0) {
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty).");
            return true;
        }
        CommandSupport.send(sender, "Gave " + totalStacks + " item stack(s) (" + totalItems
                + " item(s)) from loot table " + tableId + " to " + targets.size()
                + " player(s) [" + who + "]");
        return true;
    }

    private boolean spawn(final CommandSender sender, final String[] args) {
        if (args.length != 5) {
            return CommandSupport.usage(sender, this);
        }
        final Integer x = CommandSupport.parseInt(args[1]);
        final Integer y = CommandSupport.parseInt(args[2]);
        final Integer z = CommandSupport.parseInt(args[3]);
        if (x == null || y == null || z == null) {
            return CommandSupport.error(sender, "Invalid coordinates: expected integer x y z.");
        }
        final String tableId = args[4];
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
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty); nothing spawned.");
            return true;
        }
        int dropped = 0;
        try {
            for (final ItemStack stack : stacks) {
                world.dropItemNaturally(
                        new Location(world, x.intValue() + 0.5d, y.intValue() + 0.5d,
                                z.intValue() + 0.5d), stack);
                dropped++;
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Failed to spawn loot item after " + dropped
                    + " stack(s): " + ex.getMessage());
        }
        CommandSupport.send(sender, "Dropped " + dropped + " item stack(s) from loot table "
                + tableId + " at " + x + " " + y + " " + z);
        return true;
    }

    /** 支持 /loot insert 的容器槽数（通用存储容器；其它容器明确不支持）。 */
    private static int containerSlotCount(final String kindId) {
        if (kindId == null) {
            return -1;
        }
        if ("minecraft:hopper".equals(kindId)) {
            return 5;
        }
        if ("minecraft:dispenser".equals(kindId) || "minecraft:dropper".equals(kindId)) {
            return 9;
        }
        if ("minecraft:chest".equals(kindId) || "minecraft:trapped_chest".equals(kindId)
                || "minecraft:barrel".equals(kindId) || "minecraft:shulker_box".equals(kindId)
                || kindId.endsWith("_shulker_box")) {
            return 27;
        }
        return -1;
    }

    private static String itemIdOf(final Material material) {
        try {
            final org.bukkit.NamespacedKey key = material.getKey();
            if (key != null && key.getKey() != null && !key.getKey().isEmpty()) {
                final String ns = key.getNamespace();
                return (ns == null || ns.isEmpty() ? "minecraft" : ns) + ":" + key.getKey();
            }
        } catch (final RuntimeException ignored) {
            // 非注册表 legacy Material：回退枚举名。
        }
        return "minecraft:" + material.name().toLowerCase(Locale.ROOT);
    }

    private boolean insert(final CommandSender sender, final String[] args) {
        if (args.length != 5) {
            return CommandSupport.usage(sender, this);
        }
        final Integer x = CommandSupport.parseInt(args[1]);
        final Integer y = CommandSupport.parseInt(args[2]);
        final Integer z = CommandSupport.parseInt(args[3]);
        if (x == null || y == null || z == null) {
            return CommandSupport.error(sender, "Invalid coordinates: expected integer x y z.");
        }
        final String tableId = args[4];
        if (!LootTables.exists(tableId)) {
            return CommandSupport.error(sender, "Unknown loot table: " + tableId);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final int bx = x.intValue();
        final int by = y.intValue();
        final int bz = z.intValue();
        try {
            if (!NativeBridge.worldChunkLoaded(bx >> 4, bz >> 4)) {
                return CommandSupport.error(sender, "That position is not loaded");
            }
        } catch (final LinkageError | RuntimeException unbound) {
            return CommandSupport.error(sender, "Container write bridge unavailable (requires a"
                    + " running host); nothing was inserted.");
        }
        final String[] berr = new String[1];
        final Nbt.CompoundTag root = DataCommand.readBlockNbt(bx, by, bz, berr);
        if (root == null) {
            if ("The target block is not a block entity".equals(berr[0])) {
                return CommandSupport.error(sender, "Loot insert target at " + bx + ", " + by
                        + ", " + bz + " is not a container");
            }
            return CommandSupport.error(sender, berr[0]);
        }
        final String kindId = root.get("id") instanceof Nbt.StringTag
                ? ((Nbt.StringTag) root.get("id")).value() : "";
        final int slotCount = containerSlotCount(kindId);
        if (slotCount < 0) {
            return CommandSupport.error(sender, "Loot insert is not supported for container "
                    + kindId + " at " + bx + ", " + by + ", " + bz
                    + " (supported: chest, trapped_chest, barrel, shulker_box, hopper,"
                    + " dispenser, dropper)");
        }
        final Set<Integer> occupied = new HashSet<Integer>();
        final Nbt.Tag itemsTag = root.get("Items");
        if (itemsTag instanceof Nbt.ListTag) {
            for (final Nbt.Tag entry : ((Nbt.ListTag) itemsTag).values()) {
                if (!(entry instanceof Nbt.CompoundTag)) {
                    continue;
                }
                final Double slotValue = Snbt.numericValue(((Nbt.CompoundTag) entry).get("Slot"));
                if (slotValue != null) {
                    occupied.add(Integer.valueOf(slotValue.intValue()));
                }
            }
        }
        final List<Integer> empty = new ArrayList<Integer>();
        for (int i = 0; i < slotCount; i++) {
            if (!occupied.contains(Integer.valueOf(i))) {
                empty.add(Integer.valueOf(i));
            }
        }
        final List<ItemStack> stacks;
        try {
            stacks = LootTables.evaluate(tableId);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (stacks.isEmpty()) {
            CommandSupport.send(sender, "Loot table " + tableId
                    + " produced no items (rolled empty); nothing inserted.");
            return true;
        }
        int nextEmpty = 0;
        int insertedStacks = 0;
        int insertedItems = 0;
        int droppedStacks = 0;
        int droppedItems = 0;
        for (final ItemStack stack : stacks) {
            if (stack == null || stack.getAmount() <= 0) {
                continue;
            }
            final Material material = stack.getType();
            final String itemId = itemIdOf(material);
            int remaining = stack.getAmount();
            while (remaining > 0) {
                final int chunk = Math.min(remaining, 64);
                remaining -= chunk;
                if (nextEmpty < empty.size()) {
                    final int slot = empty.get(nextEmpty).intValue();
                    int rc;
                    try {
                        rc = NativeBridge.worldContainerSetSlot(bx, by, bz, slot, itemId, chunk);
                    } catch (final LinkageError | RuntimeException unbound) {
                        rc = -1;
                    }
                    if (rc != 0) {
                        return CommandSupport.error(sender, "Failed to insert " + itemId + " x"
                                + chunk + " into container at " + bx + ", " + by + ", " + bz
                                + " slot " + slot + " (native rc=" + rc + "); "
                                + insertedStacks + " item stack(s) already inserted.");
                    }
                    nextEmpty++;
                    insertedStacks++;
                    insertedItems += chunk;
                } else {
                    try {
                        world.dropItemNaturally(new Location(world, bx + 0.5d, by + 0.5d,
                                bz + 0.5d), new ItemStack(material, chunk));
                    } catch (final RuntimeException ex) {
                        return CommandSupport.error(sender, "Failed to drop overflow loot item "
                                + itemId + " x" + chunk + " after inserting " + insertedStacks
                                + " item stack(s): " + ex.getMessage());
                    }
                    droppedStacks++;
                    droppedItems += chunk;
                }
            }
        }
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
            return List.of("give", "spawn", "insert");
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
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
