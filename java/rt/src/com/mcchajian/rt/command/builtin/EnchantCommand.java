package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.inventory.ItemRegistryIds;

/**
 * {@code /enchant <player> <enchantment> [level]} —— 给玩家主手物品附魔。
 *
 * <p><b>真实数据源</b>：
 * <ul>
 *   <li>附魔注册表 = {@link Enchantment#values()}（43 条真实 1.21.11 附魔，
 *       {@link Enchantment#getByName} 解析 key/legacy 名；{@link Enchantment#getMaxLevel()}
 *       为真实最大等级）；</li>
 *   <li>物品兼容性（supported_items）与互斥（exclusive_set）= {@link EnchantmentCompatData}
 *       （由 {@code reference/mcdata/enchantments_full.json} 生成的真实注册表数据）；
 *       判定逻辑对齐 vanilla {@code EnchantCommand}：主手物品必须被该附魔支持；
 *       已带同名附魔或与现有附魔互斥 → 不可应用；</li>
 *   <li>写入 = {@link ItemStack#addUnsafeEnchantment} + 写回主手槽（{@code ItemMetaImpl}
 *       真实附魔组件；命令成功后 native 侧按背包差分下发 0x14 Container Set Slot）。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：附魔的<b>玩法效果</b>（伤害/耐久/时运掉落等）由各玩法子系统决定，
 * 本运行时当前只落地附魔数据组件与客户端同步；本命令不伪造玩法加成。
 *
 * <p>权限：{@code minecraft.command.enchant}（默认 OP；vanilla 权限等级 2）。
 */
public final class EnchantCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "enchant";
    }

    @Override
    public String permission() {
        return "minecraft.command.enchant";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/enchant <player> <enchantment> [level]";
    }

    @Override
    public String description() {
        return "给玩家主手物品附魔（真实附魔注册表 + 物品兼容/互斥数据）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final Enchantment enchantment = resolveEnchantment(args[1]);
        if (enchantment == null) {
            return CommandSupport.error(sender, "Unknown enchantment: " + args[1]);
        }
        final int maxLevel = enchantment.getMaxLevel();
        int level = 1;
        if (args.length == 3) {
            final Integer parsed = CommandSupport.parseInt(args[2]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid enchantment level: " + args[2]);
            }
            level = parsed.intValue();
        }
        if (level < 1) {
            return CommandSupport.error(sender, "Invalid enchantment level: " + level
                    + " (expected 1.." + maxLevel + ")");
        }
        if (level > maxLevel) {
            return CommandSupport.error(sender, level + " is higher than the maximum level of "
                    + maxLevel + " supported by that enchantment");
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[0]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "Player not found: " + args[0]);
        }
        int applied = 0;
        String firstError = null;
        for (final Player target : targets) {
            // Read, validate and publish the selected slot under one inventory lock.
            // A rejected enchantment must not expose the original stack to Bukkit callers.
            synchronized (target.getInventory()) {
                final ItemStack item;
                try {
                    item = ItemCommand.copySlot(target, -1);
                } catch (final IllegalArgumentException ex) {
                    if (firstError == null) firstError = ex.getMessage();
                    continue;
                }
                if (item == null || item.isEmpty() || item.getType() == Material.AIR
                        || item.getAmount() <= 0) {
                    if (firstError == null) {
                        firstError = target.getName() + " is not holding any item";
                    }
                    continue;
                }
                final String itemId = itemId(item.getType());
                if (!EnchantmentCompatData.supports(enchantment.getName(), itemId)
                        || conflictsWithExisting(item, enchantment)) {
                    if (firstError == null) {
                        firstError = itemId + " cannot support that enchantment";
                    }
                    continue;
                }
                item.addUnsafeEnchantment(enchantment, level);
                ItemCommand.setSlot(target, -1, item);
            }
            applied++;
        }
        if (applied == 0) {
            if (targets.size() == 1 && firstError != null) {
                return CommandSupport.error(sender, firstError);
            }
            return CommandSupport.error(sender, "Nothing changed. Targets either have no item in "
                    + "their hands or the enchantment could not be applied");
        }
        final String fullName = fullName(enchantment, level);
        if (targets.size() == 1) {
            CommandSupport.send(sender, "Applied enchantment " + fullName + " to "
                    + targets.get(0).getName() + "'s item");
        } else {
            CommandSupport.send(sender, "Applied enchantment " + fullName + " to "
                    + applied + " entities");
        }
        return true;
    }

    /** vanilla 兼容性：已带同名附魔或任一现有附魔互斥 → 不可应用。 */
    private static boolean conflictsWithExisting(final ItemStack item,
                                                 final Enchantment enchantment) {
        final Map<Enchantment, Integer> existing = item.getEnchantments();
        if (existing == null || existing.isEmpty()) {
            return false;
        }
        for (final Enchantment other : existing.keySet()) {
            if (other == null) {
                continue;
            }
            if (other == enchantment) {
                return true; // vanilla areCompatible 对同名附魔返回 false（EnchantCommand 语义）
            }
            if (EnchantmentCompatData.conflicts(enchantment.getName(), other.getName())
                    || EnchantmentCompatData.conflicts(other.getName(), enchantment.getName())) {
                return true;
            }
        }
        return false;
    }

    static Enchantment resolveEnchantment(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String token = raw.toLowerCase(Locale.ENGLISH);
        if (token.startsWith("minecraft:")) {
            token = token.substring("minecraft:".length());
        }
        try {
            final Enchantment direct = Enchantment.getByName(token);
            if (direct != null) {
                return direct;
            }
            // legacy 大写常量名（如 DAMAGE_ALL）
            return Enchantment.getByName(raw);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    /** 物品的注册表 item id（小写、无命名空间；数据表/附魔兼容判定用同一口径）。 */
    private static String itemId(final Material material) {
        if (material == null) {
            return "";
        }
        try {
            final int id = ItemRegistryIds.idOf(material);
            if (id > 0) {
                final String name = ItemRegistryIds.nameOf(id);
                if (!name.isEmpty()) {
                    return name.toLowerCase(Locale.ROOT);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 回退 Material 名
        }
        return material.name().toLowerCase(Locale.ROOT);
    }

    /** vanilla 风格附魔全名：key path + 罗马数字等级（仅 1 级且最大等级也为 1 时省略等级）。 */
    private static String fullName(final Enchantment enchantment, final int level) {
        final String base = enchantment.getName();
        if (level == 1 && enchantment.getMaxLevel() == 1) {
            return base;
        }
        return base + " " + roman(level);
    }

    private static String roman(final int value) {
        if (value <= 0 || value >= 4000) {
            return Integer.toString(value);
        }
        final int[] numbers = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        final String[] symbols = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        final StringBuilder sb = new StringBuilder();
        int remaining = value;
        for (int i = 0; i < numbers.length; i++) {
            while (remaining >= numbers[i]) {
                remaining -= numbers[i];
                sb.append(symbols[i]);
            }
        }
        return sb.toString();
    }

    private static List<String> enchantmentNames() {
        final List<String> names = new ArrayList<>();
        for (final Enchantment enchantment : Enchantment.values()) {
            if (enchantment != null && enchantment.getName() != null) {
                names.add(enchantment.getName());
            }
        }
        names.sort(String::compareTo);
        return names;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 2) {
            return enchantmentNames();
        }
        return List.of();
    }
}
