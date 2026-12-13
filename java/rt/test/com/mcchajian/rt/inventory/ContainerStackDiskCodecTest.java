package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.Nbt.*;

import java.util.Arrays;
import java.util.List;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/** Standalone regression test for converting between persistent NBT and runtime item metadata. */
public final class ContainerStackDiskCodecTest {
    private static final String SWORD = "minecraft:diamond_sword";

    public static void main(final String[] args) {
        final var plain = ContainerStackCodec.decodeDiskStack("stone", 64, disk(new CompoundTag()));
        check(plain.getType() == Material.STONE && plain.getAmount() == 64, "plain stack");
        check(ContainerStackCodec.encodeDiskStack(plain).length == 0, "prototype-only sentinel");
        final var resized = decode("stone", 70, "max_stack_size", new IntTag(80));
        check(resized.getMaxStackSize() == 80 && resized.getAmount() == 70, "max stack size override");
        check(ContainerStackCodec.encodeDiskStack(resized).length > 0, "override needs a disk payload");

        final var custom = new CompoundTag().put("PublicBukkitValues", new CompoundTag()
                .put("test:ints", new IntArrayTag(new int[] {Integer.MIN_VALUE, 0, Integer.MAX_VALUE}))
                .put("test:longs", new LongArrayTag(new long[] {Long.MIN_VALUE, Long.MAX_VALUE}))
                .put("test:list", new ListTag(TAG_COMPOUND, List.of(new CompoundTag()
                        .put("bytes", new ByteArrayTag(new byte[] {0, -4}))))));
        final var components = new CompoundTag().put("minecraft:custom_data", custom)
                .putString("minecraft:custom_name", "Blade \u0000\uD83D\uDDE1")
                .put("minecraft:item_name", new CompoundTag().putString("color", "aqua")
                        .putString("text", "Styled")).putInt("minecraft:damage", 180)
                .put("minecraft:lore", new ListTag(TAG_COMPOUND, List.of(
                        new CompoundTag().putString("", "Plain"), new CompoundTag().putString("text", "Bold")
                                .putByte("bold", (byte) 1))))
                .put("minecraft:enchantments", new CompoundTag().putInt("minecraft:sharpness", 4))
                .put("minecraft:unbreakable", new CompoundTag())
                .put("minecraft:custom_model_data", new CompoundTag().put("floats",
                        new ListTag(TAG_FLOAT, List.of(new FloatTag(512)))))
                .putInt("minecraft:repair_cost", 200).putByte("minecraft:enchantment_glint_override", (byte) 0);
        final var stack = ContainerStackCodec.decodeDiskStack(SWORD, 1, payload(components));
        final var meta = (ItemMetaImpl) stack.getItemMeta();
        check(meta.customName.equals(Component.text("Blade \u0000\uD83D\uDDE1")), "literal custom name");
        check(meta.itemName.equals(Component.text("Styled", NamedTextColor.AQUA)), "reordered styled text");
        check(meta.lore.size() == 2 && meta.lore.getFirst().equals(Component.text("Plain")), "mixed lore");
        check(meta.damage == 180 && meta.repairCost == 200 && meta.customModelData == 512, "integer metadata");
        check(meta.unbreakable && Boolean.FALSE.equals(meta.glintOverride), "explicit false and unit metadata");
        check(meta.enchantments.get(Enchantment.SHARPNESS) == 4, "enchantment level");
        final byte[] encoded = ContainerStackCodec.encodeDiskStack(stack);
        check(encoded[0] == TAG_COMPOUND && encoded[1] == 0 && encoded[2] == 0, "named-root NBT header");
        final byte[] networkNbt = Arrays.copyOfRange(encoded, 2, encoded.length);
        networkNbt[0] = TAG_COMPOUND;
        final var root = (CompoundTag) Nbt.fromBytes(networkNbt);
        check(root.entries().keySet().equals(java.util.Set.of("components")), "disk payload keys");
        check(Arrays.equals(Nbt.toBytes(custom), Nbt.toBytes(root.get("components").child("minecraft:custom_data"))),
                "typed nested custom data");
        check(Arrays.equals(encoded, ContainerStackCodec.encodeDiskStack(
                ContainerStackCodec.decodeDiskStack(SWORD, 1, encoded))), "stable re-encoding");

        rejected(() -> decode(SWORD, 1, "!minecraft:damage", new CompoundTag()), "component removal");
        rejected(() -> decode(SWORD, 1, "stored_enchantments", new CompoundTag()), "unsupported runtime component");
        rejected(() -> decode(SWORD, 1, "custom_data", new CompoundTag()), "lost empty custom_data");
        rejected(() -> decode(SWORD, 1, "lore", new ListTag(TAG_END, List.of())), "lost empty lore");
        rejected(() -> decode(SWORD, 1, "enchantments", new CompoundTag()), "lost empty enchantments");
        rejected(() -> decode(SWORD, 1, "custom_model_data", new CompoundTag().put("floats",
                new ListTag(TAG_FLOAT, List.of(new FloatTag(1.25f))))), "fractional custom_model_data");
        rejected(() -> decode(SWORD, 1, "custom_model_data", new CompoundTag().put("floats",
                new ListTag(TAG_FLOAT, List.of(new FloatTag(1), new FloatTag(2))))), "extra floats");
        rejected(() -> decode(SWORD, 1, "custom_model_data", new CompoundTag().put("flags",
                new ListTag(TAG_BYTE, List.of(new ByteTag((byte) 1))))), "unsupported model flags");
        rejected(() -> ContainerStackCodec.decodeDiskStack("stone", 65, new byte[0]), "excess count");
        rejected(() -> ContainerStackCodec.decodeDiskStack("stone", 1,
                disk(new CompoundTag().putByte("Slot", (byte) 0))), "inline slot");
        rejected(() -> ContainerStackCodec.decodeDiskStack("stone", 1, new byte[] {TAG_COMPOUND, 0, 0}),
                "truncated named root");
        meta.customModelData = 16_777_217;
        stack.setItemMeta(meta);
        rejected(() -> ContainerStackCodec.encodeDiskStack(stack), "runtime integer rounded by wire float");
        meta.customModelData = Integer.MAX_VALUE;
        stack.setItemMeta(meta);
        rejected(() -> ContainerStackCodec.encodeDiskStack(stack), "legacy integer saturation masks rounded float");
        rejected(() -> ContainerStackCodec.encodeDiskStack(new ItemStack(Material.AIR)), "air stack");
        System.out.println("CONTAINER-STACK-DISK-CODEC-OK");
    }

    private static ItemStack decode(final String id, final int count, final String key, final Tag value) {
        return ContainerStackCodec.decodeDiskStack(id, count, payload(new CompoundTag().put(key, value)));
    }

    private static byte[] payload(final CompoundTag components) {
        return disk(new CompoundTag().put("components", components));
    }

    private static byte[] disk(final CompoundTag root) {
        final byte[] network = Nbt.toBytes(root);
        final byte[] disk = new byte[network.length + 2];
        disk[0] = TAG_COMPOUND;
        System.arraycopy(network, 1, disk, 3, network.length - 1);
        return disk;
    }

    private static void rejected(final Runnable action, final String description) {
        try {
            action.run();
        } catch (final IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("accepted " + description);
    }

    private static void check(final boolean ok, final String description) {
        if (!ok) {
            throw new AssertionError(description);
        }
    }
}
