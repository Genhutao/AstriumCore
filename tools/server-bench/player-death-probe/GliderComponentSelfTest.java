package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Test both wire headers independently of the implementation's own decoder. */
public final class GliderComponentSelfTest {
    private static final byte[] DEFAULT = {0, 0};
    private static final byte[] ADD = {1, 0, 34};
    private static final byte[] REMOVE = {0, 1, 34};

    private static void verify(ItemStack stack, boolean enabled, boolean overridden, byte[] wire) {
        var key = DataComponentTypes.GLIDER;
        assert stack.hasData(key) == enabled;
        assert stack.getDataTypes().contains(key) == enabled;
        assert stack.isDataOverridden(key) == overridden;
        assert Arrays.equals(stack.componentPatchBytes(), wire) : Arrays.toString(stack.componentPatchBytes());
        assert stack.equals(stack.clone());
        assert stack.equals(ItemStack.deserialize(stack.serialize())) : stack.serialize();
        var copy = new ItemStack(stack.getType());
        assert copy.setItemMeta(ItemComponentCodec.decodePatch(wire));
        assert copy.equals(stack) && stack.hashCode() == copy.hashCode();
        var disk = ContainerStackCodec.encodeDiskStack(stack);
        var restored = ContainerStackCodec.decodeDiskStack(stack.getType().name().toLowerCase(Locale.ROOT), 1, disk);
        assert restored.equals(stack);
        assert Arrays.equals(restored.componentPatchBytes(), wire);
    }

    private static void reject(byte... bytes) {
        try {
            ItemComponentCodec.decodePatch(bytes);
            throw new AssertionError("accepted invalid patch " + Arrays.toString(bytes));
        } catch (IllegalStateException | UnsupportedOperationException | java.io.UncheckedIOException expected) {}
    }

    public static void main(String[] args) {
        var key = DataComponentTypes.GLIDER;
        var wing = new ItemStack(Material.ELYTRA);
        verify(wing, true, false, DEFAULT);
        wing.unsetData(key);
        verify(wing, false, true, REMOVE);
        var twin = new ItemStack(Material.ELYTRA);
        twin.copyDataFrom(wing, key::equals);
        verify(twin, false, true, REMOVE);
        twin.setData(key);
        verify(twin, true, false, DEFAULT);
        wing.setDurability((short) 430);
        verify(wing, false, true, new byte[] {1, 1, 3, (byte) 0xae, 3, 34});
        wing.resetData(key);
        verify(wing, true, false, new byte[] {1, 0, 3, (byte) 0xae, 3});

        var armor = new ItemStack(Material.LEATHER_CHESTPLATE);
        verify(armor, false, false, DEFAULT);
        var meta = armor.getItemMeta();
        meta.setGlider(true);
        assert !armor.hasData(key) && meta.isGlider();
        assert armor.setItemMeta(meta);
        verify(armor, true, true, ADD);
        armor.editMeta(m -> m.setGlider(false));
        verify(armor, false, false, DEFAULT);
        armor.setData(key);
        armor.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, false);
        assert Boolean.FALSE.equals(armor.getData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE));
        verify(armor, true, true, new byte[] {2, 0, 21, 0, 34});
        armor.unsetData(key);
        verify(armor, false, false, new byte[] {1, 0, 21, 0});
        reject(new byte[] {2, 0, 34, 34});
        reject(new byte[] {1, 1, 34, 34});
        reject(new byte[] {0, 2, 34, 34});
        reject(new byte[] {0, 1, 33});
        reject(new byte[] {0, 1});
        reject(new byte[] {0, 1, 34, 0});
        reject(new byte[] {1, 0, 11, (byte)0xff, (byte)0xff, (byte)0xff, (byte)0xff, 7});
        reject(new byte[] {0, 1, (byte)0xa2, (byte)0x80, (byte)0x80, (byte)0x80, 0x10});
        System.out.println("PASS glider add/remove/reset, wire headers, exact disk and Bukkit round trips, invalid patch rejection");
    }
}
