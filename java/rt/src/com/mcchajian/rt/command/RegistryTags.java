package com.mcchajian.rt.command;

import com.mcchajian.rt.command.builtin.CommandResources;
import com.mcchajian.rt.mixin.RealShadowRuntime;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/** Static registry IDs from Update Tags, plus the active world and mod tag layers. */
public final class RegistryTags {
    private RegistryTags() {}

    private static final class Table {
        final String kind;
        final Set<String> validMembers;
        final Map<String, Set<String>> defaults;
        volatile Snapshot snapshot;

        Table(DataInputStream data) throws IOException {
            kind = data.readUTF();
            int count = data.readUnsignedShort();
            String[] ids = new String[count];
            for (int i = 0; i < count; i++) ids[i] = data.readUTF();
            validMembers = Set.of(ids);
            int tagCount = data.readUnsignedShort();
            var values = new LinkedHashMap<String, Set<String>>();
            for (int i = 0; i < tagCount; i++) {
                String name = data.readUTF();
                int size = data.readUnsignedShort();
                Set<String> members = new LinkedHashSet<>();
                for (int j = 0; j < size; j++) {
                    int id = data.readUnsignedShort();
                    if (id >= count || !members.add(ids[id])) throw new IOException("Invalid member of " + name);
                }
                if (values.put(name, Collections.unmodifiableSet(members)) != null) {
                    throw new IOException("Duplicate tag " + name);
                }
            }
            defaults = Collections.unmodifiableMap(values);
        }

        Snapshot current() {
            long generation = CommandFunctions.resourceGeneration();
            Snapshot active = snapshot;
            if (active != null && active.generation == generation) return active;
            synchronized (this) {
                active = snapshot;
                generation = CommandFunctions.resourceGeneration();
                if (active == null || active.generation != generation) snapshot = active = new Snapshot(this, generation);
                return active;
            }
        }
    }

    private static Map<String, Table> read() {
        try (InputStream file = RegistryTags.class.getResourceAsStream("/registry-tags.bin")) {
            if (file == null) throw new IOException("Missing registry-tags.bin");
            try (var data = new DataInputStream(new BufferedInputStream(new GZIPInputStream(file)))) {
                if (data.readInt() != 0x54414731 || data.readUnsignedShort() != 774
                        || data.readUnsignedShort() != 6) throw new IOException("Unexpected tag index version");
                var tables = new LinkedHashMap<String, Table>();
                for (int i = 0; i < 6; i++) {
                    String name = data.readUTF();
                    if (tables.put(name, new Table(data)) != null) throw new IOException("Duplicate registry " + name);
                }
                if (data.read() != -1) throw new IOException("Trailing tag data");
                return Map.copyOf(tables);
            }
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private static final Map<String, Table> TABLES = read();

    /** The native feeding rules read the same fixed protocol table, before pack overrides. */
    public static Set<String> builtinItems(String name) {
        return TABLES.get("items").defaults.getOrDefault(name, Set.of());
    }

    public static Snapshot current(String registry) {
        Table table = TABLES.get(registry);
        if (table == null) throw new IllegalArgumentException("Unknown tag registry: " + registry);
        return table.current();
    }

    private static final class Layers extends DataPackTags {
        private final Table table;

        Layers(Table table) {
            super(table.kind);
            this.table = table;
        }

        @Override boolean memberExists(String name) {
            return table.validMembers.contains(name) || (!name.startsWith("minecraft:")
                    && RealShadowRuntime.contentFind("minecraft:" + table.kind, name) != null);
        }

        @Override List<String> builtIn(String name) {
            Set<String> members = table.defaults.get(name);
            return members == null ? null : List.copyOf(members);
        }
    }

    /** A single malformed graph must not disable unrelated vanilla tags. */
    private record Resolution(Set<String> members, String problem) {}

    public static final class Snapshot {
        private final Table table;
        private final long generation;
        private final Set<String> names;
        private final Set<String> modified;
        private final Map<String, Resolution> resolved = new ConcurrentHashMap<>();

        private Snapshot(Table table, long generation) {
            this.table = table;
            this.generation = generation;
            modified = Set.copyOf(CommandResources.tagIds(table.kind));
            if (modified.isEmpty()) {
                names = table.defaults.keySet();
            } else {
                var all = new LinkedHashSet<>(table.defaults.keySet());
                all.addAll(new java.util.TreeSet<>(modified));
                names = Collections.unmodifiableSet(all);
            }
        }

        public Set<String> names() { return names; }
        public boolean builtin(String key) { return table.defaults.containsKey(key); }

        /** Null means no such tag. A declared empty tag has a non-null empty set. */
        public Set<String> members(String name) {
            if (!modified.contains(name)) return table.defaults.get(name);
            Resolution entry = resolved.computeIfAbsent(name, this::load);
            if (entry.problem != null) throw new IllegalArgumentException(entry.problem);
            return entry.members;
        }

        private Resolution load(String name) {
            try {
                Layers graph = new Layers(table);
                var members = new LinkedHashSet<>(graph.resolve(name, true));
                for (String member : members) {
                    if (!graph.memberExists(member)) {
                        return new Resolution(null, "Unknown " + table.kind + " member " + member + " in #" + name);
                    }
                }
                return new Resolution(Collections.unmodifiableSet(members), null);
            } catch (IllegalArgumentException malformed) {
                return new Resolution(null, malformed.getMessage() != null ? malformed.getMessage() : "Invalid tag " + name);
            }
        }
    }
}
