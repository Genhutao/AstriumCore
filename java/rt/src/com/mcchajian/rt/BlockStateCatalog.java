package com.mcchajian.rt;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Vanilla block state metadata shared by commands and the Bukkit data API.
 * The host registry is immutable. Reading one string never builds a whole palette.
 */
public final class BlockStateCatalog {
    private BlockStateCatalog() {}

    private static final class Names {
        static final AtomicReferenceArray<String> canonical = new AtomicReferenceArray<>(BlockRegistry.STATE_COUNT);
    }

    public static String canonical(int state) {
        var cache = Names.canonical;
        if (state < 0 || state >= cache.length()) throw new IllegalArgumentException("Unknown block state " + state);
        String name = cache.get(state);
        if (name != null) return name;
        name = NativeBridge.blockStateString(state);
        if (name == null) throw new IllegalStateException("Cannot serialize registered block state " + state);
        return cache.compareAndSet(state, null, name) ? name : cache.get(state);
    }

    private static final class Blocks {
        static final AtomicReferenceArray<Definition> definitions = new AtomicReferenceArray<>(BlockRegistry.BLOCK_COUNT);
    }

    /** The generated registry gives each block one contiguous state range.
     * Its default can be anywhere in the range. Block indices themselves
     * are not ordered by state ID. */
    private static Definition describe(int block) {
        int count = BlockRegistry.STATE_COUNT;
        int seed = BlockRegistry.hasDefaultTable() ? BlockRegistry.defaultState(block) : -1;
        if (seed < 0 || seed >= count || BlockRegistry.blockOfState(seed) != block) {
            // Standalone hosts may only export the state-to-block table.
            seed = 0;
            while (seed < count && BlockRegistry.blockOfState(seed) != block) ++seed;
            if (seed == count)
                throw new IllegalArgumentException("No registered block states for index " + block);
        }
        int start = seed, end = seed;
        while (start > 0 && BlockRegistry.blockOfState(start - 1) == block) --start;
        while (end + 1 < count && BlockRegistry.blockOfState(end + 1) == block) ++end;
        return new Definition(start, end);
    }

    /** No shared catalog lock. Concurrent first readers publish one definition. */
    public static Definition definition(int block) {
        var cache = Blocks.definitions;
        if (block < 0 || block >= cache.length())
            throw new IllegalArgumentException("No registered block states for index " + block);
        var found = cache.get(block);
        if (found != null) return found;
        var created = describe(block);
        return cache.compareAndSet(block, null, created) ? created : cache.get(block);
    }

    /** A read parses just its own state. Enumerating choices or modifying
     * properties needs an index over the registered combinations. */
    public static final class Definition {
        private final int first;
        private final AtomicReferenceArray<Map<String, String>> entries;
        private volatile Index index;

        private record Index(Map<Map<String, String>, Integer> states, Map<String, Set<String>> allowed) {}

        private Definition(int first, int last) {
            this.first = first;
            this.entries = new AtomicReferenceArray<>(last - first + 1);
        }

        private Index index() {
            var result = index;
            return result == null ? buildIndex() : result;
        }

        private synchronized Index buildIndex() {
            if (index != null) return index;
            var states = new HashMap<Map<String, String>, Integer>(entries.length() * 2);
            var domains = new LinkedHashMap<String, Set<String>>();
            for (int i = 0; i < entries.length(); ++i) {
                int state = first + i;
                var properties = properties(state);
                if (states.put(properties, state) != null)
                    throw new IllegalStateException("Duplicate block state " + canonical(state));
                for (var property : properties.entrySet())
                    domains.computeIfAbsent(property.getKey(), key -> new LinkedHashSet<>()).add(property.getValue());
            }
            domains.replaceAll((key, values) -> Collections.unmodifiableSet(values));
            return index = new Index(states, domains);
        }

        public boolean contains(int state) {
            return state >= first && state - first < entries.length();
        }

        public Map<String, String> properties(int state) {
            if (!contains(state)) throw new IllegalArgumentException("State belongs to another block: " + state);
            int offset = state - first;
            var result = entries.get(offset);
            if (result != null) return result;
            var created = parse(canonical(state));
            return entries.compareAndSet(offset, null, created) ? created : entries.get(offset);
        }

        public Set<String> choices(String property) {
            return index().allowed.getOrDefault(property, Set.of());
        }

        public boolean matches(int state, Map<String, String> requested) {
            if (!contains(state)) return false;
            if (requested.isEmpty()) return true;
            var actual = properties(state);
            for (var entry : requested.entrySet()) {
                if (!entry.getValue().equals(actual.get(entry.getKey()))) return false;
            }
            return true;
        }

        /** Preserve unspecified properties and never fall back to another state on an invalid update. */
        public int with(int base, Map<String, String> requested) {
            Map<String, String> original = properties(base);
            if (requested.isEmpty()) return base;
            var target = new LinkedHashMap<>(original);
            target.putAll(requested);
            Integer id = index().states.get(target);
            if (id == null) throw new IllegalArgumentException("Unsupported properties for " + canonical(base) + ": " + requested);
            return id;
        }

        private static Map<String, String> parse(String text) {
            int open = text.indexOf('[');
            if (open < 0 || open == text.length() - 2) return Map.of();
            if (!text.endsWith("]")) throw new IllegalStateException("Invalid block state " + text);
            var out = new LinkedHashMap<String, String>();
            int end = text.length() - 1;
            for (int start = open + 1; start < end; ) {
                int comma = text.indexOf(',', start);
                int limit = comma < 0 ? end : comma;
                int equal = text.indexOf('=', start);
                if (equal <= start || equal >= limit - 1) throw new IllegalStateException("Invalid block state " + text);
                String key = text.substring(start, equal).trim();
                String value = text.substring(equal + 1, limit).trim();
                if (out.put(key, value) != null) throw new IllegalStateException("Duplicate state property " + key);
                start = limit + 1;
            }
            return Collections.unmodifiableMap(out);
        }
    }
}
