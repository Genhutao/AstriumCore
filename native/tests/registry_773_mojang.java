import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

// The Python driver selects the pinned server JAR and resolves the stock
// 1.21.2–1.21.8 class names when those differ from 1.21.9–1.21.10.
final class Registry773Mojang {
    // NBT compounds are unordered maps. Preserve every Mojang codec value and
    // NBT type, and sort only compound keys so independent JVM runs agree.
    private static vp ordered(vp tag) {
        if (tag instanceof up compound) {
            Map<String, vp> fields = new TreeMap<>();
            compound.a((name, value) -> fields.put(name, ordered(value)));
            try {
                var ctor = up.class.getDeclaredConstructor(Map.class);
                ctor.setAccessible(true);
                return ctor.newInstance(fields);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        }
        if (tag instanceof uv list) {
            var copy = new uv();
            for (vp member : list) {
                copy.add(ordered(member));
            }
            return copy;
        }
        return tag;
    }

    private static void writeFrame(ByteArrayOutputStream output, aao<? super abx> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf frame = Unpooled.buffer();
        try {
            acf.d.c().encode(body, packet);
            xo.a(frame, body.readableBytes()); // VarInt.write
            frame.writeBytes(body);
            byte[] bytes = new byte[frame.readableBytes()];
            frame.readBytes(bytes);
            output.writeBytes(bytes);
        } finally {
            body.release();
            frame.release();
        }
    }

    private static byte[] pack(jr<ams> layers, Set<azw> knownPacks) {
        var output = new ByteArrayOutputStream();
        // RegistrySynchronization.packRegistries(RegistryOps<NbtOps>, RegistryAccess, ...)
        kb.a(layers.a().a(vd.a), layers.c(ams.b), knownPacks, (key, entries) -> {
            boolean hasData = knownPacks.isEmpty();
            for (var entry : entries) {
                if (entry.b().isPresent() != hasData) {
                    throw new AssertionError("Unexpected NBT presence for " + key.a() + "/" + entry.a());
                }
            }
            if (hasData) {
                entries = entries.stream().map(entry -> new kb.a(entry.a(), entry.b().map(Registry773Mojang::ordered)))
                    .toList();
            }
            writeFrame(output, new aca(key, entries)); // ClientboundRegistryDataPacket
        });
        return output.toByteArray();
    }

    private static void verifyNetworkLoad(byte[] data, byte[] tagData, jy.b builtIns) {
        ByteBuf input = Unpooled.wrappedBuffer(data);
        ByteBuf tagInput = Unpooled.wrappedBuffer(tagData);
        try {
            ByteBuf tagFrame = tagInput.readSlice(xo.a(tagInput));
            var tags = ((abj) acf.d.c().decode(tagFrame)).b();
            if (tagInput.isReadable() || tagFrame.isReadable()) {
                throw new AssertionError("Trailing bytes in Update Tags packet");
            }
            Map<ami<? extends jx<?>>, ame.c> received = new LinkedHashMap<>();
            int entries = 0;
            while (input.isReadable()) {
                ByteBuf frame = input.readSlice(xo.a(input));
                var packet = (aca) acf.d.c().decode(frame);
                if (frame.isReadable() || received.putIfAbsent(packet.b(),
                        new ame.c(packet.e(), tags.getOrDefault(packet.b(), bdl.a.a))) != null) {
                    throw new AssertionError("Invalid or duplicate Registry Data packet: " + packet.b().a());
                }
                entries += packet.e().size();
            }
            // Use RegistryDataLoader's network entry point and an empty resource
            // provider. This requires every transmitted entry to carry real data.
            var loaded = ame.a(received, bas.b, builtIns.c().toList(), ame.c);
            int expected = switch (ac.c()) { case 768, 769 -> 12; case 770 -> 20; default -> 21; };
            int total = switch (ac.c()) {
                case 768 -> 323; case 769 -> 325; case 770 -> 357; case 771 -> 361; default -> 363;
            };
            if (loaded.a().count() != expected || received.size() != expected || entries != total) {
                throw new AssertionError("Unexpected network registry totals");
            }
            System.out.printf("Mojang network loader accepted %d registries, %d entries%n", received.size(), entries);
        } finally {
            input.release();
            tagInput.release();
        }
    }

    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]);
        ac.a(); // SharedConstants.tryDetectVersion
        if (ac.c() < 768 || ac.c() > 773 || !ac.b().c().equals(args[1]))
            throw new IllegalArgumentException("Unexpected server version");
        aml.a(); // Bootstrap.bootStrap
        var pack = new anh.d(bad.c(), dso.d, false, false); // WorldLoader.PackConfig, built-in vanilla packs
        try (var resources = pack.a().getSecond()) {
            // Follow WorldLoader's static tag and WORLDGEN setup. Networked
            // registries all live in WORLDGEN, including dimension_type.
            var layers = ams.a();
            var builtIns = layers.a(ams.a);
            var pendingTags = bdk.a(resources, builtIns);
            var worldgen = ame.a(resources, bdk.a(builtIns, pendingTags), ame.a);
            layers = layers.a(ams.b, worldgen);
            pendingTags.forEach(binding -> binding.d());

            byte[] full = pack(layers, Set.of());
            byte[] known = pack(layers, Set.of(new azw("minecraft", "core", args[1])));
            var tagStream = new ByteArrayOutputStream();
            writeFrame(tagStream, new abj(bdl.a(layers))); // TagNetworkSerialization + ClientboundUpdateTagsPacket
            byte[] tags = tagStream.toByteArray();
            verifyNetworkLoad(full, tags, builtIns);
            Files.write(output.resolve("full.bin"), full);
            Files.write(output.resolve("known.bin"), known);
            Files.write(output.resolve("tags.bin"), tags);
        }
    }
}
