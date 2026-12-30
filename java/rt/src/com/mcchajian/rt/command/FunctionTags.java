package com.mcchajian.rt.command;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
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
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.mcchajian.rt.mod.ModLoader;

/** Per-invocation function tag graph. Read higher-priority packs first; merge surviving layers in reverse. */
final class FunctionTags {
    private final Map<String, List<String>> resolved = new HashMap<>();
    private final Set<String> active = new HashSet<>();
    private final List<Path> packs = CommandFunctions.worldDatapackDirs();
    private final List<Path> mods = ModLoader.loadedJarPaths();
    private int remainingBytes = 1024 * 1024;
    private int remainingEntries = 4096;

    List<String> resolve(String raw, boolean required) {
        String name = CommandFunctions.normalizeId(raw.startsWith("#") ? raw.substring(1) : raw);
        if (name == null) throw new IllegalArgumentException("Invalid function tag: " + raw);
        return resolve(name, required, 0);
    }

    private List<String> resolve(String name, boolean required, int depth) {
        if (depth > 16) throw new IllegalArgumentException("Function tag nesting limit exceeded");
        List<String> cached = resolved.get(name);
        if (cached != null) {
            remainingEntries -= cached.size();
            if (remainingEntries < 0) throw new IllegalArgumentException("Function tag expansion limit exceeded");
            return cached;
        }
        if (!active.add(name)) throw new IllegalArgumentException("Cyclic function tag: #" + name);
        try {
            List<JsonArray> layers = layers(name);
            if (layers.isEmpty()) {
                if (required) throw new IllegalArgumentException("Unknown function tag: #" + name);
                return List.of();
            }
            LinkedHashSet<String> members = new LinkedHashSet<>();
            for (int i = layers.size() - 1; i >= 0; i--) {
                for (JsonElement entry : layers.get(i)) {
                    if (--remainingEntries < 0) throw new IllegalArgumentException("Function tag expansion limit exceeded");
                    boolean mandatory = true;
                    if (entry.isJsonObject()) {
                        JsonObject object = entry.getAsJsonObject();
                        mandatory = flag(object, "required", true);
                        entry = object.get("id");
                    }
                    if (entry == null || !entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                        throw new IllegalArgumentException("Invalid entry in function tag #" + name);
                    }
                    String id = CommandFunctions.functionKey(entry.getAsString());
                    if (id == null) throw new IllegalArgumentException("Invalid entry in function tag #" + name);
                    if (id.startsWith("#")) members.addAll(resolve(id.substring(1), mandatory, depth + 1));
                    else if (mandatory || CommandFunctions.functionExists(id)) members.add(id);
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
        String path = "data/" + name.substring(0, colon) + "/tags/function/"
                + name.substring(colon + 1) + ".json";
        List<JsonArray> out = new ArrayList<>();
        try {
            for (Path pack : packs) {
                Path file = pack.resolve(path);
                if (!Files.isRegularFile(file)) continue;
                if (!file.toRealPath().startsWith(pack.toRealPath())) {
                    throw new IllegalArgumentException("Function tag escapes its data pack: #" + name);
                }
                try (InputStream in = Files.newInputStream(file)) {
                    if (addLayer(in, out)) return out;
                }
            }
            for (Path mod : mods) {
                if (mod == null || !Files.isRegularFile(mod)) continue;
                try (ZipFile zip = new ZipFile(mod.toFile())) {
                    ZipEntry entry = zip.getEntry(path);
                    if (entry == null) continue;
                    try (InputStream in = zip.getInputStream(entry)) {
                        if (addLayer(in, out)) return out;
                    }
                }
            }
            return out;
        } catch (IOException | JsonParseException invalid) {
            throw new IllegalArgumentException("Cannot read function tag: #" + name, invalid);
        }
    }

    private static boolean flag(JsonObject object, String key, boolean fallback) {
        JsonElement value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Invalid function tag flag: " + key);
        }
        return value.getAsBoolean();
    }

    private boolean addLayer(InputStream in, List<JsonArray> out) throws IOException {
        int limit = Math.min(131072, remainingBytes);
        byte[] bytes = in.readNBytes(limit + 1);
        if (bytes.length > limit) throw new IllegalArgumentException("Function tag size limit exceeded");
        remainingBytes -= bytes.length;
        try (JsonReader reader = new JsonReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("Invalid function tag JSON");
            }
            JsonObject obj = root.getAsJsonObject();
            JsonElement values = obj.get("values");
            if (values == null || !values.isJsonArray()) throw new IllegalArgumentException("Invalid function tag values");
            out.add(values.getAsJsonArray());
            return flag(obj, "replace", false);
        }
    }
}
