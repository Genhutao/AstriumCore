package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.inventory.ModItemRegistry;

/**
 * {@code /give <player> <item> [count]} —— 往玩家<b>真实 41 槽背包</b>里加物品。
 *
 * <p>数据源：{@link Material#matchMaterial(String)}（真实注册表材料名解析）+
 * {@link Player#getInventory()}{@code .addItem(ItemStack...)}（
 * {@code PlayerInventoryImpl} 的真实堆叠/落位实现）。背包满时如实报告没放进去的数量，
 * 不凭空"丢在地上"（本运行时没有掉落物实体）。
 *
 * <p>权限：{@code minecraft.command.give}（默认 OP）。
 */
public final class GiveCommand implements BuiltinCommand {

    /** 单次 /give 的数量上限（vanilla 物品堆上限语义的安全上限）。 */
    private static final int MAX_COUNT = 6400;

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
        if (args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final boolean self = "@s".equals(args[0]);
        if (self && !CommandSupport.canUseSelectors(sender)) {
            return CommandSupport.error(sender, "You do not have permission to use entity selectors.");
        }
        final Player target = self ? CommandSupport.senderPlayer(sender)
                : CommandSupport.onlinePlayer(sender, args[0]);
        if (target == null) {
            return CommandSupport.error(sender, "Player not found: " + args[0]);
        }
        // 模组物品（ns:path，非 minecraft 命名空间）走 Java 注册表 + 运行时 item id；
        // 其余照旧解析原版 Material。
        final String modItemId = ModItemRegistry.isModNamespace(args[1])
                ? ModItemRegistry.normalizeId(args[1]) : null;
        Material material = null;
        int modRuntimeId = -1;
        if (modItemId != null) {
            modRuntimeId = ModItemRegistry.runtimeIdFor(modItemId);
            if (modRuntimeId <= 0) {
                return CommandSupport.error(sender, "Unknown item: " + args[1]);
            }
        } else {
            try {
                material = Material.matchMaterial(args[1]);
            } catch (IllegalArgumentException ex) {
                material = null;
            }
            if (material == null) {
                return CommandSupport.error(sender, "Unknown item: " + args[1]);
            }
        }
        int count = 1;
        if (args.length == 3) {
            final Integer parsed = CommandSupport.parseInt(args[2]);
            if (parsed == null || parsed.intValue() < 1 || parsed.intValue() > MAX_COUNT) {
                return CommandSupport.error(sender, "Invalid amount: " + args[2]
                        + " (expected 1.." + MAX_COUNT + ")");
            }
            count = parsed.intValue();
        }
        final String displayName = modItemId != null ? modItemId : itemName(material);
        final ItemStack stack = modItemId != null
                ? ItemStack.modItem(modItemId, modRuntimeId, count)
                : new ItemStack(material, count);
        // Inventory 接口是生成壳（addItem(ItemStack[]) 数组形参，非 varargs 源签名）。
        final Map<Integer, ItemStack> leftover = target.getInventory()
                .addItem(new ItemStack[] {stack});
        int remaining = 0;
        for (final ItemStack rest : leftover.values()) {
            remaining += rest.getAmount();
        }
        final int added = count - remaining;
        if (added <= 0) {
            return CommandSupport.error(sender, "Inventory is full: could not give "
                    + count + " " + displayName + " to " + target.getName() + ".");
        }
        final StringBuilder message = new StringBuilder("Gave ")
                .append(added).append(' ').append(displayName)
                .append(" to ").append(target.getName());
        if (remaining > 0) {
            message.append(" (").append(remaining).append(" did not fit; inventory full)");
        }
        CommandSupport.send(sender, message.toString());
        return true;
    }

    /** 物品显示名：小写材料名（去掉 namespace）。 */
    private static String itemName(final Material material) {
        return material.name().toLowerCase(Locale.ROOT);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        // 物料候选来自 Material 枚举（2121 项），补全层已有 100 条上限但每次枚举成本高；
        // 这里不返回候选（插件/客户端仍可输入全名），不消耗热路径。
        return List.of();
    }
}
