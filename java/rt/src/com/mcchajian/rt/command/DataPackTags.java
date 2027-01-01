package com.mcchajian.rt.command;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.mod.ModLoader;

/** Bounded per-invocation tag graph. Merge lower-priority layers first unless a pack replaces them. */
abstract class DataPackTags {
    private final String kind;
    private final String label;

    DataPackTags(String kind) {
        this.kind = kind;
        this.label = Character.toUpperCase(kind.charAt(0)) + kind.substring(1) + " tag";
    }

    abstract boolean memberExists(String id);

    /** A null list means no built-in layer. Other layers may reference this tag recursively. */
    List<String> builtIn(String name) { return null; }

    private final Map<String, List<String>> resolved = new HashMap<>();
    private final Set<String> active = new HashSet<>();
    private final List<Path> packs = CommandFunctions.worldDatapackDirs();
    private final List<Path> mods = ModLoader.loadedJarPaths();
    private int remainingBytes = 1024 * 1024;
    private int remainingEntries = 4096;

    List<String> resolve(String raw, boolean required) {
        String name = CommandFunctions.normalizeId(raw.startsWith("#") ? raw.substring(1) : raw);
        if (name == null) throw new IllegalArgumentException("Invalid " + kind + " tag: " + raw);
        return resolve(name, required, 0);
    }

    private List<String> resolve(String name, boolean required, int depth) {
        if (depth > 16) throw new IllegalArgumentException(label + " nesting limit exceeded");
        List<String> cached = resolved.get(name);
        if (cached != null) {
            remainingEntries -= cached.size();
            if (remainingEntries < 0) throw new IllegalArgumentException(label + " expansion limit exceeded");
            return cached;
        }
        if (!active.add(name)) throw new IllegalArgumentException("Cyclic " + kind + " tag: #" + name);
        try {
            List<JsonArray> layers = layers(name);
            if (layers.isEmpty()) {
                if (required) throw new IllegalArgumentException("Unknown " + kind + " tag: #" + name);
                return List.of();
            }
            LinkedHashSet<String> members = new LinkedHashSet<>();
            for (int i = layers.size() - 1; i >= 0; i--) {
                for (JsonElement entry : layers.get(i)) {
                    if (--remainingEntries < 0) throw new IllegalArgumentException(label + " expansion limit exceeded");
                    boolean mandatory = true;
                    if (entry.isJsonObject()) {
                        JsonObject object = entry.getAsJsonObject();
                        mandatory = flag(object, "required", true);
                        entry = object.get("id");
                    }
                    if (entry == null || !entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                        throw new IllegalArgumentException("Invalid entry in " + kind + " tag #" + name);
                    }
                    String id = CommandFunctions.functionKey(entry.getAsString());
                    if (id == null) throw new IllegalArgumentException("Invalid entry in " + kind + " tag #" + name);
                    if (id.startsWith("#")) members.addAll(resolve(id.substring(1), mandatory, depth + 1));
                    else if (mandatory || memberExists(id)) members.add(id);
                }
            }
            List<String> out = List.copyOf(members);
            resolved.put(name, out);
            return out;
        } finally {
            active.remove(name);
        }
    }

    private List<JsonArray> layers(String name) {
        int colon = name.indexOf(':');
        String path = "data/" + name.substring(0, colon) + "/tags/" + kind + "/"
                + name.substring(colon + 1) + ".json";
        List<JsonArray> out = new ArrayList<>();
        try {
            for (Path pack : packs) {
                Path file = pack.resolve(path);
                if (!Files.isRegularFile(file)) continue;
                if (!file.toRealPath().startsWith(pack.toRealPath())) {
                    throw new IllegalArgumentException(label + " escapes its data pack: #" + name);
                }
                try (InputStream in = Files.newInputStream(file)) {
                    if (addLayer(in, out, name)) return out;
                }
            }
            for (Path mod : mods) {
                if (mod == null || !Files.isRegularFile(mod)) continue;
                try (ZipFile zip = new ZipFile(mod.toFile())) {
                    ZipEntry entry = zip.getEntry(path);
                    if (entry == null) continue;
                    try (InputStream in = zip.getInputStream(entry)) {
                        if (addLayer(in, out, name)) return out;
                    }
                }
            }
            List<String> defaults = builtIn(name);
            if (defaults != null) {
                JsonArray values = new JsonArray();
                defaults.forEach(values::add);
                out.add(values);
            }
            return out;
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Cannot read " + kind + " tag: #" + name, invalid);
        }
    }

    private boolean flag(JsonObject object, String key, boolean fallback) {
        JsonElement value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Invalid " + kind + " tag flag: " + key);
        }
        return value.getAsBoolean();
    }

    private boolean addLayer(InputStream in, List<JsonArray> out, String name) throws IOException {
        int limit = Math.min(131072, remainingBytes);
        byte[] bytes = in.readNBytes(limit + 1);
        if (bytes.length > limit) throw new IllegalArgumentException(label + " size limit exceeded");
        remainingBytes -= bytes.length;
        JsonElement root = ResourceJson.parse(new String(bytes, StandardCharsets.UTF_8), label, name);
        if (!root.isJsonObject()) throw new IllegalArgumentException("Invalid " + kind + " tag JSON");
        JsonObject obj = root.getAsJsonObject();
        JsonElement values = obj.get("values");
        if (values == null || !values.isJsonArray()) throw new IllegalArgumentException("Invalid " + kind + " tag values");
        out.add(values.getAsJsonArray());
        return flag(obj, "replace", false);
    }
}
