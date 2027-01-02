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

// Shared by the pinned 761–778 stock replay drivers. An ItemStack or
// HashedStack is accepted here only in its plain, component-free form.
// The two complete packets already passed decode -> encode -> decode using
// the original release. Allow only reordering of changed-slot map entries.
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

    private static String stack(ByteBuf data, int protocol) {
        int start = data.readerIndex();
        int prefix = number(data);
        if (prefix != 0) {
            if (prefix > 127 || ((protocol < 766 || protocol >= 770) && prefix != 1) || number(data) <= 0)
                throw new AssertionError("invalid prediction stack");
            if (protocol < 766) {
                if (data.readByte() <= 0 || data.readByte() != 0)
                    throw new AssertionError("unsupported NBT prediction");
            } else {
                if (protocol >= 770) {
                    int count = number(data);
                    if (count <= 0 || count > 127) throw new AssertionError("invalid predicted count");
                }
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
