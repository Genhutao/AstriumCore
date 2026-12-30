package com.mcchajian.rt.command.builtin;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** A bounded JSON reader sharing the command's data-pack snapshot. */
final class CommandJson {
    private final CommandResources files;
    private final String label;
    private final String lower;
    private static final int MAX_BYTES = 512 * 1024;
    private int remainingBytes = MAX_BYTES;

    int usedBytes() { return MAX_BYTES - remainingBytes; }

    CommandJson(String label) {
        this(label, new CommandResources());
    }

    CommandJson(String label, CommandResources files) {
        this.files = files;
        this.label = label;
        this.lower = label.toLowerCase(Locale.ROOT);
    }

    static String id(String raw, String label) {
        return CommandResources.id(raw, label);
    }

    static List<String> ids(String kind, Set<String> builtins) {
        return CommandResources.ids(kind, builtins);
    }

    String source(String kind, String id) {
        byte[] bytes = files.source(kind, id, Math.min(131072, remainingBytes), label);
        if (bytes == null) return null;
        remainingBytes -= bytes.length;
        return new String(bytes, StandardCharsets.UTF_8);
    }

    JsonElement parse(String text, String id) {
        // Reject pathological nesting before the parser constructs the object graph.
        boolean quoted = false, escaped = false;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) escaped = false;
            else if (quoted && c == '\\') escaped = true;
            else if (c == '"') quoted = !quoted;
            else if (!quoted && (c == '{' || c == '[')) {
                if (++depth > 64) throw new IllegalArgumentException(label + " JSON nesting limit exceeded");
            } else if (!quoted && (c == '}' || c == ']')) --depth;
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement result = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("Trailing content in " + lower + " JSON: " + id);
            }
            return result;
        } catch (IOException | JsonParseException | IllegalStateException malformed) {
            throw new IllegalArgumentException("Malformed " + lower + " JSON: " + id, malformed);
        }
    }
}
