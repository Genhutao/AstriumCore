package com.mcchajian.rt.inventory;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.bukkit.Material;

import static com.mcchajian.rt.inventory.ItemComponentCodec.*;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Standalone tests for creative write boundaries. The TCP probe also checks slot resynchronization. */
public final class CreativeStackCodecTest {
    private static final Material BOX = Material.RED_SHULKER_BOX;
    private static final String PDC = "PublicBukkitValues";
    private static int checks;

    private record Field(int id, byte[] value) {}

    private static byte[] varints(int... values) {
        var out = new ByteArrayOutputStream();
        for (int value : values) writeVarInt(out, value);
        return out.toByteArray();
    }

    private static byte[] patch(Field... fields) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(varints(fields.length, 0));
        for (Field field : fields) {
            out.writeBytes(varints(field.id(), field.value().length));
            out.writeBytes(field.value());
        }
        return out.toByteArray();
    }

    private static Field tag(int id, Tag value) { return new Field(id, toBytes(value)); }

    private static Field tile(int id, CompoundTag value) {
        var out = new ByteArrayOutputStream();
        writeVarInt(out, id);
        out.writeBytes(toBytes(value));
        return new Field(BLOCK_ENTITY_DATA, out.toByteArray());
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
        checks++;
    }

    private static void reject(Material material, int count, byte[] bytes, String reason) {
        try {
            CreativeStackCodec.decode(material, count, bytes);
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("Accepted " + reason);
    }

    private static void reject(Field field, String reason) { reject(BOX, 1, patch(field), reason); }

    private static Field contents(int slots, Material material) {
        var out = new ByteArrayOutputStream();
        writeVarInt(out, slots);
        for (int i = 1; i < slots; i++) out.write(0);
        out.writeBytes(varints(3, ItemRegistryIds.idOf(material), 0, 0));
        return new Field(CONTAINER, out.toByteArray());
    }

    public static void main(String[] args) {
        var normal = patch(new Field(DAMAGE, varints(4)), new Field(UNBREAKABLE, varints()));
        var sword = CreativeStackCodec.decode(Material.DIAMOND_SWORD, 1, normal);
        check(((ItemMetaImpl) sword.getItemMeta()).damage == 4, "damage and unit field");
        // Both concatenations yield (DAMAGE,4,UNBREAKABLE), even though the
        // forged patch claims damage is empty and the unit has a payload.
        reject(Material.DIAMOND_SWORD, 1,
                patch(new Field(DAMAGE, varints()), new Field(UNBREAKABLE, varints(4))),
                "adjacent field borrowing");
        reject(Material.DIAMOND_SWORD, 1, Arrays.copyOf(normal, normal.length - 1), "truncated field");
        reject(Material.DIAMOND_SWORD, 1, Arrays.copyOf(normal, normal.length + 1), "trailing field");
        reject(Material.DIAMOND_SWORD, 2, normal, "nonstackable count");
        reject(BOX, 1, varints(1, 0, 999, 0), "unknown component");
        reject(BOX, 1, varints(1, 0, DAMAGE, -1), "negative length");
        reject(BOX, 1, varints(1, 0, DAMAGE, Integer.MAX_VALUE), "huge length");
        reject(BOX, 1, varints(0, 1, DAMAGE), "unrepresentable removal");
        reject(BOX, 1, varints(1, 1, GLIDER, 0, GLIDER), "added and removed");
        reject(BOX, 1, varints(0, 2, GLIDER, GLIDER), "duplicate removal");
        reject(BOX, 1, varints(0, 0), "empty patch");
        reject(Material.AIR, 1, normal, "air stack");

        String text = "钥匙 \u0000\uD83D\uDD11";
        var literal = tag(CUSTOM_NAME, new StringTag(text));
        var predicate = new CompoundTag().putString("items", "minecraft:stick")
                .put("components", new CompoundTag().putString("minecraft:custom_name", text));
        var lock = tag(LOCK, predicate);
        byte[] blob = new byte[8192];
        for (int i = 0; i < blob.length; i++) blob[i] = (byte) i;
        var marker = new CompoundTag().put(PDC, new CompoundTag().putInt("test:value", 71));
        var itemPdc = tag(CUSTOM_DATA, new CompoundTag().put(PDC,
                new CompoundTag().put("test:bytes", new ByteArrayTag(blob)).putInt("test:value", 73)));
        var payload = patch(lock, contents(27, Material.DIAMOND), tile(24, marker), itemPdc, literal);
        var box = CreativeStackCodec.decode(BOX, 1, payload);
        byte[] disk = ContainerStackCodec.encodeDiskStack(box);
        check(disk.length > 8192, "large item persisted");
        var saved = ContainerStackCodec.decodeDiskStack("minecraft:red_shulker_box", 1, disk);
        check(Arrays.equals(ContainerStackCodec.encodeDiskStack(saved), disk), "stable disk readback");
        var meta = (ItemMetaImpl) saved.getItemMeta();
        check(meta.containerContents.contents().get(26).getAmount() == 3, "last slot");
        check(Arrays.equals(meta.boxValues.wire(), tile(24, marker).value()), "distinct tile PDC");
        var key = meta.boxLock.value().child("components").child("minecraft:custom_name").child("text");
        check(key instanceof StringTag name && text.equals(name.value()), "literal and modified UTF-8");

        reject(Material.STONE, 1, payload, "tile components on stone");
        reject(BOX, 2, payload, "stacked filled box");
        reject(BOX, 1, patch(lock, lock), "duplicate component above 63");
        reject(tile(0, marker), "wrong tile type");
        reject(tile(24, new CompoundTag().putString("id", "minecraft:shulker_box")
                .put(PDC, new CompoundTag().putInt("test:value", 71))), "extra tile field");
        reject(contents(28, Material.DIAMOND), "slot 27");
        reject(contents(1, Material.BLUE_SHULKER_BOX), "nested box");
        reject(tag(LOCK, new CompoundTag()), "empty predicate");
        reject(tag(LOCK, new CompoundTag().putString("items", "minecraft:missing")), "unknown material");
        reject(tag(LOCK, new CompoundTag().putString("items", "minecraft:air")), "air predicate");
        reject(tag(LOCK, new CompoundTag().put("components",
                new CompoundTag().putString("minecraft:custom_name", ""))), "empty lock name");
        reject(tag(LOCK, predicate.putInt("extra", 1)), "unknown lock condition");
        reject(new Field(CUSTOM_DATA, new byte[] {10, 7, 0, 1, 'x', 0x7f, -1, -1, -1, 0}),
                "array exceeds remaining bytes");
        reject(new Field(CUSTOM_DATA, new byte[] {10, 1, 0, 1, 'x', 1, 1, 0, 1, 'x', 2, 0}),
                "duplicate NBT keys");
        var nested = new CompoundTag();
        for (int i = 0; i < 32; i++) nested = new CompoundTag().put("child", nested);
        reject(tag(CUSTOM_DATA, nested), "depth budget");
        reject(new Field(CUSTOM_DATA, new byte[CreativeStackCodec.MAX_PATCH_BYTES]), "byte budget");
        System.out.println("PASS creative stack " + checks + " checks");
    }
}
