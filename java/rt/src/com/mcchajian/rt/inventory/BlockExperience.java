package com.mcchajian.rt.inventory;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

/** 1.21.11 block experience. The caller also checks harvest eligibility. */
public final class BlockExperience {
    private BlockExperience() {}

    public static int sample(Material block, ItemStack tool) {
        // SpawnerBlock awards its own triangular distribution directly and
        // does not run the enchantment modifier used by DropExperienceBlock.
        if (block == Material.SPAWNER) {
            var random = ThreadLocalRandom.current();
            return 15 + random.nextInt(15) + random.nextInt(15);
        }
        int value = switch (block) {
            case COAL_ORE, DEEPSLATE_COAL_ORE -> ThreadLocalRandom.current().nextInt(3);
            case NETHER_GOLD_ORE -> ThreadLocalRandom.current().nextInt(2);
            case REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE -> ThreadLocalRandom.current().nextInt(1, 6);
            case LAPIS_ORE, DEEPSLATE_LAPIS_ORE, NETHER_QUARTZ_ORE -> ThreadLocalRandom.current().nextInt(2, 6);
            case DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE, EMERALD_ORE, DEEPSLATE_EMERALD_ORE ->
                    ThreadLocalRandom.current().nextInt(3, 8);
            case SCULK -> 1;
            case SCULK_CATALYST, SCULK_SENSOR, CALIBRATED_SCULK_SENSOR, SCULK_SHRIEKER -> 5;
            default -> 0;
        };
        return value > 0 && tool != null && !tool.isEmpty() &&
                tool.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0 ? 0 : value;
    }
}
