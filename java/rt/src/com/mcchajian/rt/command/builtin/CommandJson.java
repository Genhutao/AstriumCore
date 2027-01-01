package com.mcchajian.rt.command.builtin;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonElement;
import com.mcchajian.rt.command.ResourceJson;

/** A bounded JSON reader sharing the command's data-pack snapshot. */
final class CommandJson {
    private final CommandResources files;
    private final String label;
    private static final int MAX_BYTES = 512 * 1024;
    private int remainingBytes = MAX_BYTES;

    int usedBytes() { return MAX_BYTES - remainingBytes; }

    CommandJson(String label) {
        this(label, new CommandResources());
    }

    CommandJson(String label, CommandResources files) {
        this.files = files;
        this.label = label;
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
        return ResourceJson.parse(text, label, id);
    }
}
