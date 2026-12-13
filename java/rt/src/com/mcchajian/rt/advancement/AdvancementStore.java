package com.mcchajian.rt.advancement;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Overlay known criterion progress on the original vanilla JSON document. */
final class AdvancementStore {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).serializeNulls().create();
    private static final DateTimeFormatter OBTAINED =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).withZone(ZoneOffset.UTC);
    private final Path path;
    private JsonObject original;

    AdvancementStore(Path path) throws IOException {
        this.path = path;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            original = JSON.fromJson(reader, JsonObject.class);
            if (original == null) {
                throw new IOException("Missing JSON object in advancement file " + path);
            }
        } catch (NoSuchFileException absent) {
            original = new JsonObject();
        } catch (RuntimeException malformed) {
            throw new IOException("Invalid advancement file " + path, malformed);
        }
    }

    Map<String, Instant> read(AdvancementDefinitions.Definition definition) throws IOException {
        Map<String, Instant> obtained = new HashMap<>();
        JsonElement entry = original.get(definition.id());
        if (entry == null) {
            return obtained;
        }
        try {
            JsonObject criteria = entry.getAsJsonObject().getAsJsonObject("criteria");
            if (criteria != null) {
                for (String name : definition.criteria().keySet()) {
                    JsonElement timestamp = criteria.get(name);
                    if (timestamp != null) {
                        obtained.put(name, OBTAINED.parse(timestamp.getAsString(), Instant::from));
                    }
                }
            }
        } catch (DateTimeParseException | IllegalStateException | ClassCastException | UnsupportedOperationException malformed) {
            throw new IOException("Invalid advancement progress for " + definition.id() + " in " + path, malformed);
        }
        return obtained;
    }

    void save(Set<String> changed, AdvancementDefinitions definitions, Map<String, Map<String, Instant>> progress) throws IOException {
        if (changed.isEmpty()) {
            return;
        }
        JsonObject updated = original.deepCopy();
        for (String id : changed) {
            AdvancementDefinitions.Definition definition = definitions.get(id);
            Map<String, Instant> obtained = progress.get(id);
            JsonObject entry = updated.has(id) ? updated.getAsJsonObject(id) : new JsonObject();
            JsonObject criteria = entry.has("criteria") ? entry.getAsJsonObject("criteria") : new JsonObject();
            for (String name : definition.criteria().keySet()) {
                Instant timestamp = obtained.get(name);
                if (timestamp == null) {
                    criteria.remove(name);
                } else if (!criteria.has(name) || !timestamp.truncatedTo(ChronoUnit.SECONDS)
                        .equals(OBTAINED.parse(criteria.get(name).getAsString(), Instant::from))) {
                    criteria.addProperty(name, OBTAINED.format(timestamp));
                }
            }
            if (criteria.isEmpty()) {
                entry.remove("criteria");
                entry.remove("done");
            } else {
                entry.add("criteria", criteria);
                entry.addProperty("done", definition.isDone(obtained::containsKey));
            }
            if (entry.isEmpty()) {
                updated.remove(id);
            } else {
                updated.add(id, entry);
            }
        }
        if (!updated.has("DataVersion")) {
            updated.addProperty("DataVersion", VanillaAdvancementData.DATA_VERSION);
        }

        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(updated), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        original = updated;
    }
}
