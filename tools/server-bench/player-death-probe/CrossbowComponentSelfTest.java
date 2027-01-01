package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CrossbowMeta;
import static io.papermc.paper.datacomponent.DataComponentTypes.CHARGED_PROJECTILES;
import static io.papermc.paper.datacomponent.DataComponentTypes.INTANGIBLE_PROJECTILE;

/** Check protocol 774, Bukkit cloning, component patches and disk stacks independently. */
public final class CrossbowComponentSelfTest {
    private static void reject(Runnable operation) {
        try { operation.run(); }
        catch (RuntimeException expected) { return; }
        throw new AssertionError("invalid ammunition was accepted");
    }

    private static void verify(ItemStack bow) {
        var patch = bow.componentPatchBytes();
        var wire = new ItemStack(Material.CROSSBOW);
        assert wire.setItemMeta(ItemComponentCodec.decodePatch(patch));
        assert wire.equals(bow) && wire.hashCode() == bow.hashCode();
        assert bow.clone().equals(bow);
        assert ItemStack.deserialize(bow.serialize()).equals(bow);
        var copy = new ItemStack(Material.CROSSBOW);
        copy.copyDataFrom(bow, type -> true);
        assert copy.equals(bow);
        var disk = ContainerStackCodec.encodeDiskStack(bow);
        var restored = ContainerStackCodec.decodeDiskStack("minecraft:crossbow", 1, disk);
        assert restored.equals(bow) && restored.getItemMeta() instanceof CrossbowMeta;
        assert Arrays.equals(ContainerStackCodec.encode("crossbow", 1, disk).wirePatch(), patch);
    }

    public static void main(String[] args) {
        var bow = new ItemStack(Material.CROSSBOW);
        var meta = (CrossbowMeta) bow.getItemMeta();
        assert !meta.hasChargedProjectiles() && meta.getChargedProjectiles().isEmpty();
        assert bow.getData(CHARGED_PROJECTILES).projectiles().isEmpty() && !bow.isDataOverridden(CHARGED_PROJECTILES);
        assert !(new ItemStack(Material.BOW).getItemMeta() instanceof CrossbowMeta);
        var ammo = new ItemStack(Material.ARROW);
        var extra = ammo.clone();
        extra.setData(INTANGIBLE_PROJECTILE);
        assert Arrays.equals(extra.componentPatchBytes(), new byte[]{1,0,22,10,0});
        var data = ChargedProjectiles.chargedProjectiles().add(ammo).addAll(List.of(extra, extra)).build();
        extra.unsetData(INTANGIBLE_PROJECTILE);
        assert !extra.hasData(INTANGIBLE_PROJECTILE);
        bow.setData(CHARGED_PROJECTILES, data);
        assert bow.isDataOverridden(CHARGED_PROJECTILES);
        var result = bow.getData(CHARGED_PROJECTILES).projectiles();
        assert result.size() == 3 && result.get(2).hasData(INTANGIBLE_PROJECTILE);
        result.get(2).setAmount(5);
        assert bow.getData(CHARGED_PROJECTILES).projectiles().get(2).getAmount() == 1;
        var expected = new ByteArrayOutputStream();
        expected.writeBytes(new byte[]{1,0,47,3});
        int id = ItemRegistryIds.idOf(Material.ARROW);
        assert id > 127 && id < 16384;
        for (int i = 0; i < 3; ++i) {
            expected.write(1);
            expected.write((id & 127) | 128);
            expected.write(id >>> 7);
            expected.writeBytes(i == 0 ? new byte[]{0,0} : new byte[]{1,0,22,10,0});
        }
        var bytes = expected.toByteArray();
        assert Arrays.equals(bytes, bow.componentPatchBytes()) : Arrays.toString(bow.componentPatchBytes());
        verify(bow);
        meta = (CrossbowMeta) bow.getItemMeta();
        assert meta.hasChargedProjectiles() && meta.getChargedProjectiles().size() == 3;
        meta.getChargedProjectiles().get(0).setAmount(4);
        assert meta.getChargedProjectiles().get(0).getAmount() == 1;
        meta.setChargedProjectiles(null);
        assert bow.setItemMeta(meta) && !bow.hasItemMeta();
        var named = new ItemStack(Material.SPECTRAL_ARROW);
        var namedMeta = named.getItemMeta();
        namedMeta.displayName(Component.text("kept"));
        named.setItemMeta(namedMeta);
        meta.addChargedProjectile(named);
        meta.addChargedProjectile(new ItemStack(Material.FIREWORK_ROCKET));
        assert bow.setItemMeta(meta);
        bow.addUnsafeEnchantment(Enchantment.MULTISHOT, 1);
        verify(bow);
        bow.resetData(CHARGED_PROJECTILES);
        assert !((CrossbowMeta) bow.getItemMeta()).hasChargedProjectiles() && !bow.isDataOverridden(CHARGED_PROJECTILES);
        System.out.println("PASS charged projectile metadata, copy isolation, 774 nested stacks, item and disk round trips");

        for (int i = 1; i < bytes.length; ++i) {
            var truncated = Arrays.copyOf(bytes, i);
            reject(() -> ItemComponentCodec.decodePatch(truncated));
        }
        var oversized = bytes.clone();
        oversized[3] = 65;
        reject(() -> ItemComponentCodec.decodePatch(oversized));
        var nested = bytes.clone();
        nested[nested.length - 3] = 47;
        reject(() -> ItemComponentCodec.decodePatch(nested));
        reject(() -> ItemComponentCodec.decodePatch(Arrays.copyOf(bytes, bytes.length + 1)));
        reject(() -> ChargedProjectiles.chargedProjectiles(List.of(new ItemStack(Material.STONE))));
        var recursive = new ItemStack(Material.ARROW);
        recursive.setData(CHARGED_PROJECTILES, data);
        reject(() -> ChargedProjectiles.chargedProjectiles(List.of(recursive)));
        var invalid = new Nbt.CompoundTag().put("minecraft:charged_projectiles",
                new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of(new Nbt.CompoundTag().putString("id", "arrow")
                        .put("components", new Nbt.CompoundTag().put("charged_projectiles",
                                new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of()))))));
        byte[] payload = Nbt.toNamedBytes(new Nbt.CompoundTag().put("components", invalid), "");
        reject(() -> ContainerStackCodec.decodeDiskStack("crossbow", 1, payload));
        System.out.println("PASS truncated and nested projectile patches rejected without consuming ammunition");
    }
}
