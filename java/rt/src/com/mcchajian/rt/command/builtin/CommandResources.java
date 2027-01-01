package com.mcchajian.rt.command.builtin;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.mod.ModLoader;

/** Shared data-pack precedence, mod indexing and bounded reads for JSON and NBT resources. */
public final class CommandResources {
    private record Resource(Path jar, String entry) {}
    private static final Map<String, List<String>> FOLDERS = Map.ofEntries(
            Map.entry("configured_feature", List.of("worldgen/configured_feature/")),
            Map.entry("placed_feature", List.of("worldgen/placed_feature/")),
            Map.entry("structure", List.of("worldgen/structure/")),
            Map.entry("template_pool", List.of("worldgen/template_pool/")),
            Map.entry("template", List.of("structure/", "structures/")),
            Map.entry("predicate", List.of("predicate/", "predicates/")),
            Map.entry("item_modifier", List.of("item_modifier/", "item_modifiers/")),
            Map.entry("tags/block", List.of("tags/block/")),
            Map.entry("tags/item", List.of("tags/item/")),
            Map.entry("tags/entity_type", List.of("tags/entity_type/")),
            Map.entry("tags/game_event", List.of("tags/game_event/")),
            Map.entry("tags/damage_type", List.of("tags/damage_type/")),
            Map.entry("tags/fluid", List.of("tags/fluid/")));
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static Map<String, Resource> loaded;
    private final List<Path> packs = CommandFunctions.worldDatapackDirs();

    private static String extension(String kind) {
        return "template".equals(kind) ? ".nbt" : ".json";
    }

    private static synchronized Map<String, Resource> modIndex() {
        if (loaded != null) return loaded;
        final Map<String, Resource> index = new TreeMap<>();
        for (Path jar : ModLoader.loadedJarPaths()) {
            if (jar == null || !Files.isRegularFile(jar)) continue;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || !name.startsWith("data/")
                            || !(name.endsWith(".json") || name.endsWith(".nbt"))) continue;
                    int slash = name.indexOf('/', 5);
                    if (slash <= 5) continue;
                    String ns = name.substring(5, slash);
                    for (var kind : FOLDERS.entrySet()) {
                        String ext = extension(kind.getKey());
                        if (!name.endsWith(ext)) continue;
                        for (String folder : kind.getValue()) {
                            if (!name.startsWith(folder, slash + 1)) continue;
                            String key = ns + ":" + name.substring(slash + 1 + folder.length(),
                                    name.length() - ext.length());
                            if (valid(key)) {
                                index.putIfAbsent(kind.getKey() + "|" + key, new Resource(jar, name));
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // Keep valid resources from the remaining mods.
            }
        }
        loaded = Map.copyOf(index);
        return loaded;
    }

    private static boolean valid(String id) {
        if (id.length() > 255 || !RESOURCE.matcher(id).matches()) return false;
        for (String component : id.split("[:/]", -1)) {
            if (component.isEmpty() || ".".equals(component) || "..".equals(component)) return false;
        }
        return true;
    }

    static String id(String raw, String label) {
        if (raw == null || raw.length() > 255) throw new IllegalArgumentException("Invalid " + label + " id");
        String id = raw.contains(":") ? raw : "minecraft:" + raw;
        if (valid(id)) return id;
        throw new IllegalArgumentException("Invalid " + label + " id: " + raw);
    }

    /** Supplied tag files only. RegistryTags owns the built-in metadata. */
    public static List<String> tagIds(String kind) {
        String key = "tags/" + kind;
        if (!FOLDERS.containsKey(key)) throw new IllegalArgumentException("Unknown tag type: " + kind);
        return ids(key, Set.of());
    }

    static List<String> ids(String kind, Set<String> builtins) {
        TreeSet<String> out = new TreeSet<>(builtins);
        String prefix = kind + "|";
        String suffix = extension(kind);
        for (String key : modIndex().keySet()) {
            if (key.startsWith(prefix)) out.add(key.substring(prefix.length()));
        }
        for (Path pack : CommandFunctions.worldDatapackDirs()) {
            try {
                Path root = pack.toRealPath();
                Path data = pack.resolve("data");
                if (!Files.isDirectory(data) || !data.toRealPath().startsWith(root)) continue;
                try (var spaces = Files.list(data)) {
                    for (Path ns : (Iterable<Path>) spaces::iterator) {
                        if (!Files.isDirectory(ns) || !ns.toRealPath().startsWith(root)) continue;
                        for (String folder : FOLDERS.get(kind)) {
                            Path dir = ns.resolve(folder);
                            if (!Files.isDirectory(dir) || !dir.toRealPath().startsWith(root)) continue;
                            try (var files = Files.walk(dir, 32)) {
                                for (Path f : (Iterable<Path>) files::iterator) {
                                    String path = dir.relativize(f).toString().replace('\\', '/');
                                    if (!path.endsWith(suffix) || !Files.isRegularFile(f)
                                            || !f.toRealPath().startsWith(root)) continue;
                                    String key = ns.getFileName() + ":" + path.substring(0, path.length() - suffix.length());
                                    if (valid(key)) out.add(key);
                                }
                            }
                        }
                    }
                }
            } catch (IOException | UncheckedIOException ignored) {
                // An unreadable pack must not prevent tab completion for other sources.
            }
        }
        return List.copyOf(out);
    }

    static byte[] limited(InputStream stream, int limit, String label) throws IOException {
        byte[] bytes = stream.readNBytes(limit + 1);
        if (bytes.length > limit) throw new IllegalArgumentException(label + " resource size limit exceeded");
        return bytes;
    }

    byte[] source(String kind, String id, int limit, String label) {
        String lower = label.toLowerCase(java.util.Locale.ROOT);
        id = id(id, lower);
        int colon = id.indexOf(':');
        String root = "data/" + id.substring(0, colon) + "/";
        String path = id.substring(colon + 1) + extension(kind);
        try {
            for (Path pack : packs) {
                for (String folder : FOLDERS.get(kind)) {
                    Path file = pack.resolve(root + folder + path);
                    if (!Files.isRegularFile(file)) continue;
                    Path real = file.toRealPath();
                    if (!real.startsWith(pack.toRealPath())) {
                        throw new IllegalArgumentException(label + " resource escapes its data pack: " + id);
                    }
                    try (InputStream in = Files.newInputStream(real)) {
                        return limited(in, limit, label);
                    }
                }
            }
            Resource ref = modIndex().get(kind + "|" + id);
            if (ref != null) {
                try (ZipFile zip = new ZipFile(ref.jar().toFile())) {
                    ZipEntry entry = zip.getEntry(ref.entry());
                    if (entry == null) throw new IOException("Missing resource entry");
                    try (InputStream in = zip.getInputStream(entry)) {
                        return limited(in, limit, label);
                    }
                }
            }
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("Could not read " + lower + " resource: " + id, unreadable);
        }
        return null;
    }
}
