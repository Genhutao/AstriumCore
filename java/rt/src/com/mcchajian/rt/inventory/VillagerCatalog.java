package com.mcchajian.rt.inventory;

import static org.bukkit.Material.*;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/** Server trade pools. Each row is constructed with fresh stacks when unlocked. */
final class VillagerCatalog {
    private VillagerCatalog() {}

    static int threshold(int level) {
        return switch (level) {
            case 1 -> 10;
            case 2 -> 70;
            case 3 -> 150;
            case 4 -> 250;
            default -> Integer.MAX_VALUE;
        };
    }

    private static MerchantRecipe deal(ItemStack cost, ItemStack result, int uses, int xp, float rate) {
        var offer = new MerchantRecipe(result, 0, uses, true, xp, rate);
        offer.addIngredient(cost);
        return offer;
    }
    private static MerchantRecipe buy(Material item, int count, int xp) {
        return deal(new ItemStack(item, count), new ItemStack(EMERALD), 16, xp, .05f);
    }
    private static MerchantRecipe sell(int price, Material item, int count, int xp) {
        return deal(new ItemStack(EMERALD, price), new ItemStack(item, count), 12, xp, .05f);
    }
    private static MerchantRecipe gear(int price, Material item, Enchantment enchantment, int level) {
        ItemStack output = new ItemStack(item);
        output.addUnsafeEnchantment(enchantment, level);
        return deal(new ItemStack(EMERALD, price), output, 3, 15, .2f);
    }
    private static MerchantRecipe tome(int price, Enchantment enchantment, int level, int xp) {
        var book = new ItemStack(ENCHANTED_BOOK);
        var meta = (EnchantmentStorageMeta) book.getItemMeta();
        meta.addStoredEnchant(enchantment, level, true);
        book.setItemMeta(meta);
        var offer = deal(new ItemStack(EMERALD, price), book, 12, xp, .2f);
        offer.addIngredient(new ItemStack(BOOK));
        return offer;
    }
    private static MerchantRecipe convert(int price, Material input, int cost, Material item, int amount, int xp) {
        var offer = sell(price, item, amount, xp);
        offer.addIngredient(new ItemStack(input, cost));
        return offer;
    }

    static List<MerchantRecipe> pool(Villager.Profession job, int level, UUID id) {
        if (level < 1 || level > 5) throw new IllegalArgumentException("Villager level");
        int variation = Math.floorMod(id.hashCode(), 3);
        return switch (job.name()) {
            case "FARMER" -> switch (level) {
                case 1 -> List.of(buy(WHEAT, 20, 2), sell(1, BREAD, 6, 1), buy(CARROT, 22, 2), buy(POTATO, 26, 2));
                case 2 -> List.of(buy(PUMPKIN, 6, 10), sell(1, APPLE, 4, 5), sell(1, PUMPKIN_PIE, 4, 5));
                case 3 -> List.of(buy(MELON, 4, 20), sell(3, COOKIE, 18, 10));
                case 4 -> List.of(sell(1, CAKE, 1, 15), sell(1, MUSHROOM_STEW, 1, 15));
                default -> List.of(sell(3, GOLDEN_CARROT, 3, 30), sell(4, GLISTERING_MELON_SLICE, 3, 30));
            };
            case "LIBRARIAN" -> switch (level) {
                case 1 -> List.of(buy(PAPER, 24, 2), variation == 0 ? tome(15, Enchantment.MENDING, 1, 1)
                        : tome(10, Enchantment.UNBREAKING, 2, 1), sell(9, BOOKSHELF, 1, 1));
                case 2 -> List.of(buy(BOOK, 4, 10), sell(1, LANTERN, 1, 5), tome(12, Enchantment.POWER, 2, 5));
                case 3 -> List.of(buy(INK_SAC, 5, 20), sell(1, GLASS, 4, 10));
                case 4 -> List.of(tome(30, Enchantment.EFFICIENCY, 4, 15), sell(4, COMPASS, 1, 15));
                default -> List.of(sell(20, NAME_TAG, 1, 30), tome(24, Enchantment.MENDING, 1, 30));
            };
            case "FLETCHER" -> switch (level) {
                case 1 -> List.of(buy(STICK, 32, 2), sell(1, ARROW, 16, 1), convert(1, GRAVEL, 10, FLINT, 10, 1));
                case 2 -> List.of(buy(FLINT, 26, 10), sell(2, BOW, 1, 5));
                case 3 -> List.of(buy(STRING, 14, 20), sell(3, CROSSBOW, 1, 10));
                case 4 -> List.of(buy(FEATHER, 24, 30), gear(14, BOW, Enchantment.POWER, 3));
                default -> List.of(gear(18, CROSSBOW, Enchantment.QUICK_CHARGE, 2), sell(2, SPECTRAL_ARROW, 8, 30));
            };
            case "ARMORER" -> switch (level) {
                case 1 -> List.of(buy(COAL, 15, 2), sell(5, IRON_HELMET, 1, 1), sell(9, IRON_CHESTPLATE, 1, 1));
                case 2 -> List.of(buy(IRON_INGOT, 4, 10), sell(1, CHAINMAIL_BOOTS, 1, 5));
                case 3 -> List.of(buy(LAVA_BUCKET, 1, 20), sell(5, SHIELD, 1, 10), buy(DIAMOND, 1, 20));
                case 4 -> List.of(gear(20, DIAMOND_LEGGINGS, Enchantment.PROTECTION, 2),
                        gear(14, DIAMOND_BOOTS, Enchantment.FEATHER_FALLING, 2));
                default -> List.of(gear(24, DIAMOND_CHESTPLATE, Enchantment.PROTECTION, 3),
                        gear(16, DIAMOND_HELMET, Enchantment.UNBREAKING, 2));
            };
            case "TOOLSMITH" -> switch (level) {
                case 1 -> List.of(buy(COAL, 15, 2), sell(1, STONE_PICKAXE, 1, 1), sell(1, STONE_AXE, 1, 1));
                case 2 -> List.of(buy(IRON_INGOT, 4, 10), sell(36, BELL, 1, 5));
                case 3 -> List.of(buy(FLINT, 30, 20), gear(10, IRON_PICKAXE, Enchantment.EFFICIENCY, 2));
                case 4 -> List.of(buy(DIAMOND, 1, 30), gear(15, DIAMOND_SHOVEL, Enchantment.UNBREAKING, 2));
                default -> List.of(gear(22, DIAMOND_PICKAXE, Enchantment.EFFICIENCY, 3),
                        gear(18, DIAMOND_AXE, Enchantment.EFFICIENCY, 2));
            };
            case "WEAPONSMITH" -> switch (level) {
                case 1 -> List.of(buy(COAL, 15, 2), sell(3, IRON_AXE, 1, 1), gear(10, IRON_SWORD, Enchantment.SHARPNESS, 2));
                case 2 -> List.of(buy(IRON_INGOT, 4, 10), sell(36, BELL, 1, 5));
                case 3 -> List.of(buy(FLINT, 24, 20), sell(6, IRON_SWORD, 1, 10));
                case 4 -> List.of(buy(DIAMOND, 1, 30), gear(17, DIAMOND_AXE, Enchantment.SHARPNESS, 2));
                default -> List.of(gear(23, DIAMOND_SWORD, Enchantment.SHARPNESS, 3),
                        gear(13, IRON_AXE, Enchantment.UNBREAKING, 3));
            };
            case "BUTCHER" -> switch (level) {
                case 1 -> List.of(buy(CHICKEN, 14, 2), buy(PORKCHOP, 7, 2), sell(1, RABBIT_STEW, 1, 1));
                case 2 -> List.of(buy(COAL, 15, 10), sell(1, COOKED_PORKCHOP, 5, 5));
                case 3 -> List.of(buy(BEEF, 10, 20), buy(MUTTON, 7, 20));
                case 4 -> List.of(buy(DRIED_KELP_BLOCK, 10, 30), sell(1, COOKED_BEEF, 4, 15));
                default -> List.of(buy(SWEET_BERRIES, 10, 30), sell(1, COOKED_CHICKEN, 8, 30));
            };
            case "CARTOGRAPHER" -> switch (level) {
                case 1 -> List.of(buy(PAPER, 24, 2), sell(7, MAP, 1, 1));
                case 2 -> List.of(buy(GLASS_PANE, 11, 10), sell(4, COMPASS, 1, 5));
                case 3 -> List.of(buy(COMPASS, 1, 20), sell(3, ITEM_FRAME, 1, 10));
                case 4 -> List.of(sell(3, WHITE_BANNER, 1, 15), sell(3, BLUE_BANNER, 1, 15));
                default -> List.of(sell(8, GLOBE_BANNER_PATTERN, 1, 30), sell(5, GLOW_ITEM_FRAME, 1, 30));
            };
            case "CLERIC" -> switch (level) {
                case 1 -> List.of(buy(ROTTEN_FLESH, 32, 2), sell(1, REDSTONE, 2, 1));
                case 2 -> List.of(buy(GOLD_INGOT, 3, 10), sell(1, LAPIS_LAZULI, 1, 5));
                case 3 -> List.of(buy(RABBIT_FOOT, 2, 20), sell(4, GLOWSTONE, 1, 10));
                case 4 -> List.of(buy(GLASS_BOTTLE, 9, 30), sell(5, ENDER_PEARL, 1, 15));
                default -> List.of(buy(NETHER_WART, 22, 30), sell(3, EXPERIENCE_BOTTLE, 1, 30));
            };
            case "FISHERMAN" -> switch (level) {
                case 1 -> List.of(buy(STRING, 20, 2), convert(1, COD, 6, COOKED_COD, 6, 1), buy(COAL, 10, 2));
                case 2 -> List.of(buy(COD, 15, 10), convert(1, SALMON, 6, COOKED_SALMON, 6, 5));
                case 3 -> List.of(buy(SALMON, 13, 20), gear(12, FISHING_ROD, Enchantment.LURE, 2));
                case 4 -> List.of(buy(TROPICAL_FISH, 6, 30), sell(1, CAMPFIRE, 1, 15));
                default -> List.of(buy(PUFFERFISH, 4, 30), buy(OAK_BOAT, 1, 30));
            };
            case "LEATHERWORKER" -> switch (level) {
                case 1 -> List.of(buy(LEATHER, 6, 2), sell(3, LEATHER_LEGGINGS, 1, 1));
                case 2 -> List.of(buy(FLINT, 26, 10), sell(5, LEATHER_CHESTPLATE, 1, 5));
                case 3 -> List.of(buy(RABBIT_HIDE, 9, 20), sell(2, LEATHER_BOOTS, 1, 10));
                case 4 -> List.of(buy(TURTLE_SCUTE, 4, 30), sell(6, LEATHER_HORSE_ARMOR, 1, 15));
                default -> List.of(sell(6, SADDLE, 1, 30), sell(3, LEATHER_HELMET, 1, 30));
            };
            case "MASON" -> switch (level) {
                case 1 -> List.of(buy(CLAY_BALL, 10, 2), sell(1, BRICK, 10, 1));
                case 2 -> List.of(buy(STONE, 20, 10), sell(1, CHISELED_STONE_BRICKS, 4, 5));
                case 3 -> List.of(buy(GRANITE, 16, 20), sell(1, POLISHED_ANDESITE, 4, 10));
                case 4 -> List.of(buy(QUARTZ, 12, 30), sell(1, WHITE_TERRACOTTA, 1, 15));
                default -> List.of(sell(1, QUARTZ_PILLAR, 1, 30), sell(1, QUARTZ_BLOCK, 1, 30));
            };
            case "SHEPHERD" -> switch (level) {
                case 1 -> List.of(buy(WHITE_WOOL, 18, 2), sell(2, SHEARS, 1, 1), buy(BROWN_WOOL, 18, 2));
                case 2 -> List.of(buy(BLACK_DYE, 12, 10), sell(1, WHITE_WOOL, 1, 5));
                case 3 -> List.of(buy(RED_DYE, 12, 20), sell(3, RED_BED, 1, 10));
                case 4 -> List.of(buy(BLUE_DYE, 12, 30), sell(3, GREEN_BANNER, 1, 15));
                default -> List.of(sell(2, PAINTING, 3, 30), sell(1, BLUE_CARPET, 4, 30));
            };
            default -> List.of();
        };
    }
}
