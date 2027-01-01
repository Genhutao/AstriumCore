package com.mcchajian.rt.inventory;

import java.util.List;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/** Registered potions use the same identifiers in inventories, projectiles and saved clouds. */
@SuppressWarnings("deprecation")
public final class PotionMetaImpl extends ItemMetaImpl implements PotionMeta {
    private BasePotionContents contents() {
        return potionContents == null ? BasePotionContents.EMPTY : potionContents;
    }

    public static PotionData legacy(PotionType type) {
        if (type == null) return new PotionData(PotionType.WATER);
        String name = type.name();
        boolean extended = name.startsWith("LONG_"), upgraded = name.startsWith("STRONG_");
        return new PotionData(PotionType.valueOf(name.substring(extended ? 5 : upgraded ? 7 : 0)), extended, upgraded);
    }
    public static PotionType modern(PotionData legacy) {
        if (legacy == null) throw new IllegalArgumentException("Missing potion data");
        String prefix = legacy.isExtended() ? "LONG_" : legacy.isUpgraded() ? "STRONG_" : "";
        return PotionType.valueOf(prefix + legacy.getType().name());
    }
    public static int encode(PotionType potion) {
        var value = potion == null ? BasePotionContents.EMPTY : new BasePotionContents(potion);
        return value.id() + 1 | (value.computeEffectiveColor().asRGB() << 6)
                | (potion != null && potion.isInstant() ? 1 << 30 : 0);
    }
    public static PotionType decode(int packed) {
        int id = (packed & 63) - 1;
        return id < 0 ? null : BasePotionContents.byId(id).potion();
    }
    public static int encode(ItemStack stack) {
        if (!(stack.getItemMeta() instanceof PotionMeta meta))
            throw new IllegalArgumentException("Expected a potion stack");
        return encode(meta.getBasePotionType());
    }
    public static ItemStack stack(Material material, int packed) {
        var item = new ItemStack(material);
        var meta = new PotionMetaImpl();
        meta.setBasePotionType(decode(packed));
        item.setItemMeta(meta);
        return item;
    }

    @Override public PotionMetaImpl clone() { return (PotionMetaImpl) copy(); }
    @Override public PotionType getBasePotionType() { return contents().potion(); }
    @Override public boolean hasBasePotionType() { return getBasePotionType() != null; }
    @Override public void setBasePotionType(PotionType type) {
        potionContents = type == null ? null : new BasePotionContents(type);
    }
    @Override public PotionData getBasePotionData() { return legacy(getBasePotionType()); }
    @Override public void setBasePotionData(PotionData data) { setBasePotionType(modern(data)); }
    @Override public List<PotionEffect> getAllEffects() { return List.copyOf(contents().allEffects()); }
    @Override public Color computeEffectiveColor() { return contents().computeEffectiveColor(); }
    @Override public boolean hasCustomEffects() { return false; }
    @Override public boolean hasCustomEffect(PotionEffectType type) { return false; }
    @Override public List<PotionEffect> getCustomEffects() { return List.of(); }
    @Override public boolean clearCustomEffects() { return false; }
    @Override public boolean removeCustomEffect(PotionEffectType type) { return false; }
    @Override public boolean setMainEffect(PotionEffectType type) { return false; }
    @Override public boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
        throw new UnsupportedOperationException("Custom effects require a non-registry potion component");
    }
    @Override public boolean hasColor() { return false; }
    @Override public Color getColor() { return null; }
    @Override public void setColor(Color color) {
        if (color != null) throw new UnsupportedOperationException("Custom potion colour");
    }
    @Override public boolean hasCustomPotionName() { return false; }
    @Override public String getCustomPotionName() { return null; }
    @Override public void setCustomPotionName(String name) {
        if (name != null) throw new UnsupportedOperationException("Custom potion translation key");
    }
}
