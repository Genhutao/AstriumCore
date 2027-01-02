package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import static com.mcchajian.rt.inventory.ItemComponentCodec.readVarInt;
import static com.mcchajian.rt.inventory.ItemComponentCodec.writeVarInt;

/**
 * Charged projectiles are a list of complete item stacks, including the
 * intangible_projectile unit marker for ammunition which cannot be recovered.
 * Only one level of ammunition is accepted. Unknown nested patches stay opaque.
 */
public final class ChargedShots implements ChargedProjectiles {
    static final int LIMIT = 64;
    static final ChargedShots EMPTY = new ChargedShots(List.of());
    private static final Material[] TYPES = {
        Material.ARROW, Material.SPECTRAL_ARROW, Material.TIPPED_ARROW, Material.FIREWORK_ROCKET
    };
    private final List<ItemStack> shots;

    public ChargedShots(List<ItemStack> source) {
        if (source.size() > LIMIT) throw new IllegalArgumentException("Too many charged projectiles");
        var entries = new ArrayList<ItemStack>(source.size());
        for (var shot : source) {
            if (shot == null || shot.isModItem() || !supported(shot.getType()) ||
                    shot.getAmount() <= 0 || shot.getAmount() > shot.getMaxStackSize() ||
                    shot.hasData(DataComponentTypes.CHARGED_PROJECTILES) || shot.hasData(DataComponentTypes.CONTAINER))
                throw new IllegalArgumentException("Invalid or nested crossbow ammunition");
            entries.add(shot.clone());
        }
        shots = List.copyOf(entries);
    }

    private static boolean supported(Material type) {
        for (var candidate : TYPES) if (type == candidate) return true;
        return false;
    }

    @Override public List<ItemStack> projectiles() { return shots.stream().map(ItemStack::clone).toList(); }
    boolean isEmpty() { return shots.isEmpty(); }
    @Override public boolean equals(Object other) {
        return other instanceof ChargedShots that && shots.equals(that.shots);
    }
    @Override public int hashCode() { return shots.hashCode(); }

    byte[] wire() {
        var out = new ByteArrayOutputStream();
        writeVarInt(out, shots.size());
        for (var shot : shots) {
            writeVarInt(out, shot.getAmount());
            writeVarInt(out, ItemRegistryIds.idOf(shot.getType()));
            out.writeBytes(ItemComponentCodec.encodePatch((ItemMetaImpl) shot.getItemMeta()));
        }
        return out.toByteArray();
    }

    static ChargedShots read(DataInputStream in) throws IOException {
        int n = readVarInt(in);
        if (n < 0 || n > LIMIT || n > in.available() / 4) throw new IOException("Invalid charged projectile count");
        var result = new ArrayList<ItemStack>(n);
        for (int i = 0; i < n; ++i) {
            int count = readVarInt(in), id = readVarInt(in);
            Material material = null;
            for (var type : TYPES) if (ItemRegistryIds.idOf(type) == id) material = type;
            if (material == null || count < 1 || count > 99) throw new IOException("Invalid charged projectile");
            var shot = new ItemStack(material, count);
            if (!shot.setItemMeta(ItemComponentCodec.readPatch(in, ItemComponentCodec.Scope.PROJECTILE))) throw new IOException("Invalid shot metadata");
            result.add(shot);
        }
        return new ChargedShots(result);
    }

    Nbt.ListTag disk() {
        var entries = new ArrayList<Nbt.Tag>(shots.size());
        for (var shot : shots) {
            var tag = new Nbt.CompoundTag().putString("id", shot.getType().getKey().toString());
            if (shot.getAmount() != 1) tag.putInt("count", shot.getAmount());
            byte[] payload = ContainerStackCodec.encodeDiskStack(shot);
            if (payload.length > 0) {
                var root = (Nbt.CompoundTag) Nbt.fromNamedBytes(payload);
                tag.put("components", root.get("components"));
            }
            entries.add(tag);
        }
        return new Nbt.ListTag(Nbt.TAG_COMPOUND, entries);
    }

    @SuppressWarnings("unchecked")
    public static ChargedShots deserialize(List<?> entries) {
        if (entries.size() > LIMIT) throw new IllegalArgumentException("Too many charged projectiles");
        var result = new ArrayList<ItemStack>(entries.size());
        for (Object entry : entries) {
            if (entry instanceof ItemStack stack) result.add(stack);
            else if (entry instanceof Map<?,?> map && !(map.get("meta") instanceof Map<?,?> meta &&
                    (meta.containsKey("charged-projectiles") || meta.containsKey("container")))) {
                result.add(ItemStack.deserialize((Map<String,Object>) map));
            } else throw new IllegalArgumentException("Invalid or nested charged projectile");
        }
        return new ChargedShots(result);
    }
}
