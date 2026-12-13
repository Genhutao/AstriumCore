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

// Names are from the official 1.21.11 server's obfuscated classes. The Python
// driver verifies the bundled JAR and uses the original classes and resources.
final class Registry774Mojang {
    // NBT compounds are unordered maps. Preserve every Mojang codec value and
    // NBT type, and sort only compound keys so independent JVM runs agree.
    private static vz ordered(vz tag) {
        if (tag instanceof uz compound) {
            Map<String, vz> fields = new TreeMap<>();
            compound.a((name, value) -> fields.put(name, ordered(value)));
            return new uz(fields);
        }
        if (tag instanceof vf list) {
            var copy = new vf();
            for (vz member : list) {
                copy.add(ordered(member));
            }
            return copy;
        }
        return tag;
    }

    private static void writeFrame(ByteArrayOutputStream output, aay<? super ach> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf frame = Unpooled.buffer();
        try {
            acp.d.c().encode(body, packet);
            xy.a(frame, body.readableBytes()); // VarInt.write
            frame.writeBytes(body);
            byte[] bytes = new byte[frame.readableBytes()];
            frame.readBytes(bytes);
            output.writeBytes(bytes);
        } finally {
            body.release();
            frame.release();
        }
    }

    private static byte[] pack(jk<anc> layers, Set<bag> knownPacks) {
        var output = new ByteArrayOutputStream();
        // RegistrySynchronization.packRegistries(RegistryOps<NbtOps>, RegistryAccess, ...)
        ju.a(layers.a().a(vn.a), layers.c(anc.b), knownPacks, (key, entries) -> {
            boolean hasData = knownPacks.isEmpty();
            for (var entry : entries) {
                if (entry.b().isPresent() != hasData) {
                    throw new AssertionError("Unexpected NBT presence for " + key.a() + "/" + entry.a());
                }
            }
            if (hasData) {
                entries = entries.stream().map(entry -> new ju.a(entry.a(), entry.b().map(Registry774Mojang::ordered)))
                    .toList();
            }
            writeFrame(output, new ack(key, entries)); // ClientboundRegistryDataPacket
        });
        return output.toByteArray();
    }

    private static void verifyNetworkLoad(byte[] data, byte[] tagData, jr.b builtIns) {
        ByteBuf input = Unpooled.wrappedBuffer(data);
        ByteBuf tagInput = Unpooled.wrappedBuffer(tagData);
        try {
            ByteBuf tagFrame = tagInput.readSlice(xy.a(tagInput));
            var tags = ((abt) acp.d.c().decode(tagFrame)).b();
            if (tagInput.isReadable() || tagFrame.isReadable()) {
                throw new AssertionError("Trailing bytes in Update Tags packet");
            }
            Map<amt<? extends jq<?>>, amp.c> received = new LinkedHashMap<>();
            int entries = 0;
            while (input.isReadable()) {
                ByteBuf frame = input.readSlice(xy.a(input));
                var packet = (ack) acp.d.c().decode(frame);
                if (frame.isReadable() || received.putIfAbsent(packet.b(),
                        new amp.c(packet.e(), tags.getOrDefault(packet.b(), beh.a.a))) != null) {
                    throw new AssertionError("Invalid or duplicate Registry Data packet: " + packet.b().a());
                }
                entries += packet.e().size();
            }
            // Use RegistryDataLoader's network entry point and an empty resource
            // provider. This requires every transmitted entry to carry real data.
            var loaded = amp.a(received, bbc.b, builtIns.c().toList(), amp.c);
            if (loaded.a().count() != 23 || received.size() != 23 || entries != 371) {
                throw new AssertionError("Unexpected network registry totals");
            }
            System.out.println("Mojang network loader accepted 23 registries and 371 entries with an empty resource provider");
        } finally {
            input.release();
            tagInput.release();
        }
    }

    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]);
        w.a(); // SharedConstants.tryDetectVersion
        amv.a(); // Bootstrap.bootStrap
        var pack = new anr.d(ban.c(), dxm.d, false, false); // WorldLoader.PackConfig, built-in vanilla packs
        try (var resources = pack.a().getSecond()) {
            // Follow WorldLoader's static tag and WORLDGEN setup. Networked
            // registries all live in WORLDGEN, including dimension_type.
            var layers = anc.a();
            var builtIns = layers.a(anc.a);
            var pendingTags = beg.a(resources, builtIns);
            var worldgen = amp.a(resources, beg.a(builtIns, pendingTags), amp.a);
            layers = layers.a(anc.b, worldgen);
            pendingTags.forEach(binding -> binding.d());

            byte[] full = pack(layers, Set.of());
            byte[] known = pack(layers, Set.of(new bag("minecraft", "core", "1.21.11")));
            var tagStream = new ByteArrayOutputStream();
            writeFrame(tagStream, new abt(beh.a(layers))); // TagNetworkSerialization + ClientboundUpdateTagsPacket
            byte[] tags = tagStream.toByteArray();
            verifyNetworkLoad(full, tags, builtIns);
            Files.write(output.resolve("full.bin"), full);
            Files.write(output.resolve("known.bin"), known);
            Files.write(output.resolve("tags.bin"), tags);
        }
    }
}
