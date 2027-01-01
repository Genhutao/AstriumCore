package com.mcchajian.rt.inventory;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/** The registration order is protocol data, independent of the Bukkit enum order. */
@SuppressWarnings("deprecation")
public final class PotionItemTest {
    private static void require(boolean condition, Object reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void rejects(Runnable invalid) {
        try {
            invalid.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("invalid potion accepted");
    }

    public static void main(String[] args) {
        var found = EnumSet.noneOf(PotionType.class);
        var materials = List.of(Material.POTION, Material.SPLASH_POTION, Material.LINGERING_POTION,
                Material.TIPPED_ARROW);
        var types = PotionEffectType.values();
        require(types.length == 40 && types[0] == PotionEffectType.SPEED &&
                types[1] == PotionEffectType.SLOWNESS && types[17] == PotionEffectType.WEAKNESS &&
                types[18] == PotionEffectType.POISON && types[38] == PotionEffectType.INFESTED, "effect registry");
        for (int i = 0; i < 46; ++i) {
            var contents = BasePotionContents.byId(i);
            var type = contents.potion();
            require(found.add(type) && contents.id() == i, type);
            boolean strong = Arrays.stream(PotionType.values()).anyMatch(t -> t.name().equals("STRONG_" + type.name()));
            boolean longer = Arrays.stream(PotionType.values()).anyMatch(t -> t.name().equals("LONG_" + type.name()));
            require(type.isUpgradeable() == strong && type.isExtendable() == longer &&
                    type.getMaxLevel() == (strong ? 2 : 1), type);
            var legacy = PotionMetaImpl.legacy(type);
            require(PotionMetaImpl.modern(legacy) == type, legacy.getType());
            int encoded = PotionMetaImpl.encode(type);
            require(encoded >= 0 && (encoded & 63) == i + 1 && PotionMetaImpl.decode(encoded) == type, type);
            require(((encoded >>> 6) & 0xffffff) == contents.computeEffectiveColor().asRGB(), type);
            require(((encoded & 1 << 30) != 0) == type.isInstant(), type);
            for (var material : materials) {
                var item = new ItemStack(material);
                var meta = (PotionMeta) item.getItemMeta();
                require(!meta.hasBasePotionType() && meta.getAllEffects().isEmpty(), material);
                meta.setBasePotionData(legacy);
                require(meta.hasBasePotionType() && meta.getBasePotionType() == type, type);
                require(meta.getAllEffects().equals(type.getPotionEffects()), type);
                require(item.setItemMeta(meta), material);
                meta.setBasePotionType(null);
                require(!meta.hasBasePotionType() && PotionMetaImpl.encode(item) == encoded, material);
                var patch = ItemComponentCodec.encodePatch((ItemMetaImpl) item.getItemMeta());
                require(Arrays.equals(patch, new byte[]{1, 0, 49, 1, (byte)i, 0, 0, 0}), type);
                var fresh = new ItemStack(material);
                require(fresh.setItemMeta(ItemComponentCodec.decodePatch(patch)), type);
                var copy = (PotionMeta) fresh.clone().getItemMeta();
                require(copy.getBasePotionData().equals(legacy) && PotionMetaImpl.encode(fresh) == encoded, type);
                require(copy.computeEffectiveColor().equals(contents.computeEffectiveColor()), type);
            }
        }
        require(found.equals(EnumSet.allOf(PotionType.class)), found);
        require(PotionMetaImpl.decode(0) == null, "empty potion");
        rejects(() -> PotionMetaImpl.decode(47));
        rejects(() -> new PotionData(PotionType.STRONG_LEAPING));
        rejects(() -> new PotionData(PotionType.SWIFTNESS, true, true));
        rejects(() -> new PotionData(PotionType.WATER, true, false));
        rejects(() -> new PotionData(PotionType.FIRE_RESISTANCE, false, true));
        System.out.println("PASS 46 base potions x " + materials.size()
                + " materials, component bytes, legacy and modern APIs, copies and invalid modifiers");
    }
}
