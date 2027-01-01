package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.item.PotionContents;
import org.bukkit.Color;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionType;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;

/** PotionContents.STREAM_CODEC, vanilla registered potions without custom effects.
 * Potions.java registration order, NOT Bukkit enum ordinals or a nullable id+1. */
record BasePotionContents(PotionType potion) implements PotionContents {
    static final BasePotionContents EMPTY = new BasePotionContents(null);
    private static final List<String> TYPES = List.of(
            "water", "mundane", "thick", "awkward", "night_vision", "long_night_vision",
            "invisibility", "long_invisibility", "leaping", "long_leaping", "strong_leaping",
            "fire_resistance", "long_fire_resistance", "swiftness", "long_swiftness", "strong_swiftness",
            "slowness", "long_slowness", "strong_slowness", "turtle_master", "long_turtle_master",
            "strong_turtle_master", "water_breathing", "long_water_breathing", "healing", "strong_healing",
            "harming", "strong_harming", "poison", "long_poison", "strong_poison", "regeneration",
            "long_regeneration", "strong_regeneration", "strength", "long_strength", "strong_strength",
            "weakness", "long_weakness", "luck", "slow_falling", "long_slow_falling", "wind_charged",
            "weaving", "oozing", "infested");

    static BasePotionContents byId(int id) {
        if (id < 0 || id >= TYPES.size()) throw new IllegalArgumentException("unknown potion " + id);
        return new BasePotionContents(PotionType.valueOf(TYPES.get(id).toUpperCase(java.util.Locale.ROOT)));
    }

    static BasePotionContents byName(String name) {
        return byId(TYPES.indexOf(name));
    }

    static BasePotionContents read(DataInputStream in) throws IOException {
        int present = in.readUnsignedByte();
        BasePotionContents value = present == 0 ? EMPTY : byId(in.readUnsignedByte());
        if (present > 1 || in.readUnsignedByte() != 0 || in.readUnsignedByte() != 0 || in.readUnsignedByte() != 0) {
            throw new IllegalArgumentException("unsupported potion contents");
        }
        return value;
    }

    int id() {
        if (potion == null) return -1;
        int id = TYPES.indexOf(potion.getKey().getKey());
        if (id < 0) throw new IllegalArgumentException("unknown potion " + potion);
        return id;
    }

    byte[] wire() {
        int id = id();
        if (id < 0) return new byte[4];
        return new byte[]{1, (byte) id, 0, 0, 0}; // base, no color, no custom effects, no custom name
    }

    Nbt.CompoundTag disk() {
        var tag = new Nbt.CompoundTag();
        if (potion != null) tag.putString("potion", potion.getKey().toString());
        return tag;
    }

    /**
     * A base potion has no color override; its effective color is computed from its effects.
     * {@link #read} rejects a present color and {@link ContainerStackCodec} rejects a
     * {@code custom_color} field on disk, so null denotes absence, not a discarded value.
     */
    @Override public Color customColor() { return null; }

    /**
     * Only registry effects, exposed by {@link #allEffects()}, belong to this value.
     * {@link #read} rejects a nonzero custom-effect count and {@link ContainerStackCodec}
     * rejects {@code custom_effects} on disk. The additional-effects list is therefore empty.
     */
    @Override public List<PotionEffect> customEffects() { return List.of(); }

    /**
     * The registry supplies the default name; there is no custom translation suffix.
     * {@link #read} rejects a present name and {@link ContainerStackCodec} rejects a
     * {@code custom_name} field on disk, so the optional suffix is always absent.
     */
    @Override public String customName() { return null; }
    @Override public List<PotionEffect> allEffects() { return potion == null ? List.of() : potion.getPotionEffects(); }
    @Override public Color computeEffectiveColor() {
        int red = 0, green = 0, blue = 0, total = 0;
        for (PotionEffect effect : allEffects()) {
            if (!effect.hasParticles()) continue;
            Color color = effect.getType().getColor();
            int weight = effect.getAmplifier() + 1;
            red += weight * color.getRed();
            green += weight * color.getGreen();
            blue += weight * color.getBlue();
            total += weight;
        }
        return total == 0 ? Color.fromRGB(-13083194 & 0xffffff)
                          : Color.fromRGB(red / total, green / total, blue / total);
    }
}
