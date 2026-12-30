package com.mcchajian.rt.inventory;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import static org.bukkit.persistence.PersistentDataType.*;

public final class PersistentDataSelfTest {
    private PersistentDataSelfTest() {}
    private static final NamespacedKey A = new NamespacedKey("test", "a");
    private static final NamespacedKey B = new NamespacedKey("test", "b");
    private static final NamespacedKey C = new NamespacedKey("test", "c");
    private static int checks;

    private static final PersistentDataType<int[], String> PAIR = new PersistentDataType<>() {
        public Class<int[]> getPrimitiveType() { return int[].class; }
        public Class<String> getComplexType() { return String.class; }
        public int[] toPrimitive(String value, PersistentDataAdapterContext context) {
            String[] parts = value.split("/");
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
        }
        public String fromPrimitive(int[] value, PersistentDataAdapterContext context) {
            if (value.length != 2) throw new IllegalArgumentException("Not a pair");
            return value[0] + "/" + value[1];
        }
    };

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static McPersistentDataContainer fresh() {
        return new McPersistentDataContainer(new Nbt.CompoundTag());
    }

    private static <P, T> void verify(PersistentDataType<P, T> type, T data) throws Exception {
        var from = fresh();
        from.set(A, type, data);
        var to = fresh();
        to.readFromBytes(from.serializeToBytes());
        check(to.has(A, type), "type " + type);
        check(java.util.Objects.deepEquals(data, to.get(A, type)), "round-trip " + type);
    }

    private static void adapters() throws Exception {
        verify(BYTE, (byte) -2);
        verify(SHORT, (short) -300);
        verify(INTEGER, Integer.MIN_VALUE);
        verify(LONG, Long.MAX_VALUE);
        verify(FLOAT, 0.375f);
        verify(DOUBLE, -0.25d);
        verify(STRING, "文本\u0000\uD83D\uDE80");
        verify(BOOLEAN, true);
        verify(BYTE_ARRAY, new byte[]{-1, 0, 127});
        verify(INTEGER_ARRAY, new int[]{0, 12, -30000});
        verify(LONG_ARRAY, new long[]{42000L, Long.MIN_VALUE});
        verify(PAIR, "4/-7");
        verify(LIST.bytes(), List.of((byte) 1));
        verify(LIST.shorts(), List.of((short) -3));
        verify(LIST.integers(), List.of(1, -2));
        verify(LIST.longs(), List.of(2L, 3L));
        verify(LIST.floats(), List.of(1.0f));
        verify(LIST.doubles(), List.of(0.125));
        verify(LIST.strings(), List.of("a", "b"));
        verify(LIST.booleans(), List.of(true, false, true));
        verify(LIST.listTypeFrom(PAIR), List.of("5/-6", "77/42"));
        verify(LIST.listTypeFrom(LIST.listTypeFrom(PAIR)),
                List.of(List.of("4/5"), List.of("3/1", "1/0"), List.of()));

        var p = fresh();
        p.set(A, PAIR, "9/10");
        check(p.has(A, INTEGER_ARRAY) && p.has(A, PAIR) && !p.has(A, LONG_ARRAY), "custom primitive");
        check(Arrays.equals(p.get(A, INTEGER_ARRAY), new int[]{9, 10}), "pair wire");
        check(p.get(B, PAIR) == null && p.getOrDefault(B, PAIR, "x").equals("x"), "missing");
        try {
            p.get(A, STRING);
            throw new AssertionError("accepted wrong type");
        } catch (IllegalArgumentException expected) { checks++; }
        p.set(A, LIST.strings(), List.of("x"));
        check(!p.has(A, LIST.integers()) && !p.has(A, TAG_CONTAINER_ARRAY), "list type");
        p.set(A, LIST.integers(), List.of());
        check(p.has(A, LIST.strings()) && p.get(A, LIST.strings()).isEmpty(), "empty list");
        byte[] bytes = {1, 2};
        p.set(A, LIST.byteArrays(), List.of(bytes));
        bytes[0] = 7;
        p.get(A, LIST.byteArrays()).getFirst()[1] = 9;
        check(Arrays.equals(p.get(A, LIST.byteArrays()).getFirst(), new byte[]{1, 2}), "byte[] ownership");
        p.set(A, LIST.integerArrays(), List.of(new int[]{4}));
        p.set(B, LIST.longArrays(), List.of(new long[]{Long.MAX_VALUE}));
        var clone = fresh();
        clone.readFromBytes(p.serializeToBytes());
        check(clone.get(A, LIST.integerArrays()).getFirst()[0] == 4, "int[] list");
        check(clone.get(B, LIST.longArrays()).getFirst()[0] == Long.MAX_VALUE, "long[] list");
    }

    private static void copies() throws Exception {
        var source = fresh();
        var nested = source.getAdapterContext().newPersistentDataContainer();
        nested.set(C, INTEGER, 7);
        source.set(A, TAG_CONTAINER, nested);
        source.set(B, LIST.dataContainers(), List.of(nested));
        nested.set(C, INTEGER, 99);
        source.get(A, TAG_CONTAINER).set(C, INTEGER, 42);
        check(source.get(A, TAG_CONTAINER).get(C, INTEGER) == 7, "container copies");
        check(source.get(B, TAG_CONTAINER_ARRAY)[0].get(C, INTEGER) == 7, "old array adapter");
        source.set(B, TAG_CONTAINER_ARRAY, new PersistentDataContainer[]{nested});
        nested.remove(C);
        check(source.get(B, LIST.dataContainers()).getFirst().get(C, INTEGER) == 99, "list adapter");
        var dest = fresh();
        dest.set(B, STRING, "keep");
        dest.set(C, LONG, 1L);
        source.copyTo(dest, false);
        check(dest.get(B, STRING).equals("keep") && dest.has(C) && dest.has(A), "copy missing");
        source.copyTo(dest, true);
        check(dest.has(B, TAG_CONTAINER_ARRAY) && dest.get(C, LONG) == 1L, "copy overlapping");
        dest.copyTo(dest, true);
        check(dest.getSize() == 3, "self copy");
        ((Nbt.CompoundTag) source.root().get("test:a")).putInt("test:c", 11);
        check(dest.get(A, TAG_CONTAINER).get(C, INTEGER) == 7, "deep copy destination");
        var cycle = new Nbt.CompoundTag();
        cycle.put("cycle", cycle);
        try { Nbt.copyCompound(cycle); throw new AssertionError("recursive input"); }
        catch (IllegalArgumentException expected) { checks++; }
    }

    private static void documents() throws Exception {
        var p = fresh();
        check(Arrays.equals(p.serializeToBytes(), new byte[]{10, 0, 0, 0}), "empty named root");
        p.set(A, INTEGER, 42);
        byte[] golden = {10, 0, 0, 3, 0, 6, 't','e','s','t',':','a', 0, 0, 0, 42, 0};
        check(Arrays.equals(p.serializeToBytes(), golden), "named NBT golden");
        p.set(B, BOOLEAN, true);
        p.readFromBytes(golden, false);
        check(p.has(B) && p.has(A), "merge");
        p.readFromBytes(golden);
        check(!p.has(B) && p.get(A, INTEGER) == 42, "replace");
        byte[] old = Nbt.toBytes(p.root());
        p.remove(A);
        p.readFromBytes(old);
        check(p.get(A, INTEGER) == 42, "legacy network NBT");
        for (byte[] bad : new byte[][]{null, {}, {10}, {3, 0, 0, 0, 0, 0, 0},
                Arrays.copyOf(golden, golden.length - 1), Arrays.copyOf(golden, golden.length + 1),
                {10, 0, 0, 7, 0, 1, 'x', 127, -1, -1, -1, 0},
                {10, 0, 0, 9, 0, 1, 'x', 0, 0, 0, 0, 1, 0},
                {10, 0, 0, 1, 0, 1, 'a', 1, 1, 0, 1, 'a', 2, 0}}) {
            try { p.readFromBytes(bad); throw new AssertionError("accepted malformed NBT"); }
            catch (IOException expected) { check(Arrays.equals(p.serializeToBytes(), golden), "atomic read"); }
        }
        AtomicInteger commits = new AtomicInteger();
        var backed = new McPersistentDataContainer(new Nbt.CompoundTag(), changed -> {
            if (changed.get("test:b") != null) throw new IllegalStateException("simulated failure");
            commits.incrementAndGet();
        });
        backed.set(A, INTEGER, 42);
        backed.remove(C);
        backed.root().entries().clear();
        try { backed.set(B, STRING, "bad"); throw new AssertionError("expected publication failure"); }
        catch (IllegalStateException expected) {
            check(commits.get() == 1 && !backed.has(B) && backed.get(A, INTEGER) == 42, "atomic publish");
        }
    }

    private static void item() throws Exception {
        var stack = new ItemStack(Material.DIAMOND);
        var view = stack.getPersistentDataContainer();
        check(view.isEmpty() && !stack.hasItemMeta(), "read-only empty");
        AtomicReference<PersistentDataContainer> leaked = new AtomicReference<>();
        check(stack.editPersistentDataContainer(data -> {
            data.set(A, STRING, "value");
            leaked.set(data);
        }), "edit returns success");
        leaked.get().remove(A);
        check("value".equals(view.get(A, STRING)), "live view and detached editor");
        var meta = (ItemMetaImpl) stack.getItemMeta();
        var component = meta.runtimeCustomData();
        check(component.get("test:a") == null && component.child("PublicBukkitValues").child("test:a")
                instanceof Nbt.StringTag, "Paper custom_data layout");
        component.putInt("marker", 5);
        component.putString("mod:owner", "opaque");
        stack.setItemMeta(meta);
        var restored = ItemStack.deserialize(stack.serialize());
        check(restored.isSimilar(stack), "item map restore");
        restored.editPersistentDataContainer(data -> data.remove(A));
        var after = ((ItemMetaImpl) restored.getItemMeta()).runtimeCustomData();
        check(after.get("PublicBukkitValues") == null && after.get("marker") != null
                && after.get("mod:owner") != null && restored.getPersistentDataContainer().isEmpty(), "keep foreign data");
        var prev = new Nbt.CompoundTag().putInt("test:a", 8);
        var legacy = ItemStack.deserialize(Map.of("type", "STONE", "meta", Map.of("custom-data", Nbt.toBytes(prev))));
        check(legacy.getPersistentDataContainer().get(A, INTEGER) == 8, "legacy item map migrated");
        check(!ItemStack.empty().editPersistentDataContainer(data -> { throw new AssertionError(); }), "empty stack");
        try {
            stack.editPersistentDataContainer(data -> {
                data.remove(A);
                throw new IllegalStateException("cancel");
            });
            throw new AssertionError("expected cancellation");
        } catch (IllegalStateException expected) { check(view.has(A), "atomic editor"); }
        stack.editPersistentDataContainer(data -> data.remove(A));
        check(view.isEmpty(), "removed");
    }

    public static void main(String[] args) throws Exception {
        adapters();
        copies();
        documents();
        item();
        System.out.println("[pdc] PASS " + checks);
    }
}
