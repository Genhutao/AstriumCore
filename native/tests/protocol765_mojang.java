import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.io.DataInputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.GZIPInputStream;

// Both pinned 1.20.3 and 1.20.4 server bundles use the pre-StreamCodec
// ConnectionProtocol factories. Resolve every frame through the exact
// direction and phase. No data from the later registry loader is assumed.
final class Protocol765Mojang {
    private static final PrintStream OUTPUT = System.out;
    private static final String[] PHASES = {"HANDSHAKING", "LOGIN", "CONFIGURATION", "PLAY"};
    private int frames, sessions, joins, chunks, sections, full, recipes, inventories, moves, semantic;
    private iu registries;
    private boolean tags;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void terrain(aak packet) {
        var data = packet.e().a();
        try {
            var biomes = registries.d(ke.at);
            int height = StockTerrain.height(chunks);
            for (int index = 0; index < height; index++) {
                int count = data.getUnsignedShort(data.readerIndex());
                var section = new dlp(biomes);
                section.a(data);
                int occupied = 0;
                for (int y = 0; y < 16; ++y) for (int z = 0; z < 16; ++z) for (int x = 0; x < 16; ++x) {
                    if (!section.a(x, y, z).i()) occupied++;
                    if (((x | y | z) & 3) == 0)
                        check(section.c(x >> 2, y >> 2, z >> 2).b(), "unbound biome");
                }
                check(occupied == count && section.c() == (count == 0), "invalid section occupancy");
                sections++;
            }
            check(!data.isReadable(), "trailing section bytes");
        } finally {
            data.release();
        }
        chunks++;
    }

    private static void compareChunks(ui a, ui b) {
        check(a.readLong() == b.readLong() && Objects.equals(a.q(), b.q()), "changed chunk or height map");
        int length = a.n();
        check(length >= 0 && length == b.n() &&
              ByteBufUtil.equals(a.readSlice(length), b.readSlice(length)), "changed section bytes");
        int count = a.n();
        check(count >= 0 && count <= 65536 && count == b.n(), "changed block entity count");
        for (int i = 0; i < count; i++) {
            check(a.readByte() == b.readByte() && a.readShort() == b.readShort() && a.n() == b.n() &&
                  Objects.equals(a.q(), b.q()), "changed block entity");
        }
        check(ByteBufUtil.equals(a, b), "changed light data");
    }

    private static void compareTags(xp a, xp b) throws Exception {
        check(a.a().keySet().equals(b.a().keySet()), "changed tag registry keys");
        var field = asz.a.class.getDeclaredField("a");
        field.setAccessible(true);
        for (var entry : a.a().entrySet())
            check(field.get(entry.getValue()).equals(field.get(b.a().get(entry.getKey()))), "changed tag contents");
    }

    private record Advancements(String definitions, Set<String> removed, Map<String, Map<String, String>> progress) {}
    private static Advancements advancements(ui buf) {
        buf.skipBytes(1);
        int count = buf.n();
        check(count >= 0 && count <= 8192, "invalid definitions");
        for (int i = 0; i < count; i++) af.b(buf);
        String definitions = ByteBufUtil.hexDump(buf, 0, buf.readerIndex());
        Set<String> removed = new HashSet<>();
        count = buf.n();
        check(count >= 0 && count <= 8192, "invalid removed advancements");
        for (int i = 0; i < count; i++) check(removed.add(buf.s()), "duplicate removed advancement");
        Map<String, Map<String, String>> progress = new HashMap<>();
        count = buf.n();
        check(count >= 0 && count <= 8192, "invalid advancement progress");
        for (int i = 0; i < count; i++) {
            String name = buf.s();
            int size = buf.n();
            check(size >= 0 && size <= 8192, "invalid criteria count");
            var criteria = new HashMap<String, String>();
            for (int j = 0; j < size; j++) {
                String key = buf.s();
                String date = buf.readBoolean() ? ByteBufUtil.hexDump(buf.readSlice(8)) : "";
                check(criteria.putIfAbsent(key, date) == null, "duplicate criterion");
            }
            check(progress.putIfAbsent(name, criteria) == null, "duplicate progress");
        }
        check(!buf.isReadable(), "trailing advancement bytes");
        return new Advancements(definitions, removed, progress);
    }

    private void frame(int phase, boolean client, int id, byte[] body) throws Exception {
        var protocol = uh.valueOf(PHASES[phase]);
        var bound = protocol.b(xg.valueOf(client ? "CLIENTBOUND" : "SERVERBOUND"));
        var wire = new ui(Unpooled.wrappedBuffer(body));
        var encoded = new ui(Unpooled.buffer());
        try {
            var packet = bound.a(id, wire);
            check(packet != null && !wire.isReadable() && bound.a(packet) == id, "wrong packet id or length");
            packet.a(encoded);
            wire.readerIndex(0);
            if (!ByteBufUtil.equals(wire, encoded)) {
                var again = bound.a(id, encoded);
                check(!encoded.isReadable() && packet.getClass() == again.getClass(), "changed packet kind");
                encoded.readerIndex(0);
                if (phase == 3 && !client && StockClick.matches(765, id)) {
                    StockClick.compare(wire, encoded, 765);
                    reordered++;
                } else if (packet instanceof yv) {
                    check(Objects.equals(wire.q(), encoded.q()) && !wire.isReadable() && !encoded.isReadable(),
                          "registry data changed");
                } else if (packet instanceof xp first && again instanceof xp second) {
                    compareTags(first, second);
                } else if (packet instanceof aak) {
                    compareChunks(wire, encoded);
                } else if (phase == 3 && client && id == 0x07) {
                    // BlockEntityData: the codec can reorder compound keys.
                    check(wire.readLong() == encoded.readLong() && wire.n() == encoded.n() &&
                          Objects.equals(wire.q(), encoded.q()) && !wire.isReadable() && !encoded.isReadable(),
                          "changed block entity update");
                } else if (packet instanceof adc) {
                    check(advancements(wire).equals(advancements(encoded)), "changed advancements");
                } else {
                    check((packet instanceof aap || packet instanceof acv || packet instanceof aaz) &&
                          packet.equals(again), "unexplained packet change " +
                          ByteBufUtil.hexDump(wire, 0, Math.min(100, wire.writerIndex())) + " => " +
                          ByteBufUtil.hexDump(encoded, 0, Math.min(100, encoded.writerIndex())));
                }
                semantic++;
            }
            if (packet instanceof yv table) {
                check(registries == null && table.a().a().count() == 6 &&
                      table.a().c().mapToInt(entry -> entry.b().e().size()).sum() == 145,
                      "incomplete or duplicate combined registry");
                registries = table.a();
                full++;
            } else if (packet instanceof xp networkTags) {
                check(!tags && networkTags.a().size() == 12, "wrong Update Tags");
                tags = true;
            } else if (packet instanceof aap login) {
                check(registries.d(ke.ay).a(login.l().a()) != null, "missing spawn dimension type");
                joins++;
            } else if (packet instanceof aak chunk) {
                terrain(chunk);
            } else if (packet instanceof adf catalog) {
                check(catalog.a().size() == 1174, "incomplete recipe catalog");
            } else if (packet instanceof abh) {
                recipes++;
            } else if (packet instanceof zu) {
                inventories++;
            } else if (packet instanceof aeg.a || packet instanceof aeg.b) {
                moves++;
            }
            frames++;
        } finally {
            wire.release();
            encoded.release();
        }
    }

    private int reordered;

    private void trace(Path path) throws Exception {
        int phase = 0, seen = 0, previousJoins = joins, previousChunks = chunks;
        long remaining = 256L << 20;  // Long survival routes, bounded after gzip expansion.
        registries = null;
        tags = false;
        try (var input = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            for (int direction; (direction = input.read()) != -1;) {
                int id = input.readInt();
                int length = input.readInt();
                check((direction == 'C' || direction == 'S') && ++seen <= 262144 && id >= 0 &&
                      length >= 0 && length <= 2 << 20, "invalid trace header");
                check((remaining -= 9L + length) >= 0, "trace exceeds 256 MiB");
                byte[] body = input.readNBytes(length);
                check(body.length == length, "short trace frame");
                boolean client = direction == 'C';
                try {
                    frame(phase, client, id, body);
                    if (!client && ((phase == 0 && id == 0) || (phase == 1 && id == 3))) phase++;
                    else if (phase == 2 && !client && id == 2) {
                        check(registries != null && tags, "incomplete CONFIG");
                        phase++;
                    }
                } catch (Throwable cause) {
                    throw new AssertionError(path + " #" + seen + " phase=" + phase + " " + (char) direction +
                                             " id=0x" + Integer.toHexString(id) + " bytes=" + length, cause);
                }
            }
        }
        check(phase == 3 && joins == previousJoins + 1 && chunks > previousChunks, "missing PLAY evidence");
        sessions++;
    }

    public static void main(String[] args) throws Exception {
        aa.a();
        check(Runtime.version().feature() == 21 && aa.c() == 765 && aa.b().c().equals(args[0]),
              "wrong server release or JVM");
        ahi.a();
        var test = new Protocol765Mojang();
        for (int i = 1; i < args.length; i++) test.trace(Path.of(args[i]));
        check(test.sessions > 0 && test.sections == StockTerrain.sections(test.chunks),
              "missing section evidence");
        OUTPUT.printf("PASS stock %s sessions=%d frames=%d joins=%d chunks=%d full=%d known=0 " +
                      "recipes=%d inventories=%d movements=%d semantic=%d sections=%d reordered=%d%n",
                      args[0], test.sessions, test.frames, test.joins, test.chunks, test.full,
                      test.recipes, test.inventories, test.moves, test.semantic, test.sections, test.reordered);
    }
}
