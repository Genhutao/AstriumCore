package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** One complete protocol-774 equipment slot, including the independent component patch. */
public final class MobHeadSlot {
    private static final int LIMIT = 32768;

    private MobHeadSlot() {}

    private static void validate(ItemStack stack) {
        int limit = stack.getMaxStackSize();
        if (stack.getAmount() < 1 || stack.getAmount() > limit || limit > 99 ||
                limit > 1 && ItemComponentDefaults.maxDamage(stack.getType()) > 0) {
            throw new IllegalArgumentException("Invalid mob helmet stack");
        }
    }

    public static byte[] encode(ItemStack stack) {
        byte[] result = encodeIfFits(stack);
        if (result == null) throw new IllegalArgumentException("Mob helmet is too large");
        return result;
    }

    private static byte[] encodeIfFits(ItemStack stack) {
        if (stack == null || stack.getAmount() == 0) return new byte[] {0};
        if (stack.isModItem()) throw new IllegalArgumentException("Unregistered mob helmet type");
        if (stack.getType().isAir()) return new byte[] {0};
        int id = ItemRegistryIds.idOf(stack.getType());
        if (id <= 0) throw new IllegalArgumentException("Not an item: " + stack.getType());
        validate(stack);
        var meta = (ItemMetaImpl) stack.getItemMeta();
        if (meta.getDamage() < 0) throw new IllegalArgumentException("Negative item damage");
        var out = new ByteArrayOutputStream();
        ItemComponentCodec.writeVarInt(out, stack.getAmount());
        ItemComponentCodec.writeVarInt(out, id);
        byte[] patch = ItemComponentCodec.encodePatch(meta);
        if (patch.length > LIMIT - out.size()) return null;
        out.writeBytes(patch);
        return out.toByteArray();
    }

    public static ItemStack decode(byte[] bytes) {
        if (bytes == null || bytes.length == 1 && bytes[0] == 0) return new ItemStack(Material.AIR);
        if (bytes.length < 4 || bytes.length > LIMIT) throw new IllegalArgumentException("Invalid mob helmet length");
        try {
            var in = new DataInputStream(new ByteArrayInputStream(bytes));
            int count = ItemComponentCodec.readVarInt(in);
            Material material = InventoryBridge.placementMaterial(ItemComponentCodec.readVarInt(in));
            if (material == null || count < 1 || count > 99) throw new IllegalArgumentException("Invalid mob helmet");
            var stack = new ItemStack(material, count);
            var meta = ItemComponentCodec.readPatch(in, ItemComponentCodec.Scope.ROOT);
            if (meta.getDamage() < 0 || !stack.setItemMeta(meta)) {
                throw new IllegalArgumentException("Invalid mob helmet patch");
            }
            validate(stack);
            return stack;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Truncated mob helmet slot", ex);
        }
    }

    /** Null means no replacement. A broken helmet still protected the mob on this tick. */
    public static byte[] damage(byte[] bytes) {
        ItemStack helmet = decode(bytes);
        int limit = ItemComponentDefaults.maxDamage(helmet.getType());
        if (limit <= 0) return null;
        var meta = (ItemMetaImpl) helmet.getItemMeta();
        if (meta.isUnbreakable()) return null;
        if (meta.getDamage() >= limit - 1) return new byte[] {0};
        meta.setDamage(meta.getDamage() + 1);
        if (!helmet.setItemMeta(meta)) throw new IllegalStateException("Cannot apply helmet wear");
        // Adding damage (or widening its VarInt) can cross the wire limit.
        // In that case leave the whole, still protective, original slot intact.
        return encodeIfFits(helmet);
    }
}
