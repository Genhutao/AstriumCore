package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * {@code /item ...} —— 读写玩家背包、末影箱与执行维度中已加载的方块容器。
 *
 * <p>支持的真实子命令（当前实现范围，未支持形态明确报 usage/错误）：
 * <ul>
 *   <li>{@code /item replace entity <target> <slot> with <item> [count]}</li>
 *   <li>{@code /item replace block <pos> <slot> with <item> [count]}</li>
 *   <li>{@code /item replace (block <pos>|entity <target>) <slot> from (block <pos>|entity <source>) <slot>}</li>
 *   <li>{@code /item modify (block <pos>|entity <target>) <slot> <modifier>}</li>
 *   <li>{@code /item give <target> <item> [count]}（走 {@code addItem} 真实入包）</li>
 *   <li>{@code /item clear <target> [slot]}（默认 mainhand）</li>
 * </ul>
 *
 * <p>槽位名：{@code mainhand/offhand/head/chest/legs/feet}、{@code hotbar.N}（0-8）、
 * {@code inventory.N}（0-26）、{@code enderchest.N}（0-26）或本地槽号 {@code 0..40}。写入后经背包同步包（0x14）
 * 真实下发；主手/副手读写统一走 {@code EquipmentSlot.HAND/OFF_HAND}。
 *
 * <p>权限：{@code minecraft.command.item}（默认 OP）。
 */
public final class ItemCommand implements BuiltinCommand {

    private static final String USAGE = "/item replace (entity <target>|block <pos>) <slot>"
            + " (with <item> [count]|from (entity <source>|block <pos>) <slot> [modifier])"
            + " | /item modify (entity <target>|block <pos>) <slot> <modifier>"
            + " | /item give <target> <item> [count] | /item clear <target> [slot]";
    private static final List<String> BLOCK_SLOTS = java.util.stream.IntStream.range(0, 27)
            .mapToObj(i -> "container." + i).toList();
    static final List<String> PLAYER_SLOTS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of("mainhand", "offhand", "head", "chest", "legs", "feet",
                    "weapon.mainhand", "weapon.offhand", "armor.head", "armor.chest", "armor.legs",
                    "armor.feet", "hotbar.0", "inventory.0"), EnderSlots.NAMES.stream()).toList();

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
        return "读写玩家背包和容器槽位（replace/from/modify/give/clear）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        try {
            return switch (action) {
                case "replace" -> replace(sender, args);
                case "modify" -> modify(sender, args);
                case "give" -> GiveCommand.give(sender, this, args, 1);
                case "clear" -> clear(sender, args);
                default -> CommandSupport.error(sender, "Unknown item action: " + args[0]
                        + " (expected replace|modify|give|clear)");
            };
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    // ---------------------------------------------------------------- replace

    /** The arguments before with/from have the same shape as a copy source. */
    private record Endpoint(ContainerItems block, List<Player> players, int slot, String label) {
        ItemStack copy() {
            return block == null ? copySlot(players.getFirst(), slot) : block.copyForPlayer(slot);
        }

        int write(final ItemStack source, final ItemModifiers.Operation modifier) {
            if (block != null) {
                block.replaceFromPlayer(slot, modifier == null ? source : modifier.apply(source));
                return 1;
            }
            // Resolve the source once and decode all results before publishing any of them.
            final List<ItemStack> edits = new ArrayList<>(players.size());
            for (int i = 0; i < players.size(); ++i) {
                if (modifier != null) edits.add(modifier.apply(source));
                else edits.add(i == 0 || source == null ? source : source.clone());
            }
            for (int i = 0; i < players.size(); ++i) setSlot(players.get(i), slot, edits.get(i));
            return players.size();
        }

        int modify(final ItemModifiers.Operation modifier) {
            if (block != null) {
                final ItemStack before = block.copyForPlayer(slot);
                if (before == null) return 0;
                final ItemStack after = modifier.apply(before);
                if (before.equals(after)) return 0;
                block.replaceFromPlayer(slot, after);
                return 1;
            }
            record Edit(Player player, ItemStack value) {}
            final List<Edit> edits = new ArrayList<>();
            for (final Player player : players) {
                final ItemStack before = copySlot(player, slot);
                if (before == null) continue;
                final ItemStack after = modifier.apply(before);
                if (!before.equals(after)) edits.add(new Edit(player, after));
            }
            for (final Edit edit : edits) setSlot(edit.player, slot, edit.value);
            return edits.size();
        }
    }

    private static boolean modify(final CommandSender sender, final String[] args) {
        if (args.length < 2) return usage(sender);
        final int width = endpointSize(args[1]);
        if (width == 0 || args.length != width + 2) return usage(sender);
        final Endpoint target = endpoint(sender, args, 1, false);
        final String name = CommandJson.id(args[width + 1], "item modifier");
        final int changed = target.modify(ItemModifiers.compile(sender, name));
        if (changed == 0) return CommandSupport.error(sender, "No items were modified");
        CommandResults.report(changed);
        CommandSupport.send(sender, "Modified " + changed + " item(s) in " + target.label + " using " + name);
        return true;
    }

    private static int endpointSize(final String kind) {
        return switch (CommandSupport.lower(kind)) {
            case "entity" -> 3;
            case "block" -> 5;
            default -> 0;
        };
    }

    private static Endpoint endpoint(final CommandSender sender, final String[] args, final int start,
                                     final boolean source) {
        final String token = args[start + endpointSize(args[start]) - 1];
        if ("entity".equalsIgnoreCase(args[start])) {
            final List<Player> players = CommandSupport.playerTargets(sender, args[start + 1]);
            if (players.isEmpty()) {
                throw new IllegalArgumentException("@s".equals(args[start + 1])
                        ? "No player was found matching @s" : "Player not found: " + args[start + 1]);
            }
            if (source && players.size() != 1) {
                throw new IllegalArgumentException("Only one source player is allowed");
            }
            final Integer slot = parseSlot(token);
            if (slot == null) throw new IllegalArgumentException("Unknown item slot: " + token);
            final String names = players.size() == 1 ? players.getFirst().getName() : players.size() + " players";
            return new Endpoint(null, players, slot, slotName(token) + " of " + names);
        }

        final String name = CommandSupport.lower(token);
        final Integer slot = CommandSupport.parseInt(name.startsWith("container.") ? name.substring(10) : name);
        if (slot == null || slot < 0) throw new IllegalArgumentException("Unknown container slot: " + token);
        final Location position = ExecuteCommand.containerPosition(sender, args, start + 1);
        final World world = CommandSupport.world(sender);
        if (world == null) throw new IllegalArgumentException("No world is available.");
        final int x = position.getBlockX(), y = position.getBlockY(), z = position.getBlockZ();
        final ContainerItems block = ContainerItems.open(ExecuteCommand.commandDimension(sender), x, y, z);
        block.checkSlot(slot);
        return new Endpoint(block, List.of(), slot, "container." + slot + " of block "
                + x + ", " + y + ", " + z);
    }

    private static boolean replace(final CommandSender sender, final String[] args) {
        if (args.length < 2) return usage(sender);
        final int width = endpointSize(args[1]);
        final int mode = 1 + width;
        if (width == 0 || args.length < mode + 2) return usage(sender);
        final Endpoint target = endpoint(sender, args, 1, false);
        final String description;
        final int changed;
        if ("with".equalsIgnoreCase(args[mode])) {
            final ItemArgument.Input input = ItemArgument.input(args, mode + 1);
            if (input == null) return usage(sender);
            final ItemStack stack = ItemArgument.parse(input.item(), true);
            final int amount = input.count(stack == null ? 1 : Math.min(64, stack.getMaxStackSize()));
            if (stack != null) stack.setAmount(amount);
            changed = target.write(stack, null);
            description = stack == null ? "air" : amount + " " + ItemArgument.display(stack);
        } else if ("from".equalsIgnoreCase(args[mode])) {
            final int sourceAt = mode + 1;
            final int sourceWidth = endpointSize(args[sourceAt]);
            final int modifierAt = sourceAt + sourceWidth;
            if (sourceWidth == 0 || args.length < modifierAt || args.length > modifierAt + 1) return usage(sender);
            final Endpoint source = endpoint(sender, args, sourceAt, true);
            final ItemModifiers.Operation modifier = args.length > modifierAt
                    ? ItemModifiers.compile(sender, args[modifierAt]) : null;
            if (target.block != null && source.block != null && modifier == null) {
                target.block.copyFromBlock(target.slot, source.block, source.slot);
                changed = 1;
            } else {
                changed = target.write(source.copy(), modifier);
            }
            description = source.label;
        } else {
            throw new IllegalArgumentException("Unknown item replace mode: " + args[mode]
                    + " (expected with|from)");
        }
        CommandResults.report(changed);
        CommandSupport.send(sender, "Replaced " + target.label + " with " + description);
        return true;
    }

    // ---------------------------------------------------------------- clear

    private static boolean clear(final CommandSender sender, final String[] args) {
        if (args.length < 2 || args.length > 3) {
            return usage(sender);
        }
        final List<Player> targets = CommandSupport.playerTargets(sender, args[1]);
        if (targets.isEmpty()) return CommandSupport.error(sender, "Player not found: " + args[1]);
        final String slotToken = (args.length == 3) ? args[2] : "mainhand";
        final Integer slot = parseSlot(slotToken);
        if (slot == null) {
            return CommandSupport.error(sender, "Unknown item slot: " + slotToken);
        }
        for (final Player target : targets) setSlot(target, slot.intValue(), null);
        CommandResults.report(targets.size());
        final String who = targets.size() == 1 ? targets.getFirst().getName() : targets.size() + " players";
        CommandSupport.send(sender, "Cleared " + slotName(slotToken) + " of " + who);
        return true;
    }

    // ---------------------------------------------------------------- helpers

    /**
     * 槽位解析：返回 -1 表示主手（EquipmentSlot.HAND，动态选中热键槽）；常规背包为 0..40，末影箱虚拟槽为 200..226。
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
        if (t.startsWith(EnderSlots.PREFIX)) return EnderSlots.parse(t);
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

    static PlayerInventoryImpl.CommandItem viewSlot(final Player player, final int slot) {
        final PlayerInventory inv = player.getInventory();
        if (inv instanceof PlayerInventoryImpl impl) return impl.commandItem(slot);
        final ItemStack item = unownedSlot(inv, slot);
        if (item == null || item.isEmpty()) return null;
        return new PlayerInventoryImpl.CommandItem(item.isModItem() ? item.getModItemId()
                : item.getType().getKey().toString(), item.getAmount());
    }

    static ItemStack copySlot(final Player player, final int slot) {
        if (EnderSlots.contains(slot)) return EnderSlots.copy(player, slot);
        final PlayerInventory inv = player.getInventory();
        if (inv instanceof PlayerInventoryImpl impl) return impl.copyForCommand(slot);
        final ItemStack item = unownedSlot(inv, slot);
        return item == null || item.isEmpty() ? null : item.clone();
    }

    private static ItemStack unownedSlot(final PlayerInventory inv, final int slot) {
        if (slot == -1) return inv.getItemInMainHand();
        if (slot == 40) return inv.getItemInOffHand();
        return inv.getItem(slot);
    }

    /** Caller relinquishes ownership of this newly created or independently cloned stack. */
    static void setSlot(final Player player, final int slot, final ItemStack stack) {
        if (EnderSlots.contains(slot)) {
            EnderSlots.replace(player, slot, 1, stack == null ? List.of() : List.of(stack));
            return;
        }
        final PlayerInventory inv = player.getInventory();
        if (inv instanceof PlayerInventoryImpl impl) {
            synchronized (impl) {
                impl.setVerifiedItem(slot == -1 ? impl.getHeldItemSlot() : slot, stack);
            }
        } else if (slot == -1) {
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
            return List.of("replace", "modify", "give", "clear");
        }
        if (args.length == 2 && ("give".equalsIgnoreCase(args[0]) || "clear".equalsIgnoreCase(args[0]))) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3 && "clear".equalsIgnoreCase(args[0])) return PLAYER_SLOTS;
        final boolean modify = "modify".equalsIgnoreCase(args[0]);
        if (!modify && !"replace".equalsIgnoreCase(args[0])) return List.of();
        if (args.length == 2) return List.of("entity", "block");
        final int width = endpointSize(args[1]);
        if (width == 0) return List.of();
        final int mode = width + 1;
        if (args.length <= mode) return endpointSuggestions(sender, args, 1);
        if (modify) return args.length == mode + 1 ? ItemModifiers.ids() : List.of();
        if (args.length == mode + 1) return List.of("with", "from");
        if ("with".equalsIgnoreCase(args[mode])) {
            return args.length == mode + 2 ? List.of("diamond_sword", "stone", "bread", "air") : List.of();
        }
        if (!"from".equalsIgnoreCase(args[mode])) return List.of();
        if (args.length == mode + 2) return List.of("entity", "block");
        final int sourceWidth = endpointSize(args[mode + 1]);
        if (sourceWidth > 0 && args.length == mode + sourceWidth + 2) return ItemModifiers.ids();
        return endpointSuggestions(sender, args, mode + 1);
    }

    private static List<String> endpointSuggestions(final CommandSender sender, final String[] args,
                                                    final int start) {
        final int width = endpointSize(args[start]);
        final int length = args.length - start;
        if (width == 0 || length > width) return List.of();
        if (width == 5) return length == 5 ? BLOCK_SLOTS : List.of("~");
        return length == 3 ? PLAYER_SLOTS : CommandSupport.tabPlayerTargets(sender);
    }
}
