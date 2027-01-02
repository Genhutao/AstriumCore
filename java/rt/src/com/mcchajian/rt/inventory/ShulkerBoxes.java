package com.mcchajian.rt.inventory;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.BlockStateCatalog;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import static com.mcchajian.rt.inventory.Nbt.*;

/** One conversion boundary between the block entity and its portable item. */
public final class ShulkerBoxes {
    private ShulkerBoxes() {}

    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    private static final Set<String> FIELDS = Set.of(
            "id", "x", "y", "z", "Items", "components", "CustomName", "keepPacked",
            "Lock", "lock", TileImage.DATA);

    static int orientation(int block, int state, int face) {
        if (face < 0 || face >= FACES.length) return PlacementStateTable.NOT_PLACEABLE;
        return BlockStateCatalog.definition(block).with(state, Map.of("facing", FACES[face]));
    }

    /** The bridge supplies the destination coordinates. It validates this whole
     * document before the block CAS, while the source inventory is still held. */
    static byte[] placement(ItemStack stack) {
        if (stack.getAmount() != 1 || !ContainerContents.isShulker(stack.getType()))
            throw new IllegalArgumentException("Expected one shulker box");
        var body = new CompoundTag().putString("id", "minecraft:shulker_box");
        var meta = (ItemMetaImpl) stack.getItemMeta();
        var contents = meta.containerContents;
        var slots = contents == null ? List.<ItemStack>of() : contents.contents();
        if (slots.size() > ContainerContents.SHULKER_SIZE)
            throw new IllegalArgumentException("Shulker box exceeds 27 slots");
        var items = new ArrayList<Tag>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            var item = slots.get(i);
            if (item.isEmpty()) continue;
            byte[] payload = ContainerStackCodec.encodeDiskStack(item);
            var row = payload.length == 0 ? new CompoundTag() : (CompoundTag) fromNamedBytes(payload);
            row.putByte("Slot", (byte) i).putString("id", item.getType().getKey().toString())
                    .putInt("count", item.getAmount());
            items.add(row);
        }
        body.put("Items", new ListTag(TAG_COMPOUND, items));
        // Keep the name live in the block state. Other supported item patches
        // stay in the block's components compound, separate from its inventory.
        if (meta.customName != null) body.put("CustomName", TileImage.text(meta.customName));
        if (meta.boxLock != null) body.put("lock", meta.boxLock.value());
        if (meta.boxValues != null) body.put(TileImage.DATA, meta.boxValues.value());
        meta.boxLock = null;
        meta.boxValues = null;
        meta.containerContents = null;
        meta.customName = null;
        if (!meta.isEmpty()) {
            var shell = new ItemStack(stack.getType());
            if (!shell.setItemMeta(meta)) throw new IllegalArgumentException("Cannot preserve shulker metadata");
            byte[] payload = ContainerStackCodec.encodeDiskStack(shell);
            if (payload.length > 0) body.put("components", ((CompoundTag) fromNamedBytes(payload)).get("components"));
        }
        return toNamedBytes(body, "");
    }

    static ContainerContents contents(ItemStack[] slots) {
        var items = new ArrayList<ItemStack>(slots.length);
        for (var item : slots) items.add(item == null ? ItemStack.empty() : item);
        var contents = ContainerContents.of(items);
        return contents == ContainerContents.EMPTY ? null : contents;
    }

    static ItemStack pack(Material type, CompoundTag tile, Component name, ItemStack[] slots) {
        if (!ContainerContents.isShulker(type) || slots.length != ContainerContents.SHULKER_SIZE)
            throw new IllegalArgumentException("Invalid shulker image");
        // Refuse any entity extension without a lossless carrier. A failed
        // conversion leaves the block, its inventory and the mining tool intact.
        if (!FIELDS.containsAll(tile.entries().keySet()))
            throw new IllegalArgumentException("Unrepresentable shulker fields: " + tile.entries().keySet());
        ItemStack result;
        if (tile.get("components") instanceof CompoundTag components) {
            if (components.get("minecraft:container") != null || components.get("container") != null)
                throw new IllegalArgumentException("Two shulker inventories");
            result = ContainerStackCodec.decodeDiskStack(type.getKey().toString(), 1,
                    toNamedBytes(new CompoundTag().put("components", components), ""));
        } else {
            if (tile.get("components") != null) throw new IllegalArgumentException("Invalid box components");
            result = new ItemStack(type);
        }
        var meta = (ItemMetaImpl) result.getItemMeta();
        if (meta.boxValues != null || meta.boxLock != null || meta.customName != null)
            throw new IllegalArgumentException("Ambiguous box metadata");
        if (tile.get(TileImage.DATA) != null) {
            if (!(tile.get(TileImage.DATA) instanceof CompoundTag values))
                throw new IllegalArgumentException("Invalid block persistent data");
            meta.boxValues = ShulkerData.values(values);
        }
        if (tile.get("lock") != null) {
            if (!(tile.get("lock") instanceof CompoundTag value) || tile.get("Lock") != null)
                throw new IllegalArgumentException("Invalid container lock");
            meta.boxLock = ShulkerData.lock(value);
        } else if (tile.get("Lock") != null) {
            if (!(tile.get("Lock") instanceof StringTag legacy))
                throw new IllegalArgumentException("Invalid legacy lock");
            if (!legacy.value().isEmpty())
                meta.boxLock = ShulkerData.lock(ContainerState.namedKey(
                        net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                                .deserialize(legacy.value())));
        }
        meta.customName = name;
        meta.containerContents = contents(slots);
        if (!result.setItemMeta(meta)) throw new IllegalArgumentException("Cannot pack shulker metadata");
        return result;
    }

    private static ItemStack read(McWorld world, int x, int y, int z, int state, long revision) {
        var tile = TileImage.read(world, x, y, z, false);
        if (tile == null || tile.first.state() != state || revision != 0 && tile.first.revision() != revision)
            throw new IllegalStateException("Stale shulker box");
        var root = tile.first.nbt();
        return pack(BlockRegistry.materialOfState(state), root, TileImage.component(root.get("CustomName")), tile.copy());
    }

    public static ItemStack drop(McWorld world, int x, int y, int z, int state) {
        return read(world, x, y, z, state, 0);
    }

    static byte[] dropPatch(int dimension, int x, int y, int z, int state, long revision) {
        var item = read(BukkitBridge.world(dimension), x, y, z, state, revision);
        return ItemComponentCodec.encodePatch((ItemMetaImpl) item.getItemMeta());
    }
}
