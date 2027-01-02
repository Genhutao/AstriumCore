// The packet does not carry the dimension height. Check exactly the
// sequence from the independently parsed join and respawn frames.
final class StockTerrain {
    private static final String FRAMES = System.getProperty("astrium.terrain", "");

    static int height(int chunk) {
        if (FRAMES.isEmpty()) return 24;
        return switch (FRAMES.charAt(chunk)) {
            case 'O' -> 24;
            case 'N', 'E' -> 16;
            default -> throw new AssertionError("invalid dimension");
        };
    }

    static int sections(int chunks) {
        if (!FRAMES.isEmpty() && FRAMES.length() != chunks) throw new AssertionError("wrong chunk count");
        int total = 0;
        for (int i = 0; i < chunks; i++) total += height(i);
        return total;
    }
}

// Enabled only for the portable tile fixture. The official codecs can
// compact plain NBT text to TAG_String. Permit exactly the two complete
// fixture literals in that direction and require all other bytes unchanged.
final class StockBoxLiterals {
    private static final boolean ENABLED = Boolean.getBoolean("astrium.boxLiterals");
    private record Literal(byte[] compound, byte[] string) {
        static Literal of(String value) {
            var text = value.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            byte[] string = new byte[3 + text.length];
            string[0] = 8;
            string[2] = (byte) text.length;
            System.arraycopy(text, 0, string, 3, text.length);
            byte[] compound = new byte[8 + string.length];
            byte[] key = {10, 8, 0, 4, 't', 'e', 'x', 't'};
            System.arraycopy(key, 0, compound, 0, key.length);
            System.arraycopy(string, 1, compound, key.length, string.length - 1);
            return new Literal(compound, string);
        }

        static Literal lockKey() {
            // Inside the lock predicate this is a named tag. Its key
            // follows the tag type in both encodings.
            var key = "minecraft:custom_name".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            var literal = of("Key");
            return new Literal(named(literal.compound(), key), named(literal.string(), key));
        }

        private static byte[] named(byte[] tag, byte[] key) {
            byte[] result = new byte[tag.length + 2 + key.length];
            result[0] = tag[0];
            result[2] = (byte) key.length;
            System.arraycopy(key, 0, result, 3, key.length);
            System.arraycopy(tag, 1, result, 3 + key.length, tag.length - 1);
            return result;
        }
    }
    private static final Literal[] VALUES = {Literal.of("Vault"), Literal.of("Key"), Literal.lockKey()};

    private static boolean starts(byte[] data, int i, byte[] expected) {
        return i + expected.length <= data.length &&
               java.util.Arrays.equals(data, i, i + expected.length, expected, 0, expected.length);
    }

    static boolean matches(int protocol, int id, ByteBuf original, ByteBuf encoded) {
        if (!ENABLED || original.readableBytes() <= encoded.readableBytes()) return false;
        // The fixture's names can occur only in menu contents, slot changes
        // and the held item of an equipment update.
        final int equipment = switch (protocol) {
            case 766, 767 -> 0x5b;
            case 768, 769 -> 0x60;
            case 770, 771, 772 -> 0x5f;
            case 773, 774 -> 0x64;
            case 775, 776 -> 0x66;
            case 777 -> 0x68;
            case 778 -> 0x69;
            default -> -1;
        };
        final int content = protocol < 770 || protocol == 778 ? 0x13 : 0x12;
        if (equipment < 0 || (id != content && id != content + 2 && id != equipment)) return false;
        byte[] a = ByteBufUtil.getBytes(original), b = ByteBufUtil.getBytes(encoded);
        int i = 0, j = 0, changes = 0;
        next: while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++;
                j++;
                continue;
            }
            for (var value : VALUES) {
                if (starts(a, i, value.compound()) && starts(b, j, value.string())) {
                    i += value.compound().length;
                    j += value.string().length;
                    changes++;
                    continue next;
                }
            }
            return false;
        }
        return i == a.length && j == b.length && changes > 0;
    }
}

// Shared by the pinned 755–778 stock replay drivers. The complete packets
// already passed decode -> encode -> decode using the original release.
// Locate the boundaries of the exact fixture stacks and compare each as raw
// bytes. Only the order of entries in the changed-slot map may differ.
final class StockClick {
    private record Snapshot(String header, java.util.Map<Integer, String> changed, String cursor) {}

    static boolean matches(int protocol, int id) {
        return id == (protocol <= 758 ? 8 : protocol == 759 || protocol == 761 ? 10 : protocol < 764 ? 11 : protocol <= 765 ? 13 :
                      protocol <= 767 ? 14 : protocol <= 770 ? 16 :
                      protocol <= 774 ? 17 : 18);
    }

    private static int number(ByteBuf data) {
        int n = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int code = data.readUnsignedByte();
            if (shift == 28 && code > 7) throw new AssertionError("invalid click VarInt");
            n |= (code & 127) << shift;
            if (code < 128) return n;
        }
        throw new AssertionError("unterminated click VarInt");
    }

    private static String tagName(ByteBuf data) {
        int length = data.readUnsignedShort();
        if (length == 0 || length > 64) throw new AssertionError("bad prediction tag length");
        byte[] raw = new byte[length];
        data.readBytes(raw);
        return new String(raw, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static void oldStack(ByteBuf data, int protocol) {
        if (data.readByte() <= 0) throw new AssertionError("bad prediction count");
        int type = data.readUnsignedByte();
        if (type == 0) return;
        if (type != 10 || (protocol < 764 && data.readUnsignedShort() != 0))
            throw new AssertionError("bad prediction compound");
        boolean damage = false, enchanted = false;
        while ((type = data.readUnsignedByte()) != 0) {
            String key = tagName(data);
            if (type == 3 && !damage && key.equals("Damage") && data.readInt() >= 0) {
                damage = true;
                continue;
            }
            boolean stored = key.equals("StoredEnchantments");
            if (type != 9 || enchanted || !(stored || key.equals("Enchantments")) ||
                data.readByte() != 10 || data.readInt() != 1 || data.readByte() != 2 ||
                !tagName(data).equals("lvl") || data.readShort() != (stored ? 1 : 2) ||
                data.readByte() != 8 || !tagName(data).equals("id") ||
                !tagName(data).equals(stored ? "minecraft:mending" : "minecraft:sharpness") ||
                data.readByte() != 0) throw new AssertionError("unexpected prediction NBT");
            enchanted = true;
        }
        if (!damage && !enchanted) throw new AssertionError("empty prediction compound");
    }

    private static void oldComponents(ByteBuf data, int protocol) {
        int count = number(data);
        if (count > 2 || number(data) != 0) throw new AssertionError("unsupported prediction patch");
        boolean damage = false, enchanted = false;
        for (int i = 0; i < count; ++i) {
            int key = number(data);
            if (key == 3 && !damage) {
                number(data);
                damage = true;
                continue;
            }
            boolean stored = key == (protocol < 768 ? 23 : 33);
            int mending = protocol == 766 ? 40 : 22;
            int sharpness = protocol == 766 ? 13 : 32;
            if (enchanted || !(stored || key == (protocol < 768 ? 9 : 10)) || number(data) != 1 ||
                number(data) != (stored ? mending : sharpness) || number(data) != (stored ? 1 : 2) ||
                data.readByte() != 1) throw new AssertionError("unexpected prediction enchantment");
            enchanted = true;
        }
    }

    private static String stack(ByteBuf data, int protocol) {
        int start = data.readerIndex();
        int prefix = number(data);
        if (prefix != 0) {
            if (prefix > 127 || ((protocol < 766 || protocol >= 770) && prefix != 1) || number(data) <= 0)
                throw new AssertionError("invalid prediction stack");
            if (protocol < 766) {
                oldStack(data, protocol);
            } else if (protocol < 770) {
                oldComponents(data, protocol);
            } else {
                int count = number(data);
                if (count <= 0 || count > 127) throw new AssertionError("invalid predicted count");
                if (number(data) != 0 || number(data) != 0)
                    throw new AssertionError("unsupported component prediction");
            }
        }
        return ByteBufUtil.hexDump(data, start, data.readerIndex() - start);
    }

    private static Snapshot read(ByteBuf data, int protocol) {
        if (protocol >= 766) number(data);  // These drivers include the packet ID.
        number(data);  // container ID, one-byte fixture value before 1.21.2
        if (protocol >= 756) number(data);  // revision introduced in 1.17.1
        data.skipBytes(3);  // slot and button
        number(data);  // click type
        int count = number(data);
        if (count > 128) throw new AssertionError("oversize prediction map");
        String header = ByteBufUtil.hexDump(data, 0, data.readerIndex());
        var slots = new java.util.HashMap<Integer, String>();
        for (int i = 0; i < count; i++) {
            int slot = data.readShort();
            if (slots.putIfAbsent(slot, stack(data, protocol)) != null)
                throw new AssertionError("duplicate prediction slot");
        }
        var snapshot = new Snapshot(header, slots, stack(data, protocol));
        if (data.isReadable()) throw new AssertionError("trailing prediction data");
        return snapshot;
    }

    static void compare(ByteBuf left, ByteBuf right, int protocol) {
        if (!read(left, protocol).equals(read(right, protocol)))
            throw new AssertionError("modified click prediction");
    }
}
