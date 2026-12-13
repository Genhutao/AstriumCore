import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;

import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.List;
import java.util.UUID;

// Offline fixture generator. Compile and run against the pinned Mojang 1.12.2
// server.jar only. It invokes the actual packet serializers without starting a server.
class Legacy340Mojang {
    private static final long KEEPALIVE = -0x0123456789ABCDEF9L;
    private static final int TELEPORT = 300;

    private static gy buffer() {
        return new gy(Unpooled.buffer());
    }

    private static byte[] bytes(gy buf) {
        byte[] result = new byte[buf.readableBytes()];
        buf.readBytes(result);
        buf.release();
        return result;
    }

    private static void field(Class<?> type, Object target, String name, Object value)
            throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void fixture(Path dir, String name, gx state, hu direction,
                                ht<?> packet, int expectedId) throws Exception {
        int id = state.a(direction, packet);
        if (id != expectedId || state.a(direction, id).getClass() != packet.getClass()) {
            throw new AssertionError(name + " registration " + id);
        }
        gy body = buffer();
        body.d(id);
        packet.b(body);
        byte[] data = bytes(body);
        gy frame = buffer();
        frame.d(data.length);
        frame.writeBytes(data);
        Files.write(dir.resolve(name + ".bin"), bytes(frame));
    }

    private static lk movement(int id, boolean ground) throws Exception {
        lk packet = (lk) gx.b.a(hu.a, id);
        field(lk.class, packet, "a", 1.25);
        field(lk.class, packet, "b", 255.5);
        field(lk.class, packet, "c", -100.125);
        field(lk.class, packet, "d", -45.5F);
        field(lk.class, packet, "e", 89.25F);
        field(lk.class, packet, "f", ground);
        return packet;
    }

    private static void section(axw chunk, int y, boolean sky, int[] states) {
        axx section = new axx(y * 16, sky);
        for (int i = 0; i < 4096; i++) {
            section.a(i % 16, i / 256, (i / 16) % 16, aow.i.a(states[i % states.length]));
        }
        for (int i = 0; i < 2048; i++) {
            section.h().a()[i] = (byte) (i * 7 + y);
            if (sky) {
                section.i().a()[i] = (byte) (i * 11 + y);
            }
        }
        chunk.h()[y] = section;
    }

    private static je chunk(axw chunk, boolean full, boolean sky, int mask, List<fy> tags)
            throws Exception {
        // The constructor takes a live World to obtain the dimension. Call the same
        // stock section collector and packet serializer with an explicit sky flag.
        je packet = new je();
        field(je.class, packet, "f", full);
        gy data = buffer();
        int actualMask = packet.a(data, chunk, sky, mask);
        field(je.class, packet, "a", chunk.b);
        field(je.class, packet, "b", chunk.c);
        field(je.class, packet, "c", actualMask);
        field(je.class, packet, "d", bytes(data));
        field(je.class, packet, "e", tags);
        return packet;
    }

    private static void worldFixtures(Path dir) throws Exception {
        int[] ids = new int[300];
        int count = 0;
        int max = 0;
        short[] metadataMasks = new short[256];
        for (int i = 0; i < 8192; i++) {
            awt block = aow.i.a(i);
            if (block == null || aow.i.a(block) != i) {
                continue;
            }
            max = i;
            metadataMasks[i >> 4] |= (short) (1 << (i & 15));
            if (count < ids.length) {
                ids[count++] = i;
            }
        }
        if (count != ids.length || ids[0] != 0 || rk.d(aow.i.a()) != 13) {
            throw new AssertionError("official legacy registry width/count");
        }
        try (DataOutputStream idsFile = new DataOutputStream(Files.newOutputStream(
                dir.resolve("states.bin")))) {
            for (int n : ids) {
                idsFile.writeShort(n);
            }
        }
        try (DataOutputStream masksFile = new DataOutputStream(Files.newOutputStream(
                dir.resolve("metadata-masks.bin")))) {
            for (short mask : metadataMasks) {
                masksFile.writeShort(mask);
            }
        }
        System.out.println("Mojang legacy block registry size=" + aow.i.a() +
                           " maxCanonical=" + max + " bits=" + rk.d(aow.i.a()));

        ij block = new ij();
        field(ij.class, block, "a", new et(-77, 254, -2024));
        field(ij.class, block, "b", aow.i.a((35 << 4) | 14));
        fixture(dir, "block", gx.b, hu.b, block, 0x0B);

        axw full = new axw(null, -22, 19);
        for (int i = 0; i < 256; i++) {
            full.l()[i] = (byte) ((i * 3) % 39);
        }
        section(full, 1, true, new int[] {16, 0, 574, 48});
        section(full, 2, true, java.util.Arrays.copyOf(ids, 40));
        section(full, 5, true, java.util.Arrays.copyOf(ids, 80));
        section(full, 9, true, java.util.Arrays.copyOf(ids, 256));
        section(full, 10, true, java.util.Arrays.copyOf(ids, 257));
        section(full, 14, true, java.util.Arrays.copyOf(ids, 20));
        fy tag = new fy();
        tag.a("x", -351);
        fixture(dir, "full", gx.b, hu.b, chunk(full, true, true, 0xffff, List.of(tag)), 0x20);

        axw partial = new axw(null, 128, -43);
        section(partial, 15, false, ids);
        fixture(dir, "direct", gx.b, hu.b,
                chunk(partial, false, false, 1 << 15, List.of()), 0x20);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ni.c();  // Vanilla registry bootstrap only. No sockets, world IO, or ticking.
        GameProfile profile = new GameProfile(
            UUID.fromString("00112233-4455-3677-8899-aabbccddeeff"), "Codec_340");
        fixture(dir, "login-start", gx.d, hu.a, new mm(profile), 0x00);
        fixture(dir, "login-success", gx.d, hu.b, new mh(profile), 0x02);
        PublicKey keyBytes = new PublicKey() {
            public String getAlgorithm() { return "fixture"; }
            public String getFormat() { return "fixture"; }
            public byte[] getEncoded() { return new byte[] {1, 2, 3, 4}; }
        };
        fixture(dir, "encryption", gx.d, hu.b, new mi("", keyBytes, new byte[] {5, 6, 7, 8}), 0x01);
        fixture(dir, "join", gx.b, hu.b,
                new jh(0x12345678, ams.a(3), true, -1, tz.a(2), 200, amz.a("flat"), true), 0x23);
        jq position = new jq();
        field(jq.class, position, "a", 1.25);
        field(jq.class, position, "b", 255.5);
        field(jq.class, position, "c", -100.125);
        field(jq.class, position, "d", -45.5F);
        field(jq.class, position, "e", 89.25F);
        Class<?> relative = Class.forName("jq$a");
        field(jq.class, position, "f", relative.getMethod("a", int.class).invoke(null, 0x15));
        field(jq.class, position, "g", TELEPORT);
        fixture(dir, "position", gx.b, hu.b, position, 0x2F);
        ky confirm = new ky();
        field(ky.class, confirm, "a", TELEPORT);
        fixture(dir, "confirm", gx.b, hu.a, confirm, 0x00);
        fixture(dir, "keepalive-out", gx.b, hu.b, new jd(KEEPALIVE), 0x1F);
        lj reply = new lj();
        field(lj.class, reply, "a", KEEPALIVE);
        fixture(dir, "keepalive-in", gx.b, hu.a, reply, 0x0B);
        for (int i = 0x0C; i <= 0x0F; i++) {
            fixture(dir, "move-" + i, gx.b, hu.a, movement(i, i != 0x0D), i);
        }
        byte[] plugin = {(byte) 0xff, 0, 0x2a};
        gy pluginOut = buffer();
        pluginOut.writeBytes(plugin);
        fixture(dir, "plugin-out", gx.b, hu.b, new iw("MC|Brand", pluginOut), 0x18);
        pluginOut.release();
        lh pluginIn = new lh();
        gy pluginData = buffer();
        pluginData.a("REGISTER");
        pluginData.writeBytes(plugin);
        pluginIn.a(pluginData);
        pluginData.release();
        fixture(dir, "plugin-in", gx.b, hu.a, pluginIn, 0x09);
        worldFixtures(dir);
        System.out.println("Generated 17 pinned Mojang packet fixtures");
    }
}
