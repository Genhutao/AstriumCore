package com.mcchajian.rt.inventory;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import net.kyori.adventure.text.Component;

import org.bukkit.Color;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemRarity;

import io.papermc.paper.datacomponent.item.Enchantable;
import io.papermc.paper.datacomponent.item.FoodProperties;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.MapItemColor;
import io.papermc.paper.datacomponent.item.OminousBottleAmplifier;
import io.papermc.paper.datacomponent.item.SwingAnimation;
import io.papermc.paper.datacomponent.item.SwingAnimation.Animation;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import io.papermc.paper.datacomponent.item.UseEffects;

/**
 * 原型默认组件值的最小真实实现（供 {@link ItemComponentDefaults} 构造返回值）。
 *
 * <p>这些对象只表示「物品原型的默认值」，不是可编辑的 meta：{@code toBuilder()}
 * 只对 paper-api 契约里确实是 {@code BuildableDataComponent} 的 {@link FoodProperties}
 * 实现（其余接口 1.21.11 没有 builder）。数值全部来自 NMS 探针导出
 * （{@code reference/mcdata/item_components.json}），不是猜的。
 *
 * <p>{@link #EMPTY_LORE}/{@link #EMPTY_ENCHANTMENTS}/{@link #EMPTY_TOOLTIP_DISPLAY}
 * 是空默认的共享单例（原型里这三个组件对全部物品都是空默认；NMS 侧
 * {@code ItemLore.EMPTY}/{@code ItemEnchantments.EMPTY}/{@code TooltipDisplay.DEFAULT}
 * 已由探针断言一致）。
 */
final class ComponentValueImpls {

    private ComponentValueImpls() {
    }

    /** 原型 {@code minecraft:lore} 的空默认（全部物品都是 0 行）。 */
    static final ItemLore EMPTY_LORE = new LoreImpl();

    /** 原型 {@code minecraft:enchantments} 的空默认（全部物品都是空表）。 */
    static final ItemEnchantments EMPTY_ENCHANTMENTS = new EnchantmentsImpl();

    /** 原型 {@code minecraft:tooltip_display} 的空默认（hide=false、无隐藏组件）。 */
    static final TooltipDisplay EMPTY_TOOLTIP_DISPLAY = new TooltipDisplayImpl();

    // ---------------------------------------------------------------- food
    static final class FoodImpl implements FoodProperties {
        private final int nutrition;
        private final float saturation;
        private final boolean canAlwaysEat;

        FoodImpl(final int nutrition, final float saturation, final boolean canAlwaysEat) {
            this.nutrition = nutrition;
            this.saturation = saturation;
            this.canAlwaysEat = canAlwaysEat;
        }

        @Override
        public int nutrition() {
            return nutrition;
        }

        @Override
        public float saturation() {
            return saturation;
        }

        @Override
        public boolean canAlwaysEat() {
            return canAlwaysEat;
        }

        @Override
        public Builder toBuilder() {
            return new FoodBuilder(this);
        }

        @Override
        public String toString() {
            return "FoodProperties[nutrition=" + nutrition + ", saturation=" + saturation
                    + ", canAlwaysEat=" + canAlwaysEat + "]";
        }
    }

    /** {@link FoodProperties.Builder}（真实 setter；{@code build()} 产出不可变副本）。 */
    static final class FoodBuilder implements FoodProperties.Builder {
        private int nutrition;
        private float saturation;
        private boolean canAlwaysEat;

        FoodBuilder(final FoodImpl source) {
            this.nutrition = source.nutrition;
            this.saturation = source.saturation;
            this.canAlwaysEat = source.canAlwaysEat;
        }

        @Override
        public FoodProperties.Builder nutrition(final int value) {
            this.nutrition = value;
            return this;
        }

        @Override
        public FoodProperties.Builder saturation(final float value) {
            this.saturation = value;
            return this;
        }

        @Override
        public FoodProperties.Builder canAlwaysEat(final boolean value) {
            this.canAlwaysEat = value;
            return this;
        }

        @Override
        public FoodProperties build() {
            return new FoodImpl(nutrition, saturation, canAlwaysEat);
        }
    }

    // ---------------------------------------------------------------- lore
    static final class LoreImpl implements ItemLore {
        @Override
        public List<Component> lines() {
            return Collections.emptyList();
        }

        @Override
        public List<Component> styledLines() {
            return Collections.emptyList();
        }

        @Override
        public String toString() {
            return "ItemLore[lines=[]]";
        }
    }

    // ---------------------------------------------------------- enchantments
    static final class EnchantmentsImpl implements ItemEnchantments {
        @Override
        public Map<Enchantment, Integer> enchantments() {
            return Collections.emptyMap();
        }

        @Override
        public String toString() {
            return "ItemEnchantments[{}]";
        }
    }

    // --------------------------------------------------------- tooltip display
    static final class TooltipDisplayImpl implements TooltipDisplay {
        @Override
        public boolean hideTooltip() {
            return false;
        }

        @Override
        public java.util.Set<io.papermc.paper.datacomponent.DataComponentType> hiddenComponents() {
            return Collections.emptySet();
        }

        @Override
        public String toString() {
            return "TooltipDisplay[hideTooltip=false, hiddenComponents=[]]";
        }
    }

    // ------------------------------------------------------------- use effects
    static final class UseEffectsImpl implements UseEffects {
        private final boolean canSprint;
        private final boolean interactVibrations;
        private final float speedMultiplier;

        UseEffectsImpl(final boolean canSprint, final boolean interactVibrations,
                final float speedMultiplier) {
            this.canSprint = canSprint;
            this.interactVibrations = interactVibrations;
            this.speedMultiplier = speedMultiplier;
        }

        @Override
        public boolean canSprint() {
            return canSprint;
        }

        @Override
        public boolean interactVibrations() {
            return interactVibrations;
        }

        @Override
        public float speedMultiplier() {
            return speedMultiplier;
        }

        @Override
        public String toString() {
            return "UseEffects[canSprint=" + canSprint + ", interactVibrations="
                    + interactVibrations + ", speedMultiplier=" + speedMultiplier + "]";
        }
    }

    // ---------------------------------------------------------- swing animation
    static final class SwingAnimationImpl implements SwingAnimation {
        private final Animation type;
        private final int duration;

        SwingAnimationImpl(final Animation type, final int duration) {
            this.type = type;
            this.duration = duration;
        }

        @Override
        public Animation type() {
            return type;
        }

        @Override
        public int duration() {
            return duration;
        }

        @Override
        public String toString() {
            return "SwingAnimation[type=" + type + ", duration=" + duration + "]";
        }
    }

    // ------------------------------------------------------------- enchantable
    static final class EnchantableImpl implements Enchantable {
        private final int value;

        EnchantableImpl(final int value) {
            this.value = value;
        }

        @Override
        public int value() {
            return value;
        }

        @Override
        public String toString() {
            return "Enchantable[value=" + value + "]";
        }
    }

    // -------------------------------------------------------------- map color
    static final class MapColorImpl implements MapItemColor {
        private final Color color;

        MapColorImpl(final int rgb) {
            this.color = Color.fromRGB(rgb);
        }

        @Override
        public Color color() {
            return color;
        }

        @Override
        public String toString() {
            return "MapItemColor[color=" + color + "]";
        }
    }

    // -------------------------------------------------- ominous bottle amplifier
    static final class OminousAmplifierImpl implements OminousBottleAmplifier {
        private final int amplifier;

        OminousAmplifierImpl(final int amplifier) {
            this.amplifier = amplifier;
        }

        @Override
        public int amplifier() {
            return amplifier;
        }

        @Override
        public String toString() {
            return "OminousBottleAmplifier[amplifier=" + amplifier + "]";
        }
    }

    /** {@link ItemRarity} 名字 → 常量（ordinal 由生成器按 NMS 序列化名映射）。 */
    static ItemRarity rarityOf(final int ordinal) {
        switch (ordinal) {
            case 0:
                return ItemRarity.COMMON;
            case 1:
                return ItemRarity.UNCOMMON;
            case 2:
                return ItemRarity.RARE;
            case 3:
                return ItemRarity.EPIC;
            default:
                throw new IllegalArgumentException("rarity ordinal 非法: " + ordinal);
        }
    }
}
