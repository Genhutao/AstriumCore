package net.minecraft;

import java.util.Arrays;
import java.util.Objects;

/** Open-addressed identity -> int and dense/sparse int -> object indexes. No per-entry boxing. */
final class ShadowIds {
    private ShadowIds() {}

    static void init(class_3513 m, int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("negative identity map size");
        int n = Math.max(1, capacity);
        arrays(m, new Object[n], new int[n], new Object[n]);
    }

    private static void arrays(class_3513 m, Object[] keys, int[] ids, Object[] values) {
        m.setField_15651(m.field_15651 = keys);
        m.setField_15646(m.field_15646 = ids);
        m.setField_15647(m.field_15647 = values);
    }

    static int hash(Object key, int capacity) {
        int h = System.identityHashCode(key);
        h = (h ^ (h >>> 16)) * 0x85ebca6b;
        h = (h ^ (h >>> 13)) * 0xc2b2ae35;
        return ((h ^ (h >>> 16)) & Integer.MAX_VALUE) % capacity;
    }

    static int indexOf(Object[] keys, Object key, int start) {
        if (key == null) return -1;
        int slot = start;
        do {
            Object entry = keys[slot];
            if (entry == key) return slot;
            if (entry == null) break;
            if (++slot == keys.length) slot = 0;
        } while (slot != start);
        return -1;
    }

    static int empty(Object[] keys, int start) {
        int slot = start;
        do {
            if (keys[slot] == null) return slot;
            if (++slot == keys.length) slot = 0;
        } while (slot != start);
        throw new IllegalStateException("identity map overflow");
    }

    static int next(class_3513 m) {
        int id = m.field_15649;
        while (id < m.field_15647.length && m.field_15647[id] != null) ++id;
        if (id != m.field_15649) m.setField_15649(m.field_15649 = id);
        return id;
    }

    static void grow(class_3513 m, int capacity) {
        // 重新散列只移动索引；ID、下一空位与对象身份都不变。
        if (capacity <= m.field_15651.length) throw new IllegalArgumentException("not a growth");
        Object[] keys = new Object[capacity];
        int[] ids = new int[capacity];
        Object[] values = Arrays.copyOf(m.field_15647, capacity);
        for (int i = 0; i < m.field_15651.length; ++i) {
            Object key = m.field_15651[i];
            if (key != null) {
                int slot = empty(keys, hash(key, capacity));
                keys[slot] = key;
                ids[slot] = m.field_15646[i];
            }
        }
        arrays(m, keys, ids, values);
    }

    static void put(class_3513 m, Object key, int id) {
        Objects.requireNonNull(key, "identity map key");
        if (id < 0) throw new IllegalArgumentException("negative id " + id);
        int capacity = m.field_15651.length;
        if (Math.max(id, m.field_15648 + 1) >= capacity * 0.8F) {
            // Include id itself when it lands exactly on a doubled capacity. Never wrap to zero.
            do { capacity = Math.multiplyExact(capacity, 2); } while (capacity <= id);
            grow(m, capacity);
        }
        int slot = empty(m.field_15651, hash(key, capacity));
        m.field_15651[slot] = key;
        m.field_15646[slot] = id;
        m.field_15647[id] = key;
        m.setField_15648(++m.field_15648);
        if (m.field_15649 == id) m.setField_15649(++m.field_15649);
    }

    static void clear(class_3513 m) {
        Arrays.fill(m.field_15651, null);
        Arrays.fill(m.field_15647, null);
        m.setField_15648(m.field_15648 = 0);
        m.setField_15649(m.field_15649 = 0);
    }

    static int last(class_9227 tree, Class<?> cls) {
        synchronized (tree) {
            for (Class<?> c = Objects.requireNonNull(cls); c != null; c = c.getSuperclass()) {
                int last = tree.field_49053.getInt(c);
                if (last != -1) return last;
            }
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    static int define(class_9227 tree, Class<?> cls) {
        synchronized (tree) {
            int result = last(tree, cls) + 1;
            tree.field_49053.put(cls, result);
            return result;
        }
    }
}
