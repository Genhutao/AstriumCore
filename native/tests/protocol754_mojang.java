import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.DataInputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.GZIPInputStream;

// Compiled by verify_native773 with the exact unmodified 1.16.4 or 1.16.5
// server on the class path. StockCommands is shared with the 1.17 verifier.
final class Protocol754Mojang {
    private static final PrintStream OUTPUT = System.out;
    private int frames, sessions, joins, chunks, movements, inventories, recipes, semantic, reordered;
    private pt pending;
    private gn access;
    private boolean tags, catalog;

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }

    private static Object field(Object obj, String name) throws Exception {
        var key = obj.getClass().getDeclaredField(name);
        key.setAccessible(true);
        return key.get(obj);
    }

    private void terrain(pt chunk) throws Exception {
        int x = (int) field(chunk, "a"), z = (int) field(chunk, "b"), mask = (int) field(chunk, "c");
        int[] ids = (int[]) field(chunk, "e");
        check((boolean) field(chunk, "h") && (mask >>> 16) == 0 && ids.length == 1024, "partial terrain");
        var biomes = access.b(gm.ay);
        for (int id : ids) check(id >= 0 && biomes.a(id) != null && biomes.a(biomes.a(id)) == id, "unknown biome");
        var input = new nf(Unpooled.wrappedBuffer((byte[]) field(chunk, "f")));
        try {
            // The headless 1.16 JAR has no client-only LevelChunkSection
            // reader. Check every packed index against its real Block state map.
            for (int y = 0; y < 16; y++) {
                if ((mask & (1 << y)) == 0) continue;
                int count = input.readUnsignedShort(), width = input.readUnsignedByte();
                check(count <= 4096 && (width >= 4 && width <= 8 || width == 15), "section width/count");
                int[] palette = null;
                if (width <= 8) {
                    int length = input.i();
                    check(length > 0 && length <= 1 << width, "palette length");
                    palette = new int[length];
                    for (int n = 0; n < length; n++) {
                        palette[n] = input.i();
                        check(buo.m.a(palette[n]) != null, "unmapped palette entry");
                    }
                }
                int per = 64 / width, words = (4096 + per - 1) / per;
                check(input.i() == words, "section word count");
                int occupied = 0;
                for (int n = 0; n < words; n++) {
                    long word = input.readLong();
                    for (int k = 0; k < per && n * per + k < 4096; k++, word >>>= width) {
                        int index = (int) (word & ((1L << width) - 1));
                        int id = palette == null ? index : palette[index];
                        var state = buo.m.a(id);
                        check(state != null && buo.m.a(state) == id, "unknown state");
                        if (!state.g()) occupied++;
                    }
                }
                check(occupied == count, "wrong non-air count");
            }
            check(!input.isReadable(), "trailing chunk data");
            for (var obj : (List<?>) field(chunk, "g")) {
                var tag = (md) obj;
                check(tag.d().containsAll(List.of("id", "x", "y", "z")) && !tag.l("id").isEmpty() &&
                      (tag.h("x") >> 4) == x && (tag.h("z") >> 4) == z &&
                      tag.h("y") >= 0 && tag.h("y") < 256, "invalid block entity");
            }
        } finally {
            input.release();
        }
        pending = chunk;
        chunks++;
    }

    private void light(pw packet) throws Exception {
        if (pending != null) {
            check(field(pending, "a").equals(field(packet, "a")) &&
                  field(pending, "b").equals(field(packet, "b")), "light coordinates");
            pending = null;
        }
        for (int i = 0; i < 2; i++) {
            int active = (int) field(packet, i == 0 ? "c" : "d");
            int empty = (int) field(packet, i == 0 ? "e" : "f");
            var arrays = (List<?>) field(packet, i == 0 ? "g" : "h");
            check(((active | empty) >>> 18) == 0 && (active & empty) == 0 &&
                  arrays.size() == Integer.bitCount(active), "invalid light masks");
            for (Object data : arrays) check(((byte[]) data).length == 2048, "incorrect light size");
        }
    }

    private static List<java.util.Map<vk, List<Integer>>> tagGroups(nf buf) {
        var groups = new java.util.ArrayList<java.util.Map<vk, List<Integer>>>();
        int keys = 0, values = 0;
        for (int n = 0; n < 4; n++) {
            var group = new java.util.HashMap<vk, List<Integer>>();
            int size = buf.i();
            check(size >= 0 && size <= 147, "tag group size");
            keys += size;
            for (int i = 0; i < size; i++) {
                var name = buf.p();
                int count = buf.i();
                check(count >= 0 && count <= 1411, "tag size");
                values += count;
                var entries = new java.util.ArrayList<Integer>();
                for (int k = 0; k < count; k++) entries.add(buf.i());
                check(group.put(name, entries) == null, "duplicate tag");
            }
            groups.add(group);
        }
        check(!buf.isReadable() && keys == 147 && values == 1411, "wrong tag coverage");
        return groups;
    }

    private record Definition(vk parent, String display, Set<String> criteria, List<List<String>> requirements) {}
    private record Advancements(boolean reset, Map<vk, Definition> definitions,
                                Set<vk> removed, Map<vk, Map<String, String>> progress) {}

    private static int count(nf data) {
        int n = data.i();
        check(n >= 0 && n <= 8192, "invalid advancement count");
        return n;
    }

    private static Advancements advancements(nf data) {
        boolean reset = data.readBoolean();
        var definitions = new HashMap<vk, Definition>();
        for (int i = count(data); i > 0; i--) {
            vk id = data.p(), parent = data.readBoolean() ? data.p() : null;
            int start = data.readerIndex();
            if (data.readBoolean()) ah.b(data);
            String display = ByteBufUtil.hexDump(data, start, data.readerIndex() - start);
            // The stock key set is a HashMap. Preserve every requirement
            // row, including its order, but compare criterion names as keys.
            var criteria = new HashSet<String>();
            for (int j = count(data); j > 0; j--)
                check(criteria.add(data.e(32767)), "duplicate criterion");
            var rows = new java.util.ArrayList<List<String>>();
            for (int j = count(data); j > 0; j--) {
                var row = new java.util.ArrayList<String>();
                for (int k = count(data); k > 0; k--) {
                    String key = data.e(32767);
                    check(criteria.contains(key), "unbound criterion");
                    row.add(key);
                }
                rows.add(row);
            }
            check(definitions.put(id, new Definition(parent, display, criteria, rows)) == null, "duplicate definition");
        }
        var removed = new HashSet<vk>();
        for (int i = count(data); i > 0; i--) check(removed.add(data.p()), "duplicate removal");
        var progress = new HashMap<vk, Map<String, String>>();
        for (int i = count(data); i > 0; i--) {
            vk id = data.p();
            var criteria = new HashMap<String, String>();
            for (int j = count(data); j > 0; j--) {
                String key = data.e(32767);
                String date = data.readBoolean() ? ByteBufUtil.hexDump(data.readSlice(8)) : "";
                check(criteria.put(key, date) == null, "duplicate progress criterion");
            }
            check(progress.put(id, criteria) == null, "duplicate progress entry");
        }
        check(!data.isReadable(), "trailing advancement bytes");
        return new Advancements(reset, definitions, removed, progress);
    }

    private void equivalent(oj<?> packet, oj<?> again, nf a, nf b) throws Exception {
        if (packet instanceof pd) {
            StockCommands.compare(a, b);
        } else if (packet instanceof px) {
            check(ByteBufUtil.equals(a.readSlice(7), b.readSlice(7)), "login header");
            int n = a.i();
            check(n == 3 && n == b.i(), "dimension count");
            var levels = new HashSet<vk>();
            for (int i = 0; i < n; i++) check(levels.add(a.p()), "duplicate dimension");
            for (int i = 0; i < n; i++) check(levels.remove(b.p()), "unknown dimension");
            check(Objects.equals(a.l(), b.l()) && Objects.equals(a.l(), b.l()) &&
                  ByteBufUtil.equals(a, b), "login registries or flags changed");
        } else if (packet instanceof rt) {
            check(advancements(a).equals(advancements(b)), "changed advancements");
        } else if (packet instanceof rx) {
            check(tagGroups(a).equals(tagGroups(b)), "changed tags");
        } else if (packet instanceof ow) {
            // The 1.16 codec serializes the tile's CompoundTag from a map.
            // Require identical position, action and typed keys and values.
            check(a.readLong() == b.readLong() && a.readUnsignedByte() == b.readUnsignedByte() &&
                  Objects.equals(a.l(), b.l()) && !a.isReadable() && !b.isReadable(),
                  "changed block entity update");
        } else if (packet instanceof pt) {
            for (String k : List.of("a", "b", "c", "d", "e", "f", "g", "h"))
                check(Objects.deepEquals(field(packet, k), field(again, k)), "terrain changed " + k);
        } else {
            throw new AssertionError("unexpected stock rewrite " + packet.getClass() + " " +
                ByteBufUtil.hexDump(a, 0, Math.min(a.writerIndex(), 72)) + " -> " +
                ByteBufUtil.hexDump(b, 0, Math.min(b.writerIndex(), 72)));
        }
        reordered++;
        semantic++;
    }

    private void frame(String phase, boolean client, int id, byte[] body) throws Exception {
        var protocol = ne.valueOf(phase);
        var side = ok.valueOf(client ? "CLIENTBOUND" : "SERVERBOUND");
        var input = new nf(Unpooled.wrappedBuffer(body));
        var encoded = new nf(Unpooled.buffer());
        try {
            var packet = protocol.a(side, id);
            check(packet != null, "unknown packet");
            packet.a(input);
            check(!input.isReadable() && protocol.a(side, packet) == id, "wrong packet id or length");
            packet.b(encoded);
            input.readerIndex(0);
            if (!ByteBufUtil.equals(input, encoded)) {
                var again = protocol.a(side, id);
                again.a(encoded);
                check(!encoded.isReadable() && packet.getClass() == again.getClass(), "changed packet");
                encoded.readerIndex(0);
                equivalent(packet, again, input, encoded);
            }
            if (!phase.equals("PLAY")) return;
            if (!client) {
                if (id == 0x12 || id == 0x13) movements++;
                return;
            }
            if (pending != null) check(packet instanceof pw, "missing 1.16 light");
            if (packet instanceof px) {
                check(access == null, "duplicate Join Game");
                access = (gn) field(packet, "g");
                check(access.b(gm.K).d().size() == 4 && access.b(gm.ay).d().size() == 79 &&
                      (boolean) field(packet, "o"), "incomplete registry or non-flat world");
                joins++;
            } else if (packet instanceof pt chunk) terrain(chunk);
            else if (packet instanceof pw update) light(update);
            else if (packet instanceof rx) {
                check(!tags, "duplicate tags");
                tags = true;
            } else if (packet instanceof rw) {
                check(!catalog && ((List<?>) field(packet, "a")).size() == 859, "recipe count");
                catalog = true;
                recipes++;
            } else if (packet instanceof pg) inventories++;
        } finally {
            input.release();
            encoded.release();
        }
    }

    private void trace(Path path) throws Exception {
        access = null;
        tags = catalog = false;
        int previous = chunks, seen = 0, inventory = inventories;
        String phase = "HANDSHAKING";
        long remaining = 256L << 20;
        try (var input = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            for (int dir; (dir = input.read()) != -1;) {
                int id = input.readInt(), size = input.readInt();
                check(++seen <= 262144 && (dir == 'S' || dir == 'C') && id >= 0 && id <= 255 &&
                      size >= 0 && size <= 2 << 20 && (remaining -= size + 9L) >= 0, "invalid trace header");
                byte[] data = input.readNBytes(size);
                check(data.length == size, "truncated trace");
                try {
                    frame(phase, dir == 'C', id, data);
                    if (phase.equals("HANDSHAKING") && dir == 'S' && id == 0) phase = "LOGIN";
                    else if (phase.equals("LOGIN") && dir == 'C' && id == 2) phase = "PLAY";
                    frames++;
                } catch (Throwable ex) {
                    throw new AssertionError(path + " #" + seen + " " + phase + " " + (char) dir +
                                             " id=0x" + Integer.toHexString(id) + " length=" + size, ex);
                }
            }
        }
        check(access != null && pending == null && tags && catalog && inventories > inventory &&
              chunks >= previous + 9 && phase.equals("PLAY"), "incomplete session");
        sessions++;
    }

    public static void main(String[] args) throws Exception {
        check(Runtime.version().feature() == 21 && w.b() == 754 && w.a().getName().equals(args[0]), "wrong JAR or JVM");
        vm.a();
        var test = new Protocol754Mojang();
        for (int i = 1; i < args.length; i++) test.trace(Path.of(args[i]));
        check(test.sessions > 0 && test.joins == test.sessions, "missing sessions");
        OUTPUT.printf("PASS stock %s sessions=%d frames=%d joins=%d chunks=%d full=%d known=0 " +
                      "recipes=%d inventories=%d movements=%d semantic=%d sections=%d reordered=%d%n",
                      args[0], test.sessions, test.frames, test.joins, test.chunks, test.joins,
                      test.recipes, test.inventories, test.movements, test.semantic, test.chunks * 16, test.reordered);
    }
}
