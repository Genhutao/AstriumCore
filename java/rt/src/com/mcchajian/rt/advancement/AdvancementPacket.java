package com.mcchajian.rt.advancement;

import com.mcchajian.rt.chat.MessageWire;
import net.kyori.adventure.text.Component;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Protocol 774 ClientboundUpdateAdvancementsPacket payload. */
final class AdvancementPacket {
    private AdvancementPacket() {}

    static byte[] encode(boolean reset, Set<String> added, Set<String> removed,
                         Map<String, Map<String, Instant>> progress, AdvancementDefinitions definitions) {
        Writer out = new Writer();
        out.bool(reset);
        out.varInt(added.size());
        for (String id : added) {
            AdvancementDefinitions.Definition node = definitions.get(id);
            out.string(id);
            out.bool(node.parent() != null);
            if (node.parent() != null) {
                out.string(node.parent());
            }
            out.bool(node.display() != null);
            if (node.display() != null) {
                writeDisplay(out, node.display(), definitions.displayColumn(id));
            }
            out.varInt(node.requirements().size());
            for (var group : node.requirements()) {
                out.varInt(group.size());
                for (String criterion : group) {
                    out.string(criterion);
                }
            }
            out.bool(node.telemetry());
        }
        out.varInt(removed.size());
        for (String id : removed) {
            out.string(id);
        }
        out.varInt(progress.size());
        for (var entry : progress.entrySet()) {
            out.string(entry.getKey());
            // Vanilla holds all criterion progress in a HashMap, including unobtained criteria.
            Map<String, Instant> criteria = new HashMap<>();
            for (String name : definitions.get(entry.getKey()).criteria().keySet()) {
                criteria.put(name, entry.getValue().get(name));
            }
            out.varInt(criteria.size());
            for (var criterion : criteria.entrySet()) {
                out.string(criterion.getKey());
                Instant timestamp = criterion.getValue();
                out.bool(timestamp != null);
                if (timestamp != null) {
                    out.longValue(timestamp.toEpochMilli());
                }
            }
        }
        out.bool(true); // Show advancement toasts when a newly completed display opts in.
        return out.bytes.toByteArray();
    }

    static byte[] selectTab(String id) {
        Writer out = new Writer();
        out.bool(id != null);
        if (id != null) {
            out.string(id);
        }
        return out.bytes.toByteArray();
    }

    private static void writeDisplay(Writer out, AdvancementDefinitions.Display display, int column) {
        out.bytes.writeBytes(MessageWire.componentNbt(Component.translatable(display.titleKey())));
        out.bytes.writeBytes(MessageWire.componentNbt(Component.translatable(display.descriptionKey())));
        out.varInt(display.iconCount());
        out.varInt(display.iconId());
        out.varInt(0); // Data component additions.
        out.varInt(0); // Data component removals.
        out.varInt(display.frame());
        int flags = (display.background() != null ? 1 : 0) | (display.showToast() ? 2 : 0) | (display.hidden() ? 4 : 0);
        out.intValue(flags);
        if (display.background() != null) {
            out.string(display.background());
        }
        out.intValue(Float.floatToIntBits(column));
        out.intValue(Float.floatToIntBits(0.0F));
    }

    private static final class Writer {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        void bool(boolean value) {
            bytes.write(value ? 1 : 0);
        }

        void varInt(int value) {
            while ((value & ~0x7F) != 0) {
                bytes.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            bytes.write(value);
        }

        void string(String value) {
            byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            varInt(utf8.length);
            bytes.writeBytes(utf8);
        }

        void intValue(int value) {
            for (int shift = 24; shift >= 0; shift -= 8) {
                bytes.write(value >>> shift);
            }
        }

        void longValue(long value) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                bytes.write((int) (value >>> shift));
            }
        }
    }
}
