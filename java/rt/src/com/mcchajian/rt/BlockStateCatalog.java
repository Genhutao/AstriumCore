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
        static final int[] first = new int[BlockRegistry.BLOCK_COUNT];
        static final int[] last = new int[BlockRegistry.BLOCK_COUNT];
        static {
            java.util.Arrays.fill(first, -1);
            java.util.Arrays.fill(last, -1);
            for (int state = 0; state < BlockRegistry.STATE_COUNT; ++state) {
                int block = BlockRegistry.blockOfState(state);
                if (block < 0 || block >= first.length) continue;
                if (first[block] < 0) first[block] = state;
                last[block] = state;
            }
        }
    }

    /** A single immutable definition is published lazily per block. Warm queries take no global lock. */
    public static Definition definition(int block) {
        var cache = Blocks.definitions;
        if (block < 0 || block >= cache.length() || Blocks.first[block] < 0) {
            throw new IllegalArgumentException("No registered block states for index " + block);
        }
        Definition found = cache.get(block);
        if (found != null) return found;
        synchronized (cache) {
            found = cache.get(block);
            if (found == null) {
                found = new Definition(block, Blocks.first[block], Blocks.last[block]);
                cache.set(block, found);
            }
            return found;
        }
    }

    /** Read a state's properties and resolve a mutation against the registered combinations. */
    public static final class Definition {
        private final int first;
        private final Map<String, String>[] entries;
        private final Map<Map<String, String>, Integer> states;
        private final Map<String, Set<String>> allowed;

        @SuppressWarnings("unchecked")
        private Definition(int block, int first, int last) {
            this.first = first;
            this.entries = (Map<String, String>[]) new Map<?, ?>[last - first + 1];
            this.states = new HashMap<>(entries.length * 2);
            var domains = new LinkedHashMap<String, Set<String>>();
            for (int state = first; state <= last; ++state) {
                if (BlockRegistry.blockOfState(state) != block) continue;
                String text = canonical(state);
                Map<String, String> properties = parse(text);
                entries[state - first] = properties;
                Integer previous = states.put(properties, state);
                if (previous != null) throw new IllegalStateException("Duplicate block state " + text);
                for (var property : properties.entrySet()) {
                    domains.computeIfAbsent(property.getKey(), key -> new LinkedHashSet<>()).add(property.getValue());
                }
            }
            domains.replaceAll((key, values) -> Collections.unmodifiableSet(values));
            allowed = Collections.unmodifiableMap(domains);
        }

        public boolean contains(int state) {
            return state >= first && state - first < entries.length && entries[state - first] != null;
        }

        public Map<String, String> properties(int state) {
            if (!contains(state)) throw new IllegalArgumentException("State belongs to another block: " + state);
            return entries[state - first];
        }

        public Set<String> choices(String property) {
            return allowed.getOrDefault(property, Set.of());
        }

        public boolean matches(int state, Map<String, String> requested) {
            if (!contains(state)) return false;
            var actual = entries[state - first];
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
            Integer id = states.get(target);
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
