package com.mcchajian.rt.inventory;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;

/** Merge recipe result components over an optional transmute base. Only publish results
 * which can be received by the client and restored to player inventory without loss. */
public final class RecipeComponents {
    private RecipeComponents() {}

    public static byte[] apply(String item, int count, byte[] source, byte[] json) {
        if (json == null || json.length == 0 || json.length > 262144) return null;
        try {
            var root = new Nbt.CompoundTag();
            var components = new Nbt.CompoundTag();
            if (source != null && source.length != 0) {
                var value = Nbt.fromBoundedBytes(source, true, 2 << 20, 64, 65536);
                if (!(value instanceof Nbt.CompoundTag data) || data.entries().size() != 1
                        || !(data.get("components") instanceof Nbt.CompoundTag inherited)) return null;
                components = inherited;
            }
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(json));
            JsonElement result = JsonParser.parseString(text.toString());
            if (!result.isJsonObject() || !valid(result, 0)) return null;
            var seen = new HashSet<String>();
            for (var entry : result.getAsJsonObject().entrySet()) {
                var key = entry.getKey();
                var remove = key.startsWith("!");
                var name = remove ? key.substring(1) : key;
                if (name.startsWith("minecraft:")) name = name.substring(10);
                if (name.isEmpty() || name.contains(":") || !seen.add(name)) return null;
                var full = "minecraft:" + name;
                components.entries().remove(name);
                components.entries().remove("!" + name);
                components.entries().remove(full);
                components.entries().remove("!" + full);
                components.put(remove ? "!" + full : full, Nbt.fromJson(entry.getValue()));
            }
            var payload = Nbt.toNamedBytes(root.put("components", components), "");
            var stack = ContainerStackCodec.decodeDiskStack(item, count, payload);
            return ContainerStackCodec.encodeDiskStack(stack);
        } catch (CharacterCodingException | RuntimeException rejected) {
            // A malformed or unsupported result cannot consume ingredients.
            return null;
        }
    }

    private static boolean valid(JsonElement value, int depth) {
        if (value.isJsonNull() || depth > 64) return false;
        if (value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) {
                if (!valid(entry.getValue(), depth + 1)) return false;
            }
        } else if (value.isJsonArray()) {
            for (var child : value.getAsJsonArray()) {
                if (!valid(child, depth + 1)) return false;
            }
        } else if (value.getAsJsonPrimitive().isNumber()) {
            String raw = value.getAsString();
            if (raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0) Long.parseLong(raw);
            else if (!Double.isFinite(value.getAsDouble())) return false;
        }
        return true;
    }
}
