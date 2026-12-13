// ============================================================================
//  org.bukkit.entity.EntityType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit.entity;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 实体类型——<b>真实实现</b>（生成壳 12 个方法中的名字/key/翻译键/fromName 真实化）。
 *
 * <p>实体名单 = 枚举常量本身（顺序与 paper-api 完全一致）；name/key/翻译键由常量名按
 * Minecraft 固定命名约定派生：
 * {@code name()="LIGHTNING_BOLT" → name="lightning_bolt"、key=minecraft:lightning_bolt、
 * 翻译键=entity.minecraft.lightning_bolt}。
 *
 * <p>无数据的部分（数字 typeId、实体类、spawnable/alive/attributes 表）保持 UOE 并写明缺什么。
 */
public enum EntityType implements org.bukkit.Keyed, org.bukkit.Translatable,
        net.kyori.adventure.translation.Translatable,
        io.papermc.paper.world.flag.FeatureDependant {
    ACACIA_BOAT, ACACIA_CHEST_BOAT, ALLAY, AREA_EFFECT_CLOUD, ARMADILLO, ARMOR_STAND, ARROW, AXOLOTL, BAMBOO_CHEST_RAFT, BAMBOO_RAFT, BAT, BEE, BIRCH_BOAT, BIRCH_CHEST_BOAT, BLAZE, BLOCK_DISPLAY, BOGGED, BREEZE, BREEZE_WIND_CHARGE, CAMEL, CAMEL_HUSK, CAT, CAVE_SPIDER, CHERRY_BOAT, CHERRY_CHEST_BOAT, CHEST_MINECART, CHICKEN, COD, COMMAND_BLOCK_MINECART, COPPER_GOLEM, COW, CREAKING, CREEPER, DARK_OAK_BOAT, DARK_OAK_CHEST_BOAT, DOLPHIN, DONKEY, DRAGON_FIREBALL, DROWNED, EGG, ELDER_GUARDIAN, END_CRYSTAL, ENDER_DRAGON, ENDER_PEARL, ENDERMAN, ENDERMITE, EVOKER, EVOKER_FANGS, EXPERIENCE_BOTTLE, EXPERIENCE_ORB, EYE_OF_ENDER, FALLING_BLOCK, FIREBALL, FIREWORK_ROCKET, FISHING_BOBBER, FOX, FROG, FURNACE_MINECART, GHAST, GIANT, GLOW_ITEM_FRAME, GLOW_SQUID, GOAT, GUARDIAN, HAPPY_GHAST, HOGLIN, HOPPER_MINECART, HORSE, HUSK, ILLUSIONER, INTERACTION, IRON_GOLEM, ITEM, ITEM_DISPLAY, ITEM_FRAME, JUNGLE_BOAT, JUNGLE_CHEST_BOAT, LEASH_KNOT, LIGHTNING_BOLT, LINGERING_POTION, LLAMA, LLAMA_SPIT, MAGMA_CUBE, MANGROVE_BOAT, MANGROVE_CHEST_BOAT, MANNEQUIN, MARKER, MINECART, MOOSHROOM, MULE, NAUTILUS, OAK_BOAT, OAK_CHEST_BOAT, OCELOT, OMINOUS_ITEM_SPAWNER, PAINTING, PALE_OAK_BOAT, PALE_OAK_CHEST_BOAT, PANDA, PARCHED, PARROT, PHANTOM, PIG, PIGLIN, PIGLIN_BRUTE, PILLAGER, PLAYER, POLAR_BEAR, PUFFERFISH, RABBIT, RAVAGER, SALMON, SHEEP, SHULKER, SHULKER_BULLET, SILVERFISH, SKELETON, SKELETON_HORSE, SLIME, SMALL_FIREBALL, SNIFFER, SNOW_GOLEM, SNOWBALL, SPAWNER_MINECART, SPECTRAL_ARROW, SPIDER, SPLASH_POTION, SPRUCE_BOAT, SPRUCE_CHEST_BOAT, SQUID, STRAY, STRIDER, TADPOLE, TEXT_DISPLAY, TNT, TNT_MINECART, TRADER_LLAMA, TRIDENT, TROPICAL_FISH, TURTLE, VEX, VILLAGER, VINDICATOR, WANDERING_TRADER, WARDEN, WIND_CHARGE, WITCH, WITHER, WITHER_SKELETON, WITHER_SKULL, WOLF, ZOGLIN, ZOMBIE, ZOMBIE_HORSE, ZOMBIE_NAUTILUS, ZOMBIE_VILLAGER, ZOMBIFIED_PIGLIN, UNKNOWN;

    private static final Map<String, EntityType> NAME_MAP = new HashMap<>();

    static {
        for (EntityType type : values()) {
            NAME_MAP.put(type.getName(), type);
        }
    }

    public String getName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public org.bukkit.NamespacedKey getKey() {
        if (this == UNKNOWN) {
            throw new IllegalArgumentException("EntityType doesn't have key! Is it UNKNOWN?");
        }
        return org.bukkit.NamespacedKey.minecraft(getName());
    }

    public Class<? extends Entity> getEntityClass() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.getEntityClass（缺 实体类型→实体类 映射表："
                + "本运行时只有 McEntity/McPlayer 两个实现类，无逐类型 Craft 实体类；不返回假类）");
    }

    public short getTypeId() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.getTypeId（缺原版实体数字 id 表：数据仓无 entities.json）");
    }

    public static EntityType fromName(final String p0) {
        if (p0 == null) {
            return null;
        }
        return NAME_MAP.get(p0.toLowerCase(Locale.ROOT));
    }

    public static EntityType fromId(final int p0) {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.fromId（缺原版实体数字 id 表：数据仓无 entities.json）");
    }

    public boolean isSpawnable() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.isSpawnable（缺 spawnable 标记表：数据仓无实体属性表）");
    }

    public boolean isAlive() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.isAlive（缺 alive 标记表：数据仓无实体属性表）");
    }

    public String getTranslationKey() {
        return translationKey();
    }

    public String translationKey() {
        if (this == UNKNOWN) {
            throw new IllegalArgumentException("UNKNOWN doesn't have a translation key");
        }
        return "entity.minecraft." + getName();
    }

    public boolean hasDefaultAttributes() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.hasDefaultAttributes（缺实体默认属性表：数据仓无 entity attributes 数据）");
    }

    public org.bukkit.attribute.Attributable getDefaultAttributes() {
        throw new UnsupportedOperationException(
                "not implemented: EntityType.getDefaultAttributes（缺实体默认属性表：数据仓无 entity attributes 数据）");
    }
}
