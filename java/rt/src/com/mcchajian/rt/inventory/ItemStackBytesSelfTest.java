package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import net.kyori.adventure.text.Component;

/** Verifies the public byte API as well as the document and collection envelopes. */
public final class ItemStackBytesSelfTest {
    private ItemStackBytesSelfTest() {}
    private static int checks;

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
        ++checks;
    }

    private static void reject(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Invalid input accepted");
        } catch (IllegalArgumentException expected) { ++checks; }
    }

    private static byte[] gzip(byte[] plain) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new GZIPOutputStream(bytes)) { stream.write(plain); }
        return bytes.toByteArray();
    }

    private static void registry() {
        var items = new ArrayList<ItemStack>();
        for (Material type : Material.values()) {
            if (ItemRegistryIds.idOf(type) <= 0) continue;
            var stack = new ItemStack(type);
            stack.setAmount(stack.getMaxStackSize());
            items.add(stack);
        }
        check(items.size() == ItemRegistryIds.COUNT - 1, "incomplete registry");
        ItemStack[] result = ItemStack.deserializeItemsFromBytes(ItemStack.serializeItemsAsBytes(items));
        check(result.length == items.size(), "registry length");
        for (int i = 0; i < result.length; ++i) check(items.get(i).equals(result[i]), "registry slot " + i);
        System.out.println("[item-bytes] registry " + result.length);
    }

    public static void main(String[] args) throws Exception {
        registry();
        var stack = new ItemStack(Material.DIAMOND_SWORD);
        var key = new NamespacedKey("test", "special");
        stack.editMeta(meta -> {
            meta.displayName(Component.text("Text \u0000\uD83D\uDE80"));
            meta.lore(List.of(Component.text("森林"), Component.text("line 2")));
            meta.addEnchant(Enchantment.SHARPNESS, 3, true);
            meta.getPersistentDataContainer().set(key, PersistentDataType.LIST.integers(), List.of(1, 2, 4));
        });
        byte[] single = stack.serializeAsBytes();
        check(stack.equals(ItemStack.deserializeBytes(single)), "component stack round trip");
        try (var stream = new GZIPInputStream(new ByteArrayInputStream(single))) {
            byte[] document = stream.readAllBytes();
            check(document[0] == 10 && document[1] == 0 && document[2] == 0, "named empty root");
            var root = Nbt.fromBoundedBytes(document, true, 65536, 64, 1024);
            check(((Nbt.IntTag) root.child("DataVersion")).value() == 4671, "version");
            check(((Nbt.StringTag) root.child("id")).value().equals("minecraft:diamond_sword"), "id");
            check(root.child("components").child("minecraft:custom_data")
                    .child("PublicBukkitValues").child("test:special") instanceof Nbt.ListTag, "PDC location");
        }
        // Construct a named NBT document independently of the runtime tag writer.
        byte[] stone = gzip(new byte[] {10,0,0,8,0,2,'i','d',0,15,'m','i','n','e','c','r','a','f','t',':',
                's','t','o','n','e',3,0,11,'D','a','t','a','V','e','r','s','i','o','n',0,0,18,63,0});
        check(ItemStack.deserializeBytes(stone).equals(new ItemStack(Material.STONE)), "implicit count");
        byte[] array = ItemStack.serializeItemsAsBytes(new ItemStack[]{null, stack, ItemStack.empty()});
        try (var in = new DataInputStream(new ByteArrayInputStream(array))) {
            check(in.readByte() == 1 && in.readInt() == 3 && in.readInt() == 0, "array header");
            check(in.readInt() == single.length && Arrays.equals(single, in.readNBytes(single.length)), "item frame");
            check(in.readInt() == 0 && in.available() == 0, "empty slot");
        }
        ItemStack[] restored = ItemStack.deserializeItemsFromBytes(array);
        check(restored[0].isEmpty() && restored[1].equals(stack) && restored[2].isEmpty(), "slot contents");
        check(ItemStack.deserializeItemsFromBytes(new byte[]{1, 0, 0, 0, 0}).length == 0, "empty array");

        reject(() -> ItemStack.empty().serializeAsBytes());
        reject(() -> ItemStack.deserializeBytes(null));
        reject(() -> ItemStack.deserializeBytes(Arrays.copyOf(single, single.length - 1)));
        byte[] corrupt = single.clone();
        corrupt[corrupt.length - 6] ^= 1;
        reject(() -> ItemStack.deserializeBytes(corrupt));
        byte[] huge = gzip(new byte[2 * 1024 * 1024 + 1]);
        reject(() -> ItemStack.deserializeBytes(huge));
        var root = new Nbt.CompoundTag().putString("id","minecraft:stone").putInt("DataVersion", 9999);
        byte[] future = gzip(Nbt.toNamedBytes(root, ""));
        reject(() -> ItemStack.deserializeBytes(future));
        root.putInt("DataVersion", 4671).put("components", new Nbt.CompoundTag().putInt("missing:unknown", 1));
        byte[] unsupported = gzip(Nbt.toNamedBytes(root, ""));
        reject(() -> ItemStack.deserializeBytes(unsupported));
        for (byte[] invalid : new byte[][]{null, {}, {2,0,0,0,0}, {1,127,-1,-1,-1}, {1,0,0,0,1,-1,-1,-1,-1},
                {1,0,0,0,1,127,-1,-1,-1}, Arrays.copyOf(array, array.length - 1), Arrays.copyOf(array, array.length + 1)}) {
            reject(() -> ItemStack.deserializeItemsFromBytes(invalid));
        }
        System.out.println("[item-bytes] PASS " + checks);
    }
}
