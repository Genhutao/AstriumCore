package com.mcchajian.rt.inventory;

import static io.papermc.paper.datacomponent.DataComponentTypes.CHARGED_PROJECTILES;
import static io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER;
import static io.papermc.paper.datacomponent.item.ItemContainerContents.containerContents;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;

/** Standalone checks for component 73, independently of menu and block commits. */
public final class ContainerContentsSelfTest {
    private static int assertions;

    private static void check(boolean condition, String text) {
        if (!condition) throw new AssertionError(text);
        assertions++;
    }

    private static void invalid(Runnable test) {
        try {
            test.run();
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException | java.io.UncheckedIOException expected) {
            assertions++;
            return;
        }
        throw new AssertionError("malformed item was accepted");
    }

    private static byte[] patch(ItemStack stack) {
        return ItemComponentCodec.encodePatch((ItemMetaImpl) stack.getItemMeta());
    }

    private static void roundTrip(ItemStack stack) {
        var wire = patch(stack);
        var copy = new ItemStack(stack.getType());
        check(copy.setItemMeta(ItemComponentCodec.decodePatch(wire)), "cannot set patch");
        check(MobHeadSlot.decode(MobHeadSlot.encode(stack)).equals(stack), "equipment slot round trip");
        check(copy.equals(stack) && copy.hashCode() == stack.hashCode(), "wire metadata");
        check(Arrays.equals(patch(copy), wire), "wire drift");
        check(ItemStack.deserializeBytes(stack.serializeAsBytes()).equals(stack), "bytes");
        check(ItemStack.deserialize(stack.serialize()).equals(stack), "Bukkit map");
        String id = "minecraft:" + stack.getType().name().toLowerCase(java.util.Locale.ROOT);
        byte[] bytes = ContainerStackCodec.encodeDiskStack(stack);
        var reloaded = ContainerStackCodec.decodeDiskStack(id, 1, bytes);
        check(reloaded.equals(stack), "disk drift");
        check(Arrays.equals(patch(reloaded), wire), "disk to network");
    }

    private static byte[] diskList(Nbt.Tag... rows) {
        var value = new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of(rows));
        var components = new Nbt.CompoundTag().put("minecraft:container", value);
        return Nbt.toNamedBytes(new Nbt.CompoundTag().put("components", components), "");
    }

    private static Nbt.CompoundTag diskSlot(int i, Nbt.Tag item) {
        return new Nbt.CompoundTag().putInt("slot", i).put("item", item);
    }

    private static void badDisk(byte[] bytes) {
        invalid(() -> ContainerStackCodec.decodeDiskStack("shulker_box", 1, bytes));
    }

    public static void main(String[] args) {
        var stone = new ItemStack(Material.STONE, 6);
        var built = containerContents().add(ItemStack.empty()).add(stone);
        stone.setAmount(17);
        var values = built.add(ItemStack.empty()).build();
        check(values.contents().size() == 2 && values.contents().getFirst().isEmpty(), "trim trailing holes");
        values.contents().getLast().setAmount(13);
        check(values.contents().getLast().getAmount() == 6, "no alias to input or output");
        invalid(() -> values.contents().clear());
        var simple = new ItemStack(Material.SHULKER_BOX);
        simple.setData(CONTAINER, values);
        check(Arrays.equals(patch(simple), new byte[]{1, 0, 73, 2, 0, 6, 1, 0, 0}), "sparse stone wire");
        roundTrip(simple);
        var potion = new ItemStack(Material.POTION);
        potion.editMeta(org.bukkit.inventory.meta.PotionMeta.class, m -> m.setBasePotionType(PotionType.HEALING));
        var bow = new ItemStack(Material.CROSSBOW);
        bow.setData(CHARGED_PROJECTILES, ChargedProjectiles.chargedProjectiles(List.of(new ItemStack(Material.ARROW))));
        var tool = new ItemStack(Material.DIAMOND_PICKAXE);
        tool.editMeta(m -> {
            ((Damageable) m).setDamage(72);
            m.addEnchant(Enchantment.EFFICIENCY, 4, true);
            m.getPersistentDataContainer().set(NamespacedKey.minecraft("deposit"), PersistentDataType.INTEGER, 30);
        });
        var book = new ItemStack(Material.ENCHANTED_BOOK);
        book.editMeta(org.bukkit.inventory.meta.EnchantmentStorageMeta.class,
                      m -> m.addStoredEnchant(Enchantment.MENDING, 1, true));
        var payload = new ArrayList<>(Collections.nCopies(27, ItemStack.empty()));
        payload.set(0, bow);
        payload.set(7, potion);
        payload.set(12, book);
        payload.set(26, tool);
        int boxes = 0;
        for (var material : Material.values()) {
            if (!ContainerContents.isShulker(material) || ItemRegistryIds.idOf(material) <= 0) continue;
            ++boxes;
            var box = new ItemStack(material);
            check(box.getData(CONTAINER) != null && box.getData(CONTAINER).contents().isEmpty(), "default " + material);
            invalid(() -> containerContents(List.of(box)));
            box.setData(CONTAINER, containerContents().addAll(payload));
            check(box.hasData(CONTAINER) && box.getDataTypes().contains(CONTAINER), "component type");
            check(box.getData(CONTAINER).contents().equals(payload), "indexed slots");
            roundTrip(box);
            invalid(() -> containerContents(List.of(box)));
            box.resetData(CONTAINER);
            check(box.getData(CONTAINER).contents().isEmpty() && Arrays.equals(patch(box), new byte[]{0, 0}), "reset");
        }
        check(boxes == 17, "color registry");
        var locked = new ItemStack(Material.CYAN_SHULKER_BOX);
        locked.setData(CONTAINER, containerContents(payload));
        var crystal = (ShulkerMeta) locked.getItemMeta();
        var table = new Nbt.CompoundTag().putInt("probe:value", 25);
        var key = new Nbt.CompoundTag().putString("items", "minecraft:stick");
        crystal.boxValues = ShulkerData.values(table);
        crystal.boxLock = ShulkerData.lock(key);
        check(crystal.hasBlockState() && locked.setItemMeta(crystal), "state meta");
        crystal.clearBlockState();
        check(!crystal.hasBlockState() && ((ShulkerMeta)locked.getItemMeta()).hasBlockState(), "state clone");
        table.putInt("probe:value", 99);
        key.putString("items", "minecraft:clock");
        var firstState = (ShulkerMeta) locked.getItemMeta();
        check(TileImage.number(firstState.boxValues.value(), "probe:value", 0) == 25, "immutable tile PDC");
        check(((Nbt.StringTag) firstState.boxLock.value().get("items")).value().equals("minecraft:stick"), "immutable lock");
        roundTrip(locked);
        var different = locked.clone();
        different.setType(Material.RED_SHULKER_BOX);
        check(((ShulkerMeta)different.getItemMeta()).material == Material.RED_SHULKER_BOX, "changed color");
        roundTrip(different);
        var bad = firstState.boxValues.disk();
        bad.putString("id", "minecraft:chest");
        invalid(() -> ShulkerData.fromDisk(ItemComponentCodec.BLOCK_ENTITY_DATA, Nbt.toBytes(bad)));
        bad.putString("id", "minecraft:shulker_box").putInt("x", 1);
        invalid(() -> ShulkerData.fromDisk(ItemComponentCodec.BLOCK_ENTITY_DATA, Nbt.toBytes(bad)));
        invalid(() -> ItemComponentCodec.decodePatch(new byte[]{1, 0, 58, 22, 10, 0}));
        invalid(() -> ItemComponentCodec.decodePatch(new byte[]{1, 0, 58, 24, 10, 0}));
        invalid(() -> ItemComponentCodec.decodePatch(new byte[]{1, 0, 76, 10, 0}));
        invalid(() -> ItemComponentCodec.decodePatch(new byte[]{1, 0, 76, 1, 1}));
        var max = new ArrayList<>(Collections.nCopies(256, ItemStack.empty()));
        max.set(255, stone);
        check(containerContents(max).contents().size() == 256, "generic component capacity");
        invalid(() -> containerContents().addAll(max).add(stone));
        invalid(() -> containerContents(Collections.nCopies(257, stone)));
        invalid(() -> containerContents(List.of(new ItemStack(Material.STONE, 65))));
        invalid(() -> containerContents().add(null));
        var nested = new ItemStack(Material.STONE);
        nested.setData(CONTAINER, values);
        invalid(() -> containerContents(List.of(nested)));
        for (byte[] broken : new byte[][]{
                {1, 0, 73, 1}, {1, 0, 73, 1, 1, 0, 0, 0}, {1, 0, 73, 1, 65, 1, 0, 0},
                {2, 0, 73, 0, 73, 0}, {1, 0, 73, 1, 1, 1, 1, 0, 73, 0},
                {1, 0, 73, 1, 1, 1, 0, 0, 1}, {1, 0, 73, (byte) 129, 2}
        }) invalid(() -> ItemComponentCodec.decodePatch(broken));
        var item = new Nbt.CompoundTag().putString("id", "minecraft:apple");
        badDisk(diskList(diskSlot(-1, item)));
        badDisk(diskList(diskSlot(256, item)));
        badDisk(diskList(diskSlot(3, item), diskSlot(3, item)));
        badDisk(diskList(diskSlot(2, item).putInt("extra", 1)));
        badDisk(diskList(diskSlot(0, new Nbt.CompoundTag().putString("id", "minecraft:red_shulker_box"))));
        item.put("components", new Nbt.CompoundTag().put("minecraft:container", new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of())));
        badDisk(diskList(diskSlot(0, item)));
        System.out.println("PASS container contents " + assertions + " checks, " + boxes + " colors");
    }
}
