package net.minecraft;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;

/** 1.21.11 values indexed by the server jar's enum declaration order, not wire ID. */
final class ShadowEnumValues {
    private ShadowEnumValues() {}

    /** Capture after enum extensions, using the same name/ordinal split as StringRepresentable. */
    static Codec<class_1311> categoryCodec(class_1311[] categories) {
        var names = new java.util.HashMap<String, class_1311>();
        for (var category : categories) {
            if (names.put(category.method_15434(), category) != null) {
                throw new IllegalArgumentException("duplicate spawn category: " + category.method_15434());
            }
        }
        var text = Codec.stringResolver(class_1311::method_15434, names::get);
        var ids = Codec.INT.comapFlatMap(id -> id >= 0 && id < categories.length
                ? DataResult.success(categories[id])
                : DataResult.<class_1311>error(() -> "Unknown spawn category id: " + id), class_1311::ordinal);
        return new Codec<>() {
            @Override public <T> DataResult<Pair<class_1311, T>> decode(DynamicOps<T> ops, T value) {
                return (ops.compressMaps() ? ids : text).decode(ops, value);
            }
            @Override public <T> DataResult<T> encode(class_1311 value, DynamicOps<T> ops, T prefix) {
                return (ops.compressMaps() ? ids : text).encode(value, ops, prefix);
            }
        };
    }

    private static final String[] DIRECTIONS = {"down", "up", "north", "south", "west", "east"};
    private static final String[] AXES = {"x", "y", "z"};
    private static final String[] ARMOR = {"helmet", "chestplate", "leggings", "boots", "body"};
    private static final int[] UNITS = {11, 16, 15, 13, 16};
    private static final String[] SLOTS = {"mainhand", "offhand", "feet", "legs", "chest", "head", "body", "saddle"};
    private static final int[] SLOT_INDICES = {0, 1, 0, 1, 2, 3, 0, 0};
    private static final int[] SLOT_IDS = {0, 5, 1, 2, 3, 4, 6, 7};

    private static final String[] FACES = {"floor", "wall", "ceiling"};
    private static final String[] DYES = {"white", "orange", "magenta", "light_blue", "yellow", "lime",
            "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
    static String dye(int ordinal) { return DYES[ordinal]; }
    static class_1767 byDyeName(String name, class_1767 fallback) {
        for (int i = 0; i < DYES.length; ++i) {
            if (DYES[i].equals(name)) return class_1767.shadowFromOrdinal(i);
        }
        return fallback;
    }
    private static final String CHAT_CODES = "0123456789abcdefklmnor";
    private static final String[] CHAT_NAMES = {"black", "dark_blue", "dark_green", "dark_aqua",
            "dark_red", "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua",
            "red", "light_purple", "yellow", "white", "obfuscated", "bold", "strikethrough",
            "underline", "italic", "reset"};
    private static final Integer[] CHAT_RGB = {0x000000, 0x0000aa, 0x00aa00, 0x00aaaa, 0xaa0000,
            0xaa00aa, 0xffaa00, 0xaaaaaa, 0x555555, 0x5555ff, 0x55ff55, 0x55ffff, 0xff5555,
            0xff55ff, 0xffff55, 0xffffff};
    private static final java.util.regex.Pattern CHAT_ESCAPE = java.util.regex.Pattern.compile("(?i)§[0-9a-fk-or]");
    private static final java.util.regex.Pattern NON_ALPHA = java.util.regex.Pattern.compile("[^a-z]");

    static String face(int ordinal) { return FACES[ordinal]; }
    static String chatName(int ordinal) { return CHAT_NAMES[ordinal]; }
    static char chatCode(int ordinal) { return CHAT_CODES.charAt(ordinal); }
    static Integer chatColor(int ordinal) { return ordinal < CHAT_RGB.length ? CHAT_RGB[ordinal] : null; }
    static String stripChat(String text) { return text == null ? null : CHAT_ESCAPE.matcher(text).replaceAll(""); }
    static String cleanChatName(String name) { return NON_ALPHA.matcher(name.toLowerCase(java.util.Locale.ROOT)).replaceAll(""); }
    static class_124 byCode(char code) {
        int index = CHAT_CODES.indexOf(Character.toLowerCase(code));
        return index < 0 ? null : class_124.shadowFromOrdinal(index);
    }
    static class_124 byChatName(String name) {
        if (name == null) return null;
        String key = cleanChatName(name);
        for (int i = 0; i < CHAT_NAMES.length; i++) {
            if (CHAT_NAMES[i].replace("_", "").equals(key)) return class_124.shadowFromOrdinal(i);
        }
        return null;
    }
    static java.util.Collection<String> chatNames(boolean colors, boolean formats) {
        java.util.List<String> result = new java.util.ArrayList<>();
        for (int i = 0; i < CHAT_NAMES.length; ++i) {
            if (i == 21 || (i < 16 ? colors : formats)) result.add(CHAT_NAMES[i]);
        }
        return result;
    }
    static String direction(int ordinal) { return DIRECTIONS[ordinal]; }
    static String axis(int ordinal) { return AXES[ordinal]; }
    static String armorName(int ordinal) { return ARMOR[ordinal]; }
    static int armorUnit(int ordinal) { return UNITS[ordinal]; }
    static class_1304 armorSlot(int ordinal) {
        return switch (ordinal) {
            case 0 -> class_1304.field_6169; // head
            case 1 -> class_1304.field_6174; // chest
            case 2 -> class_1304.field_6172; // legs
            case 3 -> class_1304.field_6166; // feet
            case 4 -> class_1304.field_48824; // body
            default -> throw new IllegalArgumentException("Bad armor ordinal " + ordinal);
        };
    }

    static String slotName(int ordinal) { return SLOTS[ordinal]; }
    static int slotId(int ordinal) { return SLOT_IDS[ordinal]; }
    static int slotIndex(int ordinal) { return SLOT_INDICES[ordinal]; }
    static class_1304.class_1305 slotType(int ordinal) {
        return switch (ordinal) {
            case 0, 1 -> class_1304.class_1305.field_6177;
            case 2, 3, 4, 5 -> class_1304.class_1305.field_6178;
            case 6 -> class_1304.class_1305.field_48825;
            case 7 -> class_1304.class_1305.field_55947;
            default -> throw new IllegalArgumentException("Bad equipment slot ordinal " + ordinal);
        };
    }
    static class_1304 bySlotName(String name) {
        for (int i = 0; i < SLOTS.length; ++i) {
            if (SLOTS[i].equals(name)) return class_1304.shadowFromOrdinal(i);
        }
        throw new IllegalArgumentException("Invalid slot '" + name + "'");
    }
}
