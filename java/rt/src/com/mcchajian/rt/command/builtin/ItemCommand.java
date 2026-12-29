package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * {@code /item ...} —— 直接读写玩家真实背包槽位（{@code PlayerInventoryImpl} 41 槽）。
 *
 * <p>支持的真实子命令（当前实现范围，未支持形态明确报 usage/错误）：
 * <ul>
 *   <li>{@code /item replace entity <target> <slot> with <item> [count]}</li>
 *   <li>{@code /item replace entity <target> <slot> from entity <source> <slot>}</li>
 *   <li>{@code /item give <target> <item> [count]}（走 {@code addItem} 真实入包）</li>
 *   <li>{@code /item clear <target> [slot]}（默认 mainhand）</li>
 * </ul>
 *
 * <p>槽位名：{@code mainhand/offhand/head/chest/legs/feet}、{@code hotbar.N}（0-8）、
 * {@code inventory.N}（0-26）或本地槽号 {@code 0..40}。写入后经背包同步包（0x14）
 * 真实下发；主手/副手读写统一走 {@code EquipmentSlot.HAND/OFF_HAND}。
 *
 * <p>权限：{@code minecraft.command.item}（默认 OP）。
 */
public final class ItemCommand implements BuiltinCommand {

    private static final int MAX_COUNT = 6400;
    private static final String USAGE = "/item replace entity <target> <slot> with <item> [count]"
            + " | /item replace entity <target> <slot> from entity <source> <slot>"
            + " | /item give <target> <item> [count] | /item clear <target> [slot]";

    @Override
    public String name() {
        return "item";
    }

    @Override
    public String permission() {
        return "minecraft.command.item";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return USAGE;
    }

    private static boolean usage(final CommandSender sender) {
        return CommandSupport.error(sender, "Usage: " + USAGE);
    }

    @Override
    public String description() {
        return "读写玩家背包槽位（replace/from/give/clear）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        switch (action) {
            case "replace":
                return replace(sender, args);
            case "give":
                return give(sender, args);
            case "clear":
                return clear(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown item action: " + args[0]
                        + " (expected replace|give|clear)");
        }
    }

    // ---------------------------------------------------------------- replace

    private static boolean replace(final CommandSender sender, final String[] args) {
        if (args.length < 6 || !"entity".equalsIgnoreCase(args[1])) {
            return usage(sender);
        }
        final Player target = resolveTarget(sender, args[2]);
        if (target == null) {
            return false;
        }
        final Integer targetSlot = parseSlot(args[3]);
        if (targetSlot == null) {
            return CommandSupport.error(sender, "Unknown item slot: " + args[3]
                    + " (expected mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40)");
        }
        final String mode = CommandSupport.lower(args[4]);
        if ("with".equals(mode)) {
            if (args.length != 6 && args.length != 7) {
                return usage(sender);
            }
            final Material material = matchMaterial(args[5]);
            if (material == null) {
                return CommandSupport.error(sender, "Unknown item: " + args[5]);
            }
            int count = 1;
            if (args.length == 7) {
                final Integer parsed = CommandSupport.parseInt(args[6]);
                if (parsed == null || parsed.intValue() < 1 || parsed.intValue() > MAX_COUNT) {
                    return CommandSupport.error(sender, "Invalid amount: " + args[6]
                            + " (expected 1.." + MAX_COUNT + ")");
                }
                count = parsed.intValue();
            }
            final ItemStack stack = new ItemStack(material, count);
            setSlot(target, targetSlot.intValue(), stack);
            CommandSupport.send(sender, "Replaced " + slotName(args[3]) + " of "
                    + target.getName() + " with " + count + " "
                    + material.name().toLowerCase(Locale.ROOT));
            return true;
        }
        if ("from".equals(mode)) {
            if (args.length != 8 || !"entity".equalsIgnoreCase(args[5])) {
                return usage(sender);
            }
            final Player source = resolveTarget(sender, args[6]);
            if (source == null) {
                return false;
            }
            final Integer sourceSlot = parseSlot(args[7]);
            if (sourceSlot == null) {
                return CommandSupport.error(sender, "Unknown item slot: " + args[8]);
            }
            final ItemStack stack = getSlot(source, sourceSlot.intValue());
            final ItemStack copy = (stack == null || stack.getType() == Material.AIR)
                    ? new ItemStack(Material.AIR, 0) : stack.clone();
            setSlot(target, targetSlot.intValue(), copy);
            CommandSupport.send(sender, "Replaced " + slotName(args[3]) + " of "
                    + target.getName() + " with " + slotName(args[7]) + " of " + source.getName());
            return true;
        }
        return CommandSupport.error(sender, "Unknown item replace mode: " + args[4]
                + " (expected with|from)");
    }

    // ---------------------------------------------------------------- give

    private static boolean give(final CommandSender sender, final String[] args) {
        if (args.length < 3 || args.length > 4) {
            return usage(sender);
        }
        final Player target = resolveTarget(sender, args[1]);
        if (target == null) {
            return false;
        }
        final Material material = matchMaterial(args[2]);
        if (material == null) {
            return CommandSupport.error(sender, "Unknown item: " + args[2]);
        }
        int count = 1;
        if (args.length == 4) {
            final Integer parsed = CommandSupport.parseInt(args[3]);
            if (parsed == null || parsed.intValue() < 1 || parsed.intValue() > MAX_COUNT) {
                return CommandSupport.error(sender, "Invalid amount: " + args[3]
                        + " (expected 1.." + MAX_COUNT + ")");
            }
            count = parsed.intValue();
        }
        final Map<Integer, ItemStack> leftover = target.getInventory()
                .addItem(new ItemStack[] {new ItemStack(material, count)});
        int remaining = 0;
        for (final ItemStack rest : leftover.values()) {
            remaining += rest.getAmount();
        }
        final int added = count - remaining;
        if (added <= 0) {
            return CommandSupport.error(sender, "Inventory is full: could not give "
                    + count + " " + material.name().toLowerCase(Locale.ROOT)
                    + " to " + target.getName() + ".");
        }
        CommandSupport.send(sender, "Gave " + added + " "
                + material.name().toLowerCase(Locale.ROOT) + " to " + target.getName()
                + (remaining > 0 ? " (" + remaining + " did not fit; inventory full)" : ""));
        return true;
    }

    // ---------------------------------------------------------------- clear

    private static boolean clear(final CommandSender sender, final String[] args) {
        if (args.length < 2 || args.length > 3) {
            return usage(sender);
        }
        final Player target = resolveTarget(sender, args[1]);
        if (target == null) {
            return false;
        }
        final String slotToken = (args.length == 3) ? args[2] : "mainhand";
        final Integer slot = parseSlot(slotToken);
        if (slot == null) {
            return CommandSupport.error(sender, "Unknown item slot: " + slotToken);
        }
        setSlot(target, slot.intValue(), null);
        CommandSupport.send(sender, "Cleared " + slotName(slotToken) + " of " + target.getName());
        return true;
    }

    // ---------------------------------------------------------------- helpers

    private static Player resolveTarget(final CommandSender sender, final String token) {
        if ("@s".equals(token)) {
            if (!CommandSupport.canUseSelectors(sender)) {
                CommandSupport.error(sender, "You do not have permission to use entity selectors.");
                return null;
            }
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                CommandSupport.error(sender, "No player was found matching @s");
            }
            return self;
        }
        final Player target = CommandSupport.onlinePlayer(sender, token);
        if (target == null) {
            CommandSupport.error(sender, "Player not found: " + token);
        }
        return target;
    }

    private static Material matchMaterial(final String token) {
        try {
            return Material.matchMaterial(token);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 槽位解析：返回 -1 表示主手（EquipmentSlot.HAND，动态选中热键槽）；其余返回 0..40 本地槽号。
     */
    static Integer parseSlot(final String token) {
        final String t = CommandSupport.lower(token);
        switch (t) {
            // 第 137 轮（if items）：兼容 vanilla SlotArgument 名称。
            case "weapon.mainhand":
                return Integer.valueOf(-1);
            case "weapon.offhand":
                return Integer.valueOf(40);
            case "armor.head":
                return Integer.valueOf(39);
            case "armor.chest":
                return Integer.valueOf(38);
            case "armor.legs":
                return Integer.valueOf(37);
            case "armor.feet":
                return Integer.valueOf(36);
            case "mainhand":
            case "hand":
                return Integer.valueOf(-1);
            case "offhand":
                return Integer.valueOf(40);
            case "head":
            case "helmet":
                return Integer.valueOf(39);
            case "chest":
            case "chestplate":
                return Integer.valueOf(38);
            case "legs":
            case "leggings":
                return Integer.valueOf(37);
            case "feet":
            case "boots":
                return Integer.valueOf(36);
            default:
                break;
        }
        if (t.startsWith("hotbar.")) {
            final Integer n = CommandSupport.parseInt(t.substring("hotbar.".length()));
            return (n == null || n.intValue() < 0 || n.intValue() > 8) ? null : n;
        }
        if (t.startsWith("inventory.")) {
            final Integer n = CommandSupport.parseInt(t.substring("inventory.".length()));
            return (n == null || n.intValue() < 0 || n.intValue() > 26)
                    ? null : Integer.valueOf(9 + n.intValue());
        }
        if (t.startsWith("container.")) {
            final Integer n = CommandSupport.parseInt(t.substring("container.".length()));
            return (n == null || n.intValue() < 0 || n.intValue() > 35) ? null : n;
        }
        final Integer raw = CommandSupport.parseInt(t);
        if (raw == null || raw.intValue() < 0 || raw.intValue() > 40) {
            return null;
        }
        return raw;
    }

    static ItemStack getSlot(final Player player, final int slot) {
        final PlayerInventory inv = player.getInventory();
        if (slot < 0) {
            return inv.getItemInMainHand();
        }
        if (slot == 40) {
            return inv.getItemInOffHand();
        }
        return inv.getItem(slot);
    }

    private static void setSlot(final Player player, final int slot, final ItemStack stack) {
        final PlayerInventory inv = player.getInventory();
        if (slot < 0) {
            inv.setItemInMainHand(stack);
        } else if (slot == 40) {
            inv.setItemInOffHand(stack);
        } else {
            inv.setItem(slot, stack);
        }
    }

    private static String slotName(final String token) {
        return CommandSupport.lower(token);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return List.of("replace", "give", "clear");
        }
        if (args.length == 2 && ("give".equalsIgnoreCase(args[0]) || "clear".equalsIgnoreCase(args[0]))) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3 && "replace".equalsIgnoreCase(args[0])) {
            return args.length >= 2 && "entity".equalsIgnoreCase(args[1])
                    ? CommandSupport.tabPlayerTargets(sender) : List.of("entity");
        }
        if (args.length == 4 && "replace".equalsIgnoreCase(args[0])) {
            return List.of("mainhand", "offhand", "head", "chest", "legs", "feet");
        }
        if (args.length == 5 && "replace".equalsIgnoreCase(args[0])) {
            return List.of("with", "from");
        }
        if (args.length == 6 && "replace".equalsIgnoreCase(args[0])) {
            return "with".equalsIgnoreCase(args[4])
                    ? List.of("diamond_sword", "stone", "bread") : List.of("entity");
        }
        return List.of();
    }
}
