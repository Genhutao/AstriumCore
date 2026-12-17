package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.command.LootTables;

/**
 * {@code /loot <give <player> <loot_table>|spawn <x> <y> <z> <loot_table>|insert <x> <y> <z> <loot_table>>}
 * —— 战利品表命令。
 *
 * <p><b>真实实现</b>：{@code give} 用 {@link LootTables#evaluate} 对启用的数据包/模组 jar 里的
 * loot table 做真实求值（pools/rolls/weighted entries/item/empty/alternatives/group/
 * loot_table/set_count/random_chance；不支持的字段明确报错），逐栈放入玩家背包并走真实背包同步；
 * {@code spawn} 在指定坐标经 {@code World.dropItemNaturally} 生成真实掉落物实体（模组物品走运行时
 * item id）。{@code insert} 明确未实现（本运行时容器槽位在 native 侧，没有 Java/native 通用容器写入
 * 桥；不伪造插入）。玩家参数支持 {@code @s}、{@code @a} 与在线玩家名。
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
        return "战利品表命令（真实求值：give 入包 / spawn 掉落物实体；insert 明确未实现）";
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
        return CommandSupport.error(sender, "Loot insert is not implemented: this runtime has"
                + " no Java/native container slot write bridge for arbitrary block positions"
                + " (containers are native-side); /loot give and /loot spawn are real."
                + " Nothing was inserted.");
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
