import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

// 1.20.5 through 1.21.1. The registry loader takes raw entry lists.
// Recipes are synchronized as complete named serializers in PLAY.
final class Registry767Mojang {
    // NBT compounds are unordered maps. Preserve every Mojang codec value and
    // NBT type, and sort only compound keys so independent JVM runs agree.
    private static uy ordered(uy tag) {
        if (tag instanceof ub compound) {
            Map<String, uy> fields = new TreeMap<>();
            for (String key : compound.e()) fields.put(key, ordered(compound.c(key)));
            try {
                var ctor = ub.class.getDeclaredConstructor(Map.class);
                ctor.setAccessible(true);
                return ctor.newInstance(fields);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        }
        if (tag instanceof uh list) {
            var copy = new uh();
            for (uy member : list) {
                copy.add(ordered(member));
            }
            return copy;
        }
        return tag;
    }

    private static void writeFrame(ByteArrayOutputStream output, zg<? super abc> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf frame = Unpooled.buffer();
        try {
            abj.d.c().encode(body, packet);
            wq.a(frame, body.readableBytes()); // VarInt.write
            frame.writeBytes(body);
            byte[] bytes = new byte[frame.readableBytes()];
            frame.readBytes(bytes);
            output.writeBytes(bytes);
        } finally {
            body.release();
            frame.release();
        }
    }

    private static byte[] pack(jt<ala> layers, Set<atl> knownPacks) {
        var output = new ByteArrayOutputStream();
        // RegistrySynchronization.packRegistries(RegistryOps<NbtOps>, RegistryAccess, ...)
        kd.a(layers.a().a(up.a), layers.c(ala.b), knownPacks, (key, entries) -> {
            boolean hasData = knownPacks.isEmpty();
            for (var entry : entries) {
                if (entry.b().isPresent() != hasData) {
                    throw new AssertionError("Unexpected NBT presence for " + key.a() + "/" + entry.a());
                }
            }
            if (hasData) {
                entries = entries.stream().map(entry -> new kd.a(entry.a(), entry.b().map(Registry767Mojang::ordered)))
                    .toList();
            }
            writeFrame(output, new abe(key, entries)); // ClientboundRegistryDataPacket
        });
        return output.toByteArray();
    }

    private static void verifyNetworkLoad(byte[] data, byte[] tagData, ka.b builtIns) {
        ByteBuf input = Unpooled.wrappedBuffer(data);
        ByteBuf tagInput = Unpooled.wrappedBuffer(tagData);
        try {
            ByteBuf tagFrame = tagInput.readSlice(wq.a(tagInput));
            var tags = ((zx) abj.d.c().decode(tagFrame)).b();
            if (tags.size() != 13 || tagInput.isReadable() || tagFrame.isReadable()) {
                throw new AssertionError("Incorrect or incomplete Update Tags packet");
            }
            Map<akq<? extends jz<?>>, List<kd.a>> received = new LinkedHashMap<>();
            int entries = 0;
            while (input.isReadable()) {
                ByteBuf frame = input.readSlice(wq.a(input));
                var packet = (abe) abj.d.c().decode(frame);
                if (frame.isReadable() || received.putIfAbsent(packet.b(), packet.e()) != null) {
                    throw new AssertionError("Invalid or duplicate Registry Data packet: " + packet.b().a());
                }
                entries += packet.e().size();
            }
            // Use RegistryDataLoader's network entry point and an empty resource
            // provider. This requires every transmitted entry to carry real data.
            var loaded = akm.a(received, auh.b, builtIns, akm.c);
            if (received.size() != (ab.c() == 766 ? 8 : 11) || loaded.a().count() != received.size() ||
                    entries != (ab.c() == 766 ? 196 : 313)) {
                throw new AssertionError("wrong network registry counts");
            }
            System.out.printf("Mojang network loader accepted %d registries, %d entries%n", received.size(), entries);
        } finally {
            input.release();
            tagInput.release();
        }
    }

    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]);
        ab.a(); // SharedConstants.tryDetectVersion
        if ((ab.c() != 766 && ab.c() != 767) || !ab.b().c().equals(args[1]))
            throw new IllegalArgumentException("Unexpected server version");
        akt.a(); // Bootstrap.bootStrap
        var pack = new alo.d(ats.c(), ddr.c, false, false); // WorldLoader.PackConfig, built-in vanilla packs
        try (var resources = pack.a().getSecond()) {
            // Follow WorldLoader's static tag and WORLDGEN setup. Networked
            // registries all live in WORLDGEN, including dimension_type.
            var layers = ala.a();
            var builtIns = layers.a(ala.a);
            var worldgen = akm.a(resources, builtIns, akm.a);
            layers = layers.a(ala.b, worldgen);
            var dims = akm.a(resources, layers.a(ala.c), akm.b);
            layers = layers.a(ala.c, dims);
            // Reload with the standard all-commands selection and bind the item tags
            // before serializing ingredient alternatives.
            var game = alc.a(resources, layers, ddr.c.b(), eu.a.class.getEnumConstants()[2], 2,
                             Runnable::run, Runnable::run).join();
            game.g();
            var entries = game.c().b().stream().sorted(Comparator.comparing(value -> value.a().toString())).toList();
            var keys = entries.stream().map(value -> value.a().toString()).toList();
            var recipes = new agc(entries);
            var buf = Unpooled.buffer();
            try {
                var packets = agh.b.a(wk.a(layers.a())).c();
                packets.encode(buf, recipes);
                byte[] bytes = new byte[buf.readableBytes()];
                buf.getBytes(buf.readerIndex(), bytes);
                var decoded = ((agc) packets.decode(buf)).b();
                if (keys.size() != (ab.c() == 766 ? 1175 : 1290) || buf.isReadable() ||
                        !keys.equals(decoded.stream().map(value -> value.a().toString()).toList())) {
                    throw new AssertionError("incomplete or reordered recipe registry");
                }
                Files.write(output.resolve("recipes.bin"), bytes);
                Files.writeString(output.resolve("recipes.txt"), String.join("\n", keys) + "\n");
                System.out.printf("Mojang recipe round trip accepted %d keys%n", keys.size());
            } finally {
                buf.release();
            }
            byte[] full = pack(layers, Set.of());
            byte[] known = pack(layers, Set.of(new atl("minecraft", "core", args[1])));
            var tagStream = new ByteArrayOutputStream();
            writeFrame(tagStream, new zx(awx.a(layers))); // TagNetworkSerialization + ClientboundUpdateTagsPacket
            byte[] tags = tagStream.toByteArray();
            verifyNetworkLoad(full, tags, builtIns);
            Files.write(output.resolve("full.bin"), full);
            Files.write(output.resolve("known.bin"), known);
            Files.write(output.resolve("tags.bin"), tags);
        }
    }
}
