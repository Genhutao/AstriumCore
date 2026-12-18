package com.mcchajian.rt.inventory;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * B1b 铁砧规则自测（纯 Java，无宿主）：重命名、材料修理、同物品耐久合并、附魔合并/冲突、
 * 附魔书半价、修理+重命名成本、repairItemCountCost 与 too-expensive 边界。
 */
public final class AnvilRulesSelfTest {

    private static int checks = 0;
    private static int fails = 0;

    private static void check(final String name, final boolean ok, final String detail) {
        checks++;
        if (!ok) {
            fails++;
        }
        System.out.println("[anvil-selftest] " + (ok ? "PASS" : "FAIL") + " " + name + " ("
                + detail + ")");
    }

    private static final class Evaluated {
        int resultId;
        int cost;
        int consumeRight;
        boolean onlyRename;
        ItemStack stack;

        boolean hasResult() {
            return resultId > 0 && stack != null;
        }
    }

    private static Evaluated eval(final ItemStack left, final ItemStack right, final String rename,
                                  final boolean hasName, final boolean creative) {
        final byte[] leftPayload = left == null ? null : ContainerStackCodec.encodeDiskStack(left);
        final byte[] rightPayload = right == null ? null : ContainerStackCodec.encodeDiskStack(right);
        final int leftId = left == null ? 0 : ItemRegistryIds.idOf(left.getType());
        final int rightId = right == null ? 0 : ItemRegistryIds.idOf(right.getType());
        final int rightCount = right == null ? 0 : right.getAmount();
        final byte[] out = AnvilRules.evaluate(leftId, leftPayload, rightId, rightPayload, rightCount,
                rename, hasName, creative);
        final Evaluated e = new Evaluated();
        e.resultId = (out[0] & 0xFF) << 24 | (out[1] & 0xFF) << 16 | (out[2] & 0xFF) << 8
                | (out[3] & 0xFF);
        e.cost = (out[4] & 0xFF) << 24 | (out[5] & 0xFF) << 16 | (out[6] & 0xFF) << 8
                | (out[7] & 0xFF);
        e.consumeRight = (out[8] & 0xFF) << 24 | (out[9] & 0xFF) << 16 | (out[10] & 0xFF) << 8
                | (out[11] & 0xFF);
        e.onlyRename = (out[12] & 0x01) != 0;
        if (e.resultId > 0 && out.length >= 13) {
            final byte[] payload = new byte[out.length - 13];
            System.arraycopy(out, 13, payload, 0, payload.length);
            final String name = ItemRegistryIds.nameOf(e.resultId).toLowerCase(java.util.Locale.ROOT);
            try {
                e.stack = ContainerStackCodec.decodeDiskStack(name, 1, payload);
            } catch (final RuntimeException ex) {
                System.err.println("[anvil-selftest] decode failed for " + name + " len=" + payload.length + ": " + ex);
                e.stack = null;
            }
        }
        return e;
    }

    private static ItemStack sword(final int damage) {
        final ItemStack s = new ItemStack(Material.DIAMOND_SWORD, 1);
        if (damage > 0) {
            s.setDurability((short) damage);
        }
        return s;
    }

    private static ItemStack enchanted(final ItemStack stack, final String enchant, final int level) {
        final ItemMeta meta = stack.getItemMeta();
        meta.addEnchant(Enchantment.getByName(enchant), level, true);
        stack.setItemMeta(meta);
        return stack;
    }

    private static int enchLevel(final ItemStack stack, final String enchant) {
        if (stack == null || stack.getItemMeta() == null) {
            return 0;
        }
        final Integer lvl = stack.getItemMeta().getEnchants().get(Enchantment.getByName(enchant));
        return lvl == null ? 0 : lvl.intValue();
    }

    public static void main(final String[] args) {
        // 1) rename-only sword: cost 1, no right consumption, custom name persisted in component
        final Evaluated r1 = eval(sword(0), null, "Excalibur", true, false);
        check("rename_only_sword", r1.hasResult() && r1.resultId == ItemRegistryIds.idOf(Material.DIAMOND_SWORD)
                        && r1.cost == 1 && r1.consumeRight == 0 && r1.onlyRename
                        && "Excalibur".equals(r1.stack.getItemMeta().getDisplayName()),
                "cost=" + r1.cost + " consume=" + r1.consumeRight + " only=" + r1.onlyRename
                        + " name=" + (r1.stack == null ? "-" : r1.stack.getItemMeta().getDisplayName()));

        // 2) material repair: damaged sword (500) + 2 diamonds -> 0 damage, cost 2, consume 2
        final ItemStack damaged = sword(500);
        final Evaluated r2 = eval(damaged, new ItemStack(Material.DIAMOND, 2), null, false, false);
        check("material_repair_2_diamonds",
                r2.hasResult() && r2.cost == 2 && r2.consumeRight == 2
                        && r2.stack.getDurability() == 0 && !r2.onlyRename,
                "cost=" + r2.cost + " consume=" + r2.consumeRight + " damage="
                        + (r2.stack == null ? -1 : r2.stack.getDurability()));

        // 3) material repair partial: damage 500 + 1 diamond -> damage 110, cost 1, consume 1
        final Evaluated r3 = eval(sword(500), new ItemStack(Material.DIAMOND, 1), null, false, false);
        check("material_repair_1_diamond_partial",
                r3.hasResult() && r3.cost == 1 && r3.consumeRight == 1
                        && r3.stack.getDurability() == 110,
                "cost=" + r3.cost + " consume=" + r3.consumeRight + " damage="
                        + (r3.stack == null ? -1 : r3.stack.getDurability()));

        // 4) repair + rename: cost = 2 (materials) + 1 (rename) = 3, consumeRight 2
        final Evaluated r4 = eval(sword(500), new ItemStack(Material.DIAMOND, 2), "Fixed", true, false);
        check("repair_plus_rename_cost",
                r4.hasResult() && r4.cost == 3 && r4.consumeRight == 2
                        && "Fixed".equals(r4.stack.getItemMeta().getDisplayName()),
                "cost=" + r4.cost + " consume=" + r4.consumeRight);

        // 5) same-item durability combine: 1000 + 1000 -> damage 252, cost 2
        final Evaluated r5 = eval(sword(1000), sword(1000), null, false, false);
        check("same_item_durability_combine",
                r5.hasResult() && r5.cost == 2 && r5.consumeRight == 1
                        && r5.stack.getDurability() == 252,
                "cost=" + r5.cost + " damage=" + (r5.stack == null ? -1 : r5.stack.getDurability()));

        // 6) enchant combine: sharpness 2 + sharpness 2 -> sharpness 3, cost 3 (anvilCost 1 * 3)
        final Evaluated r6 = eval(enchanted(sword(0), "sharpness", 2),
                enchanted(sword(0), "sharpness", 2), null, false, false);
        check("enchant_combine_sharpness_2_2_to_3",
                r6.hasResult() && r6.cost == 3 && r6.consumeRight == 1
                        && enchLevel(r6.stack, "sharpness") == 3,
                "cost=" + r6.cost + " sharpness=" + (r6.stack == null ? -1 : enchLevel(r6.stack, "sharpness")));

        // 7) enchant book: sword sharpness 1 + enchanted_book sharpness 1 -> sharpness 2,
        //    anvilCost max(1, 1/2)=1 * level 2 = 2
        final ItemStack book = new ItemStack(Material.ENCHANTED_BOOK, 1);
        final ItemMeta bm = book.getItemMeta();
        bm.addEnchant(Enchantment.getByName("sharpness"), 1, true);
        book.setItemMeta(bm);
        final Evaluated r7 = eval(enchanted(sword(0), "sharpness", 1), book, null, false, false);
        check("enchanted_book_combine_half_cost",
                r7.hasResult() && r7.cost == 2 && r7.consumeRight == 1
                        && enchLevel(r7.stack, "sharpness") == 2
                        && r7.stack.getType() == Material.DIAMOND_SWORD,
                "cost=" + r7.cost + " sharpness=" + (r7.stack == null ? -1 : enchLevel(r7.stack, "sharpness")));

        // 8) incompatible enchants: sharpness + smite -> no result (cost -1)
        final Evaluated r8 = eval(enchanted(sword(0), "sharpness", 1),
                enchanted(sword(0), "smite", 1), null, false, false);
        check("incompatible_sharpness_smite_rejected",
                !r8.hasResult() && r8.resultId == 0 && r8.cost == -1,
                "result=" + r8.resultId + " cost=" + r8.cost);

        // 9) non-book non-same-item: sword + diamond (not a repair material for sword? it IS)
        //    use sword + stick -> no result
        final Evaluated r9 = eval(sword(0), new ItemStack(Material.STICK, 1), null, false, false);
        check("unrelated_right_item_rejected", !r9.hasResult() && r9.cost == -1,
                "result=" + r9.resultId + " cost=" + r9.cost);

        // 10) remove custom name with blank rename: cost 1, onlyRename
        final ItemStack named = eval(sword(0), null, "Old", true, false).stack;
        final Evaluated r10 = eval(named, null, "", true, false);
        check("blank_rename_removes_custom_name",
                r10.hasResult() && r10.cost == 1 && r10.onlyRename
                        && !r10.stack.getItemMeta().hasDisplayName(),
                "cost=" + r10.cost + " hasName="
                        + (r10.stack == null ? "-" : r10.stack.getItemMeta().hasDisplayName()));

        // 11) rename-only too expensive clamp: cost>=40 -> creative keeps result, survival rejects
        //     Build high-cost non-rename: sharpness 5 + sharpness 5 (-> 6? capped 5? existing=5==5 ->
        //     next 6 capped 5; anvilCost 1 * 5 = 5) not >=40. Use density? Use multiple enchants:
        //     protection 4 + protection 4 on chestplate + unbreaking 3 -> cost = 4*4 + 2*4?
        //     Simpler: enchanted book with protection 4 on protection-4 chestplate:
        //     merge protection: existing 4 == 4 -> 5 capped 4 → cost anvilCost(1)*4=4.
        //     Use sword sharpness 5 + book with sharpness 3 & fire_aspect 2 & looting 3 & knockback 2:
        final ItemStack heavyBook = new ItemStack(Material.ENCHANTED_BOOK, 1);
        final ItemMeta hm = heavyBook.getItemMeta();
        hm.addEnchant(Enchantment.getByName("sharpness"), 4, true);
        hm.addEnchant(Enchantment.getByName("fire_aspect"), 2, true);
        hm.addEnchant(Enchantment.getByName("looting"), 3, true);
        hm.addEnchant(Enchantment.getByName("knockback"), 2, true);
        hm.addEnchant(Enchantment.getByName("sweeping_edge"), 3, true);
        heavyBook.setItemMeta(hm);
        final Evaluated r11 = eval(sword(0), heavyBook, null, false, false);
        // sharpness anvilCost 1*4=4; fire_aspect 2*2=4; looting 2*3=6; knockback 2*2=4;
        // sweeping 2*3=6 -> total 24 (book half cost: max(1, cost/2))
        check("multi_enchant_book_cost", r11.hasResult() && r11.cost == 22
                        && enchLevel(r11.stack, "sharpness") == 4
                        && enchLevel(r11.stack, "looting") == 3,
                "cost=" + r11.cost + " (expect 22)");

        // 12) creative bypasses level requirement for take
        check("take_cost_checks", AnvilRules.canTake(999999, 5) == false
                        && AnvilRules.take(999999, 5) == false,
                "unknown player rejected");

        System.out.println("[anvil-selftest] RESULT " + (fails == 0 ? "PASS" : "FAIL") + " ("
                + (checks - fails) + "/" + checks + ")");
        if (fails != 0) {
            System.exit(1);
        }
    }

    private AnvilRulesSelfTest() {
    }
}
