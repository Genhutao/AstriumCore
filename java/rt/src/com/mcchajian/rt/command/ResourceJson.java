package com.mcchajian.rt.command;

import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** Strict resource parser shared by commands, tag layers and loot tables. */
public final class ResourceJson {
    private ResourceJson() {}

    public static JsonElement parse(String text, String label, String id) {
        // Check depth and object/array size before materializing a potentially
        // very large tree. A nonempty container contributes one child plus
        // one for each comma outside strings. Gson validates the syntax below.
        if (text.length() > 128) {
            int depth = 0, nodes = 1;
            boolean quoted = false, first = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted) {
                    if (c == '\\') i++;
                    else if (c == '"') quoted = false;
                    continue;
                }
                if (c <= ' ') continue;
                if (first) {
                    if (c != '}' && c != ']') nodes++;
                    first = false;
                }
                if (c == '"') quoted = true;
                else if (c == '{' || c == '[') {
                    if (++depth > 64) throw new IllegalArgumentException(label + " JSON nesting limit exceeded");
                    first = true;
                } else if (c == '}' || c == ']') depth--;
                else if (c == ',') nodes++;
                if (nodes > 65_536) throw new IllegalArgumentException(label + " JSON work limit exceeded");
            }
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement result = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("Trailing content in " + label.toLowerCase(Locale.ROOT) + " JSON: " + id);
            }
            return result;
        } catch (IOException | JsonParseException | IllegalStateException malformed) {
            throw new IllegalArgumentException("Malformed " + label.toLowerCase(Locale.ROOT) + " JSON: " + id, malformed);
        }
    }
}
