// ============================================================================
//  org.bukkit.entity.EntityType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit.entity;

import com.mcchajian.rt.entity.EntityDefaults;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Paper entity names, interfaces and defaults are checked against the same 1.21.11 registry. */
public enum EntityType implements org.bukkit.Keyed, org.bukkit.Translatable,
        net.kyori.adventure.translation.Translatable,
        io.papermc.paper.world.flag.FeatureDependant {
    ACACIA_BOAT, ACACIA_CHEST_BOAT, ALLAY, AREA_EFFECT_CLOUD, ARMADILLO, ARMOR_STAND, ARROW, AXOLOTL, BAMBOO_CHEST_RAFT, BAMBOO_RAFT, BAT, BEE, BIRCH_BOAT, BIRCH_CHEST_BOAT, BLAZE, BLOCK_DISPLAY, BOGGED, BREEZE, BREEZE_WIND_CHARGE, CAMEL, CAMEL_HUSK, CAT, CAVE_SPIDER, CHERRY_BOAT, CHERRY_CHEST_BOAT, CHEST_MINECART, CHICKEN, COD, COMMAND_BLOCK_MINECART, COPPER_GOLEM, COW, CREAKING, CREEPER, DARK_OAK_BOAT, DARK_OAK_CHEST_BOAT, DOLPHIN, DONKEY, DRAGON_FIREBALL, DROWNED, EGG, ELDER_GUARDIAN, END_CRYSTAL, ENDER_DRAGON, ENDER_PEARL, ENDERMAN, ENDERMITE, EVOKER, EVOKER_FANGS, EXPERIENCE_BOTTLE, EXPERIENCE_ORB, EYE_OF_ENDER, FALLING_BLOCK, FIREBALL, FIREWORK_ROCKET, FISHING_BOBBER, FOX, FROG, FURNACE_MINECART, GHAST, GIANT, GLOW_ITEM_FRAME, GLOW_SQUID, GOAT, GUARDIAN, HAPPY_GHAST, HOGLIN, HOPPER_MINECART, HORSE, HUSK, ILLUSIONER, INTERACTION, IRON_GOLEM, ITEM, ITEM_DISPLAY, ITEM_FRAME, JUNGLE_BOAT, JUNGLE_CHEST_BOAT, LEASH_KNOT, LIGHTNING_BOLT, LINGERING_POTION, LLAMA, LLAMA_SPIT, MAGMA_CUBE, MANGROVE_BOAT, MANGROVE_CHEST_BOAT, MANNEQUIN, MARKER, MINECART, MOOSHROOM, MULE, NAUTILUS, OAK_BOAT, OAK_CHEST_BOAT, OCELOT, OMINOUS_ITEM_SPAWNER, PAINTING, PALE_OAK_BOAT, PALE_OAK_CHEST_BOAT, PANDA, PARCHED, PARROT, PHANTOM, PIG, PIGLIN, PIGLIN_BRUTE, PILLAGER, PLAYER, POLAR_BEAR, PUFFERFISH, RABBIT, RAVAGER, SALMON, SHEEP, SHULKER, SHULKER_BULLET, SILVERFISH, SKELETON, SKELETON_HORSE, SLIME, SMALL_FIREBALL, SNIFFER, SNOW_GOLEM, SNOWBALL, SPAWNER_MINECART, SPECTRAL_ARROW, SPIDER, SPLASH_POTION, SPRUCE_BOAT, SPRUCE_CHEST_BOAT, SQUID, STRAY, STRIDER, TADPOLE, TEXT_DISPLAY, TNT, TNT_MINECART, TRADER_LLAMA, TRIDENT, TROPICAL_FISH, TURTLE, VEX, VILLAGER, VINDICATOR, WANDERING_TRADER, WARDEN, WIND_CHARGE, WITCH, WITHER, WITHER_SKELETON, WITHER_SKULL, WOLF, ZOGLIN, ZOMBIE, ZOMBIE_HORSE, ZOMBIE_NAUTILUS, ZOMBIE_VILLAGER, ZOMBIFIED_PIGLIN, UNKNOWN;

    private final EntityDefaults.Entry data = EntityDefaults.forType(this);
    private final org.bukkit.NamespacedKey key = data.name() == null ? null
            : org.bukkit.NamespacedKey.minecraft(data.name());
    private volatile Class<? extends Entity> apiClass;

    private static final Map<String, EntityType> NAME_MAP = new HashMap<>();
    private static final Map<Short, EntityType> ID_MAP = new HashMap<>();
    static {
        for (EntityType type : values()) {
            if (type.getName() != null) NAME_MAP.put(type.getName(), type);
            if (type.getTypeId() > 0) ID_MAP.put(type.getTypeId(), type);
        }
    }

    public String getName() { return data.name(); }

    @Override public org.bukkit.NamespacedKey getKey() {
        if (key == null) throw new IllegalArgumentException("EntityType doesn't have key! Is it UNKNOWN?");
        return key;
    }

    public Class<? extends Entity> getEntityClass() {
        Class<? extends Entity> result = apiClass;
        if (result == null && this != UNKNOWN) apiClass = result = data.entityClass();
        return result;
    }

    public short getTypeId() { return data.typeId(); }

    public static EntityType fromName(String name) {
        return name == null ? null : NAME_MAP.get(name.toLowerCase(Locale.ROOT));
    }

    public static EntityType fromId(int id) {
        return id > Short.MAX_VALUE ? null : ID_MAP.get((short) id);
    }

    public boolean isSpawnable() { return data.spawnable(); }
    public boolean isAlive() { return data.alive(); }

    @Override public String getTranslationKey() { return translationKey(); }

    @Override public String translationKey() {
        if (this == UNKNOWN) throw new IllegalArgumentException("UNKNOWN entities do not have translation keys");
        return data.translationKey();
    }

    public boolean hasDefaultAttributes() { return data.defaults() != null; }

    public org.bukkit.attribute.Attributable getDefaultAttributes() {
        if (data.defaults() == null) throw new IllegalArgumentException(this + " has no default attributes");
        return data.defaults();
    }
}
