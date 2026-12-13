// ============================================================================
//  org.bukkit.Particle —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  数据源：paper-api jar 反射（DumpParticle）
//  生成器：build/tmp/bukkit-uoe3/tools/gen_batch3_java.py（可复跑，勿手改生成段）
// ============================================================================
package org.bukkit;

/**
 * 粒子类型——<b>真实实现</b>（生成壳 3 个方法 + 4 个嵌套值类全部 UOE）。
 *
 * <p>常量顺序 / {@code getDataType()} / {@code getKey()} 全部来自 paper-api jar 反射导出
 * （{@code build/tmp/bukkit-uoe3/tools/DumpParticle.java}，115 个类型）。
 * {@link #builder()} 返回的 {@code com.destroystokyo.paper.ParticleBuilder} 仍为生成壳
 * （不在本批写域），保留诚实 UOE。
 */
public enum Particle implements org.bukkit.Keyed {
    POOF("minecraft:poof", java.lang.Void.class),
    EXPLOSION("minecraft:explosion", java.lang.Void.class),
    EXPLOSION_EMITTER("minecraft:explosion_emitter", java.lang.Void.class),
    FIREWORK("minecraft:firework", java.lang.Void.class),
    BUBBLE("minecraft:bubble", java.lang.Void.class),
    SPLASH("minecraft:splash", java.lang.Void.class),
    FISHING("minecraft:fishing", java.lang.Void.class),
    UNDERWATER("minecraft:underwater", java.lang.Void.class),
    CRIT("minecraft:crit", java.lang.Void.class),
    ENCHANTED_HIT("minecraft:enchanted_hit", java.lang.Void.class),
    SMOKE("minecraft:smoke", java.lang.Void.class),
    LARGE_SMOKE("minecraft:large_smoke", java.lang.Void.class),
    EFFECT("minecraft:effect", org.bukkit.Particle.Spell.class),
    INSTANT_EFFECT("minecraft:instant_effect", org.bukkit.Particle.Spell.class),
    ENTITY_EFFECT("minecraft:entity_effect", org.bukkit.Color.class),
    WITCH("minecraft:witch", java.lang.Void.class),
    DRIPPING_WATER("minecraft:dripping_water", java.lang.Void.class),
    DRIPPING_LAVA("minecraft:dripping_lava", java.lang.Void.class),
    ANGRY_VILLAGER("minecraft:angry_villager", java.lang.Void.class),
    HAPPY_VILLAGER("minecraft:happy_villager", java.lang.Void.class),
    MYCELIUM("minecraft:mycelium", java.lang.Void.class),
    NOTE("minecraft:note", java.lang.Void.class),
    PORTAL("minecraft:portal", java.lang.Void.class),
    ENCHANT("minecraft:enchant", java.lang.Void.class),
    FLAME("minecraft:flame", java.lang.Void.class),
    LAVA("minecraft:lava", java.lang.Void.class),
    CLOUD("minecraft:cloud", java.lang.Void.class),
    DUST("minecraft:dust", org.bukkit.Particle.DustOptions.class),
    ITEM_SNOWBALL("minecraft:item_snowball", java.lang.Void.class),
    ITEM_SLIME("minecraft:item_slime", java.lang.Void.class),
    HEART("minecraft:heart", java.lang.Void.class),
    ITEM("minecraft:item", org.bukkit.inventory.ItemStack.class),
    BLOCK("minecraft:block", org.bukkit.block.data.BlockData.class),
    RAIN("minecraft:rain", java.lang.Void.class),
    ELDER_GUARDIAN("minecraft:elder_guardian", java.lang.Void.class),
    DRAGON_BREATH("minecraft:dragon_breath", java.lang.Float.class),
    END_ROD("minecraft:end_rod", java.lang.Void.class),
    DAMAGE_INDICATOR("minecraft:damage_indicator", java.lang.Void.class),
    SWEEP_ATTACK("minecraft:sweep_attack", java.lang.Void.class),
    FALLING_DUST("minecraft:falling_dust", org.bukkit.block.data.BlockData.class),
    TOTEM_OF_UNDYING("minecraft:totem_of_undying", java.lang.Void.class),
    SPIT("minecraft:spit", java.lang.Void.class),
    SQUID_INK("minecraft:squid_ink", java.lang.Void.class),
    BUBBLE_POP("minecraft:bubble_pop", java.lang.Void.class),
    CURRENT_DOWN("minecraft:current_down", java.lang.Void.class),
    BUBBLE_COLUMN_UP("minecraft:bubble_column_up", java.lang.Void.class),
    NAUTILUS("minecraft:nautilus", java.lang.Void.class),
    DOLPHIN("minecraft:dolphin", java.lang.Void.class),
    SNEEZE("minecraft:sneeze", java.lang.Void.class),
    CAMPFIRE_COSY_SMOKE("minecraft:campfire_cosy_smoke", java.lang.Void.class),
    CAMPFIRE_SIGNAL_SMOKE("minecraft:campfire_signal_smoke", java.lang.Void.class),
    COMPOSTER("minecraft:composter", java.lang.Void.class),
    FLASH("minecraft:flash", org.bukkit.Color.class),
    FALLING_LAVA("minecraft:falling_lava", java.lang.Void.class),
    LANDING_LAVA("minecraft:landing_lava", java.lang.Void.class),
    FALLING_WATER("minecraft:falling_water", java.lang.Void.class),
    DRIPPING_HONEY("minecraft:dripping_honey", java.lang.Void.class),
    FALLING_HONEY("minecraft:falling_honey", java.lang.Void.class),
    LANDING_HONEY("minecraft:landing_honey", java.lang.Void.class),
    FALLING_NECTAR("minecraft:falling_nectar", java.lang.Void.class),
    SOUL_FIRE_FLAME("minecraft:soul_fire_flame", java.lang.Void.class),
    ASH("minecraft:ash", java.lang.Void.class),
    CRIMSON_SPORE("minecraft:crimson_spore", java.lang.Void.class),
    WARPED_SPORE("minecraft:warped_spore", java.lang.Void.class),
    SOUL("minecraft:soul", java.lang.Void.class),
    DRIPPING_OBSIDIAN_TEAR("minecraft:dripping_obsidian_tear", java.lang.Void.class),
    FALLING_OBSIDIAN_TEAR("minecraft:falling_obsidian_tear", java.lang.Void.class),
    LANDING_OBSIDIAN_TEAR("minecraft:landing_obsidian_tear", java.lang.Void.class),
    REVERSE_PORTAL("minecraft:reverse_portal", java.lang.Void.class),
    WHITE_ASH("minecraft:white_ash", java.lang.Void.class),
    DUST_COLOR_TRANSITION("minecraft:dust_color_transition", org.bukkit.Particle.DustTransition.class),
    VIBRATION("minecraft:vibration", org.bukkit.Vibration.class),
    FALLING_SPORE_BLOSSOM("minecraft:falling_spore_blossom", java.lang.Void.class),
    SPORE_BLOSSOM_AIR("minecraft:spore_blossom_air", java.lang.Void.class),
    SMALL_FLAME("minecraft:small_flame", java.lang.Void.class),
    SNOWFLAKE("minecraft:snowflake", java.lang.Void.class),
    DRIPPING_DRIPSTONE_LAVA("minecraft:dripping_dripstone_lava", java.lang.Void.class),
    FALLING_DRIPSTONE_LAVA("minecraft:falling_dripstone_lava", java.lang.Void.class),
    DRIPPING_DRIPSTONE_WATER("minecraft:dripping_dripstone_water", java.lang.Void.class),
    FALLING_DRIPSTONE_WATER("minecraft:falling_dripstone_water", java.lang.Void.class),
    GLOW_SQUID_INK("minecraft:glow_squid_ink", java.lang.Void.class),
    GLOW("minecraft:glow", java.lang.Void.class),
    WAX_ON("minecraft:wax_on", java.lang.Void.class),
    WAX_OFF("minecraft:wax_off", java.lang.Void.class),
    ELECTRIC_SPARK("minecraft:electric_spark", java.lang.Void.class),
    SCRAPE("minecraft:scrape", java.lang.Void.class),
    SONIC_BOOM("minecraft:sonic_boom", java.lang.Void.class),
    SCULK_SOUL("minecraft:sculk_soul", java.lang.Void.class),
    SCULK_CHARGE("minecraft:sculk_charge", java.lang.Float.class),
    SCULK_CHARGE_POP("minecraft:sculk_charge_pop", java.lang.Void.class),
    SHRIEK("minecraft:shriek", java.lang.Integer.class),
    CHERRY_LEAVES("minecraft:cherry_leaves", java.lang.Void.class),
    PALE_OAK_LEAVES("minecraft:pale_oak_leaves", java.lang.Void.class),
    TINTED_LEAVES("minecraft:tinted_leaves", org.bukkit.Color.class),
    EGG_CRACK("minecraft:egg_crack", java.lang.Void.class),
    DUST_PLUME("minecraft:dust_plume", java.lang.Void.class),
    WHITE_SMOKE("minecraft:white_smoke", java.lang.Void.class),
    GUST("minecraft:gust", java.lang.Void.class),
    SMALL_GUST("minecraft:small_gust", java.lang.Void.class),
    GUST_EMITTER_LARGE("minecraft:gust_emitter_large", java.lang.Void.class),
    GUST_EMITTER_SMALL("minecraft:gust_emitter_small", java.lang.Void.class),
    TRIAL_SPAWNER_DETECTION("minecraft:trial_spawner_detection", java.lang.Void.class),
    TRIAL_SPAWNER_DETECTION_OMINOUS("minecraft:trial_spawner_detection_ominous", java.lang.Void.class),
    VAULT_CONNECTION("minecraft:vault_connection", java.lang.Void.class),
    INFESTED("minecraft:infested", java.lang.Void.class),
    ITEM_COBWEB("minecraft:item_cobweb", java.lang.Void.class),
    DUST_PILLAR("minecraft:dust_pillar", org.bukkit.block.data.BlockData.class),
    BLOCK_CRUMBLE("minecraft:block_crumble", org.bukkit.block.data.BlockData.class),
    FIREFLY("minecraft:firefly", java.lang.Void.class),
    TRAIL("minecraft:trail", org.bukkit.Particle.Trail.class),
    OMINOUS_SPAWNING("minecraft:ominous_spawning", java.lang.Void.class),
    RAID_OMEN("minecraft:raid_omen", java.lang.Void.class),
    TRIAL_OMEN("minecraft:trial_omen", java.lang.Void.class),
    BLOCK_MARKER("minecraft:block_marker", org.bukkit.block.data.BlockData.class),
    COPPER_FIRE_FLAME("minecraft:copper_fire_flame", java.lang.Void.class);

    private final NamespacedKey key;
    private final Class<?> dataType;

    Particle(final String key, final Class<?> dataType) {
        this.key = NamespacedKey.fromString(key);
        this.dataType = dataType;
    }

    /** 该粒子附加数据类型（{@code Void.class} = 无附加数据）。 */
    public Class<?> getDataType() {
        return dataType;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    /**
     * 粒子构造器。
     *
     * @throws UnsupportedOperationException 缺 {@code com.destroystokyo.paper.ParticleBuilder}
     *         真实实现（该类不在本批写域，构造器仍为生成壳 athrow 桩）
     */
    public com.destroystokyo.paper.ParticleBuilder builder() {
        throw new UnsupportedOperationException(
                "not implemented: Particle.builder（缺 com.destroystokyo.paper.ParticleBuilder "
                + "真实实现：该类仍为生成壳、构造器为 athrow 桩，不在本批写域）");
    }

    /** 附魔/药水粒子颜色（paper-api 公开值类）。 */
    public static class Spell {
        private final Color color;
        private final float power;

        public Spell(final Color color, final float power) {
            this.color = color;
            this.power = power;
        }

        public Color getColor() {
            return color;
        }

        public float getPower() {
            return power;
        }
    }

    /** 红石粉粒子选项（颜色 + 尺寸）。 */
    public static class DustOptions {
        private final Color color;
        private final float size;

        public DustOptions(final Color color, final float size) {
            this.color = color;
            this.size = size;
        }

        public Color getColor() {
            return color;
        }

        public float getSize() {
            return size;
        }
    }

    /** 颜色过渡粒子选项。 */
    public static class DustTransition extends DustOptions {
        private final Color toColor;

        public DustTransition(final Color fromColor, final Color toColor, final float size) {
            super(fromColor, size);
            this.toColor = toColor;
        }

        public Color getToColor() {
            return toColor;
        }
    }

    /** 轨迹粒子选项。 */
    public static class Trail {
        private final Location target;
        private final Color color;
        private final int duration;

        public Trail(final Location target, final Color color, final int duration) {
            this.target = target;
            this.color = color;
            this.duration = duration;
        }

        public Location getTarget() {
            return target;
        }

        public Color getColor() {
            return color;
        }

        public int getDuration() {
            return duration;
        }
    }
}
