package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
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
 * Value of minecraft:container. The stream is dense up to the last used slot.
 * Disk records are sparse and each has its own explicit slot index.
 */
public final class ContainerContents implements ItemContainerContents {
    public static final int MAX_SIZE = 256;
    static final int SHULKER_SIZE = 27;
    static final ContainerContents EMPTY = new ContainerContents(List.of());
    private final List<ItemStack> slots;

    private ContainerContents(List<ItemStack> slots) {
        this.slots = List.copyOf(slots);
    }

    public static boolean isShulker(Material material) {
        return material != null && TileImage.type(material) == org.bukkit.event.inventory.InventoryType.SHULKER_BOX;
    }

    public static ContainerContents of(List<ItemStack> source) {
        if (source.size() > MAX_SIZE) throw new IllegalArgumentException("Too many container slots");
        var copy = new ArrayList<ItemStack>(source.size());
        int used = 0;
        for (var item : source) {
            if (item == null) throw new IllegalArgumentException("Null container slot");
            if (item.isEmpty()) {
                copy.add(ItemStack.empty());
                continue;
            }
            if (item.isModItem() || ItemRegistryIds.idOf(item.getType()) <= 0 ||
                    item.getAmount() > Math.min(99, item.getMaxStackSize()) || isShulker(item.getType()) ||
                    item.hasData(DataComponentTypes.CONTAINER))
                throw new IllegalArgumentException("Invalid or nested container item " + item.getType());
            copy.add(item.clone());
            used = copy.size();
        }
        return used == 0 ? EMPTY : new ContainerContents(copy.subList(0, used));
    }

    @Override public List<ItemStack> contents() {
        return slots.stream().map(ItemStack::clone).toList();
    }

    @Override public boolean equals(Object other) {
        return other instanceof ContainerContents that && slots.equals(that.slots);
    }

    @Override public int hashCode() { return slots.hashCode(); }

    byte[] wire() {
        var out = new ByteArrayOutputStream();
        writeVarInt(out, slots.size());
        for (var item : slots) {
            writeVarInt(out, item.getAmount());
            if (item.isEmpty()) continue;
            writeVarInt(out, ItemRegistryIds.idOf(item.getType()));
            out.writeBytes(ItemComponentCodec.encodePatch((ItemMetaImpl) item.getItemMeta()));
        }
        return out.toByteArray();
    }

    static ContainerContents read(DataInputStream in) throws IOException {
        int size = readVarInt(in);
        if (size < 0 || size > MAX_SIZE || size > in.available())
            throw new IOException("Invalid container slot count " + size);
        var slots = new ArrayList<ItemStack>(size);
        for (int i = 0; i < size; ++i) {
            int n = readVarInt(in);
            if (n == 0) {
                slots.add(ItemStack.empty());
                continue;
            }
            if (n < 1 || n > 99) throw new IOException("Invalid contained item count");
            var material = InventoryBridge.placementMaterial(readVarInt(in));
            if (material == null || isShulker(material)) throw new IOException("Invalid contained item");
            var item = new ItemStack(material, n);
            if (!item.setItemMeta(ItemComponentCodec.readPatch(in, ItemComponentCodec.Scope.SLOT)))
                throw new IOException("Invalid contained item metadata");
            slots.add(item);
        }
        return of(slots);
    }

    Nbt.ListTag disk() {
        var result = new ArrayList<Nbt.Tag>(slots.size());
        for (int i = 0; i < slots.size(); ++i) {
            var item = slots.get(i);
            if (item.isEmpty()) continue;
            var tag = new Nbt.CompoundTag().putString("id", item.getType().getKey().toString());
            if (item.getAmount() != 1) tag.putInt("count", item.getAmount());
            byte[] payload = ContainerStackCodec.encodeDiskStack(item);
            if (payload.length != 0) {
                var data = (Nbt.CompoundTag) Nbt.fromNamedBytes(payload);
                tag.put("components", data.get("components"));
            }
            result.add(new Nbt.CompoundTag().putInt("slot", i).put("item", tag));
        }
        return new Nbt.ListTag(Nbt.TAG_COMPOUND, result);
    }

    @SuppressWarnings("unchecked")
    public static ContainerContents deserialize(List<?> values) {
        if (values.size() > MAX_SIZE) throw new IllegalArgumentException("Too many container slots");
        var result = new ArrayList<ItemStack>(values.size());
        for (Object value : values) {
            if (value instanceof ItemStack stack) result.add(stack);
            else if (value instanceof Map<?,?> item && !(item.get("meta") instanceof Map<?,?> meta &&
                    meta.containsKey("container"))) {
                result.add(ItemStack.deserialize((Map<String,Object>) item));
            } else throw new IllegalArgumentException("Invalid or nested container item");
        }
        return of(result);
    }
}
