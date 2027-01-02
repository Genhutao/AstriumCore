import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.io.DataInputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

// The harness pins each bundle and selects its stock symbol names before
// compilation. Decode with its real codecs and observed dynamic registries.
final class Protocol773Mojang {
    private static final PrintStream OUTPUT = System.out;
    private record Wire(int items, int entries, int chunk, int login, int recipeBook, int chat,
                        int advancements, int recipes) {}
    private static Wire ids;
    private jy registries;
    private java.util.function.Supplier<elw> newSection;
    private int sectionCount, reordered;
    private int frames, sessions, chunks, joins, full, known, recipeBooks, inventories, semantic, movements;

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    // ChunkData itself is just an opaque byte array in the packet codec.
    // Read the 24 Overworld or 16 End sections with the version's real palette
    // reader, including the biome holders built from this connection.
    private void terrain(aei packet) {
        var data = packet.f().a();
        try {
            int height = StockTerrain.height(chunks);
            for (int index = 0; index < height; ++index) {
                int count = data.getUnsignedShort(data.readerIndex());
                var section = newSection.get();
                section.a(data);
                int occupied = 0;
                for (int y = 0; y < 16; ++y) for (int z = 0; z < 16; ++z) for (int x = 0; x < 16; ++x) {
                    if (!section.a(x, y, z).l()) ++occupied;
                    if (((x | y | z) & 3) == 0)
                        check(section.c(x >> 2, y >> 2, z >> 2).b(), "unbound quart biome");
                }
                check(occupied == count && section.c() == (count == 0), "invalid section occupancy");
                sectionCount++;
            }
            check(!data.isReadable(), "trailing network terrain data");
        } finally {
            data.release();
        }
    }

    private static Map<Integer, List<Long>> heights(ByteBuf data) {
        int size = xo.a(data);
        check(size >= 0 && size < 16, "invalid height-map count");
        Map<Integer, List<Long>> result = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            int type = xo.a(data);
            int length = xo.a(data);
            check(length >= 0 && length < 1024, "invalid height-map size");
            var array = new ArrayList<Long>();
            for (int j = 0; j < length; j++) array.add(data.readLong());
            check(result.putIfAbsent(type, array) == null, "duplicate height-map key");
        }
        return result;
    }

    private static void compareChunks(ByteBuf wire, ByteBuf encoded) {
        check(xo.a(wire) == ids.chunk && xo.a(encoded) == ids.chunk, "wrong chunk id");
        check(wire.readLong() == encoded.readLong(), "changed chunk position");
        if (ac.c() < 770) {
            check(Objects.equals(wn.i(wire), wn.i(encoded)), "changed height-map NBT");
        } else {
            check(heights(wire).equals(heights(encoded)), "changed height-map data");
        }
        int sections = xo.a(wire);
        check(sections >= 0 && sections == xo.a(encoded) &&
                ByteBufUtil.equals(wire.readSlice(sections), encoded.readSlice(sections)), "changed chunk sections");
        int entities = xo.a(wire);
        check(entities >= 0 && entities <= 65536 && entities == xo.a(encoded), "changed block entity count");
        for (int i = 0; i < entities; i++) {
            check(wire.readByte() == encoded.readByte() && wire.readShort() == encoded.readShort() &&
                    xo.a(wire) == xo.a(encoded), "changed block entity position or type");
            // FriendlyByteBuf.readNbt compares compound keys regardless of order.
            check(Objects.equals(wn.i(wire), wn.i(encoded)), "changed block entity NBT");
        }
        check(ByteBufUtil.equals(wire, encoded), "changed chunk light");
    }

    private static Map<String, Set<Integer>> recipeProperties(ByteBuf buf) {
        check(xo.a(buf) == ids.recipes, "wrong recipe update id");
        Map<String, Set<Integer>> result = new LinkedHashMap<>();
        int size = xo.a(buf);
        check(size > 0 && size <= 128, "wrong recipe property table size");
        for (int i = 0; i < size; i++) {
            int length = xo.a(buf);
            check(length > 0 && length <= 512, "invalid recipe key length");
            String key = ByteBufUtil.hexDump(buf.readSlice(length));
            int count = xo.a(buf);
            check(count >= 0 && count < ids.items, "invalid recipe property set size");
            Set<Integer> members = new HashSet<>();
            for (int j = 0; j < count; j++) {
                int id = xo.a(buf);
                check(id > 0 && id < ids.items && members.add(id), "duplicate or unknown recipe item");
            }
            check(result.putIfAbsent(key, members) == null, "duplicate recipe property");
        }
        return result;
    }

    private static String rawKey(ByteBuf data) {
        int size = xo.a(data);
        check(size >= 0 && size < 131072, "invalid identifier length");
        return ByteBufUtil.hexDump(data.readSlice(size));
    }

    private record AdvancementState(String definitions, Set<String> removed,
                                    Map<String, Map<String, String>> progress, boolean show) {}

    private AdvancementState advancementState(ByteBuf data) {
        check(xo.a(data) == ids.advancements, "wrong advancement id");
        data.skipBytes(1); // reset flag, included in the exact prefix comparison
        aj.b.decode(new xg(data, registries)); // official list of advancement definitions
        String definitions = ByteBufUtil.hexDump(data, 0, data.readerIndex());
        int size = xo.a(data);
        check(size >= 0 && size <= 8192, "invalid removed advancements");
        Set<String> removed = new HashSet<>();
        for (int i = 0; i < size; i++) check(removed.add(rawKey(data)), "duplicate removed advancement");
        size = xo.a(data);
        check(size >= 0 && size <= 8192, "invalid progress count");
        Map<String, Map<String, String>> progress = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            String name = rawKey(data);
            int count = xo.a(data);
            check(count >= 0 && count <= 8192, "invalid criteria count");
            Map<String, String> criteria = new LinkedHashMap<>();
            for (int j = 0; j < count; j++) {
                String criterion = rawKey(data);
                String date = data.readBoolean() ? ByteBufUtil.hexDump(data.readSlice(8)) : "";
                check(criteria.putIfAbsent(criterion, date) == null, "duplicate criterion");
            }
            check(progress.putIfAbsent(name, criteria) == null, "duplicate progress");
        }
        boolean show = ac.c() >= 770 && data.readBoolean();
        check(!data.isReadable(), "trailing advancement data");
        return new AdvancementState(definitions, removed, progress, show);
    }

    private static void compareTags(abj first, abj second) throws Exception {
        check(first.b().keySet().equals(second.b().keySet()), "different tag registry keys");
        var tags = bdl.a.class.getDeclaredField("b");
        tags.setAccessible(true);
        for (var entry : first.b().entrySet()) {
            check(tags.get(entry.getValue()).equals(tags.get(second.b().get(entry.getKey()))),
                  "different tag entries: " + entry.getKey());
        }
    }

    private <T extends xa> aao<?> roundTrip(xd<T> protocol, int id, byte[] body, int phase,
                                             boolean client) throws Exception {
        var wire = Unpooled.buffer();
        var encoded = Unpooled.buffer();
        try {
            xo.a(wire, id);
            wire.writeBytes(body);
            var codec = protocol.c();
            aao<? super T> packet;
            try {
                packet = codec.decode(wire);
            } catch (RuntimeException failure) {
                throw new AssertionError("official decode stopped at byte " + wire.readerIndex() +
                                         " of " + wire.writerIndex(), failure);
            }
            check(!wire.isReadable(), "extra stock payload bytes=" + wire.readableBytes());
            if (packet instanceof aei chunk) terrain(chunk);
            wire.readerIndex(0);
            codec.encode(encoded, packet);
            if (!ByteBufUtil.equals(wire, encoded)) {
                // Both versions may reorder map entries. Decode the encoded
                // packet in full, then compare the complete map values.
                var again = codec.decode(encoded);
                check(!encoded.isReadable(), "trailing re-encoded bytes");
                encoded.readerIndex(0);
                if (phase == 3 && client && StockBoxLiterals.matches(ac.c(), id, wire, encoded)) {
                    reordered++;
                } else if (phase == 3 && !client && StockClick.matches(ac.c(), id)) {
                    StockClick.compare(wire, encoded, ac.c());
                    reordered++;
                } else if (phase == 3 && client && id == ids.chunk) {
                    compareChunks(wire, encoded);
                } else if (phase == 3 && client && id == (ac.c() < 770 ? 0x07 : 0x06)) {
                    check(xo.a(wire) == id && xo.a(encoded) == id && wire.readLong() == encoded.readLong() &&
                          xo.a(wire) == xo.a(encoded) && Objects.equals(wn.i(wire), wn.i(encoded)) &&
                          !wire.isReadable() && !encoded.isReadable(), "changed block entity update");
                } else if (phase == 3 && client && id == ids.recipes && ac.c() >= 768) {
                    check(recipeProperties(wire).equals(recipeProperties(encoded)), "changed recipe properties");
                    check(ByteBufUtil.equals(wire, encoded), "changed stonecutter recipes");
                } else if (phase == 3 && client && id == ids.advancements) {
                    check(advancementState(wire).equals(advancementState(encoded)), "changed advancement data");
                } else if (packet instanceof abj tags && again instanceof abj other) {
                    compareTags(tags, other);
                } else {
                    // ClientboundLoginPacket stores dimensions in a Set.
                    // Mojang also collapses a compound containing only "text"
                    // into a StringTag. Record equality covers the decoded
                    // component and overlay flag as well as the login fields.
                    check((packet instanceof aca || (phase == 3 && client && (id == ids.login || id == ids.chat)))
                            && packet.equals(again),
                          "unexplained stock byte change original=" +
                          ByteBufUtil.hexDump(wire, 0, Math.min(110, wire.writerIndex())) +
                          " actual=" + ByteBufUtil.hexDump(encoded, 0, Math.min(110, encoded.writerIndex())));
                }
                semantic++;
            }
            frames++;
            return packet;
        } finally {
            wire.release();
            encoded.release();
        }
    }

    private jy configure(List<aca> registry, abj tags, jy.b builtins, bas resources) {
        int registries = switch (ac.c()) {
            case 766 -> 8; case 767 -> 11; case 768, 769 -> 12; case 770 -> 20; case 774 -> 23; default -> 21;
        };
        int tagTables = ac.c() == 774 ? 14 : ac.c() == 770 ? 12 : 13;
        check(registry.size() == registries && tags != null && tags.b().size() == tagTables,
              "missing CONFIG registries or tags");
        Map<ami<? extends jx<?>>, ame.c> input = new LinkedHashMap<>();
        int withData = 0, entries = 0;
        for (var packet : registry) {
            for (var entry : packet.e()) {
                if (entry.b().isPresent()) withData++;
            }
            entries += packet.e().size();
            var data = new ame.c(packet.e(), tags.b().getOrDefault(packet.b(), bdl.a.a));
            check(input.putIfAbsent(packet.b(), data) == null, "duplicate dynamic registry");
        }
        check(entries == ids.entries && (withData == entries || withData == 0), "partial registry data");
        if (withData == 0) known++; else full++;
        var loaded = ame.a(input, withData == 0 ? resources : bas.b, builtins.c().toList(), ame.c);
        check(loaded.a().count() == registries, "network registry load failed");
        return new jy.c(Stream.concat(builtins.a(), loaded.a()));
    }

    private void trace(Path path, jy.b builtins, bas resources) throws Exception {
        var entries = new ArrayList<aca>();
        abj tags = null;
        xd<acr> clientbound = null;
        xd<ahr> serverbound = null;
        int phase = 0, seen = 0, beforeJoins = joins, beforeChunks = chunks;
        long remaining = 256L << 20;  // Long survival routes, bounded after gzip expansion.
        try (var stream = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            for (int direction; (direction = stream.read()) != -1; ) {
                int id = stream.readInt();
                int size = stream.readInt();
                check(++seen <= 262144 && (direction == 'S' || direction == 'C') &&
                      id >= 0 && size >= 0 && size <= (2 << 20), "invalid recorded frame");
                check((remaining -= 9L + size) >= 0, "trace exceeds 256 MiB");
                byte[] body = stream.readNBytes(size);
                check(body.length == size, "truncated recorded frame");
                boolean client = direction == 'C';
                try {
                    switch (phase) {
                        case 0 -> {
                            check(!client && id == 0, "expected handshake");
                            roundTrip(akb.b, id, body, phase, false);
                            phase++;
                        }
                        case 1 -> {
                            if (client) roundTrip(akl.d, id, body, phase, true);
                            else roundTrip(akl.b, id, body, phase, false);
                            if (!client && id == 3) phase++;
                        }
                        case 2 -> {
                            if (client) {
                                var packet = roundTrip(acf.d, id, body, phase, true);
                                if (packet instanceof aca registry) entries.add(registry);
                                if (packet instanceof abj received) {
                                    check(tags == null, "duplicate tag packet");
                                    tags = received;
                                }
                            } else {
                                roundTrip(acf.b, id, body, phase, false);
                                if (id == 3) {
                                    registries = configure(entries, tags, builtins, resources);
                                    var palettes = eme.a(registries);
                                    newSection = () -> new elw(palettes);
                                    var buffers = xg.a(registries);
                                    clientbound = ahq.c.a(buffers);
                                    serverbound = ahq.b.a(buffers, () -> true); // creative fixture
                                    phase++;
                                }
                            }
                        }
                        case 3 -> {
                            if (client) {
                                roundTrip(clientbound, id, body, phase, true);
                                if (id == ids.login) joins++;
                                if (id == ids.chunk) chunks++;
                                if (id == ids.recipeBook) recipeBooks++;
                                if (id == (ac.c() < 770 ? 0x13 : 0x12)) inventories++;
                            } else {
                                roundTrip(serverbound, id, body, phase, false);
                                int pos = ac.c() <= 767 ? 0x1a : ac.c() <= 770 ? 0x1c : 0x1d;
                                if (id == pos || id == pos + 1) movements++;  // Pos or PosRot
                            }
                        }
                        default -> throw new AssertionError("invalid phase");
                    }
                } catch (Throwable problem) {
                    throw new AssertionError(path + " #" + seen + " phase=" + phase + " " +
                            (char) direction + " id=0x" + Integer.toHexString(id) + " bytes=" + size, problem);
                }
            }
        }
        check(phase == 3 && joins == beforeJoins + 1 && chunks - beforeChunks >= 9, "incomplete trace " + path);
        sessions++;
    }

    public static void main(String[] args) throws Exception {
        ac.a();
        aml.a();
        ids = switch (ac.c()) {
            case 766 -> new Wire(1330, 196, 0x27, 0x2b, 0x41, 0x6c, 0x74, 0x77);
            case 767 -> new Wire(1333, 313, 0x27, 0x2b, 0x41, 0x6c, 0x74, 0x77);
            case 768 -> new Wire(1375, 323, 0x28, 0x2c, 0x44, 0x73, 0x7b, 0x7e);
            case 769 -> new Wire(1385, 325, 0x28, 0x2c, 0x44, 0x73, 0x7b, 0x7e);
            case 770 -> new Wire(1396, 357, 0x27, 0x2b, 0x43, 0x72, 0x7b, 0x7e);
            case 771 -> new Wire(1415, 361, 0x27, 0x2b, 0x43, 0x72, 0x7b, 0x7e);
            case 772 -> new Wire(1416, 363, 0x27, 0x2b, 0x43, 0x72, 0x7b, 0x7e);
            case 773 -> new Wire(1488, 363, 0x2c, 0x30, 0x48, 0x77, 0x80, 0x83);
            case 774 -> new Wire(1505, 371, 0x2c, 0x30, 0x48, 0x77, 0x80, 0x83);
            default -> throw new AssertionError("unknown protocol " + ac.c());
        };
        check(Runtime.version().feature() == 21 && ac.b().c().equals(args[0]),
              "unexpected JDK or official version, got " + ac.b().c() + " protocol=" + ac.c());
        var replay = new Protocol773Mojang();
        var pack = new anh.d(bad.c(), dso.d, false, false);
        try (var resources = pack.a().getSecond()) {
            var builtIns = ams.a().a(ams.a);
            var pending = bdk.a(resources, builtIns);
            pending.forEach(binding -> binding.d());
            for (int i = 1; i < args.length; i++) replay.trace(Path.of(args[i]), builtIns, resources);
        }
        check(replay.sessions > 0, "no PLAY evidence");
        OUTPUT.printf("PASS stock %s sessions=%d frames=%d joins=%d chunks=%d full=%d known=%d " +
                      "recipes=%d inventories=%d movements=%d semantic=%d sections=%d reordered=%d%n",
                      args[0], replay.sessions, replay.frames, replay.joins, replay.chunks, replay.full,
                      replay.known, replay.recipeBooks, replay.inventories, replay.movements, replay.semantic,
                      replay.sectionCount, replay.reordered);
    }
}
