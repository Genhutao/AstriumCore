import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.DataInputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

/** Replay actual TCP legs. Only map ordering may vary after a stock re-encode. */
final class ModernProjectionFrames {
    private static final PrintStream OUTPUT = System.out;
    private int frames, joins, players, chunks, mapOrder;
    private long expectedSeed;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static int length(DataInputStream stream, int first) throws Exception {
        int value = first & 127;
        for (int shift = 7; (first & 128) != 0; shift += 7) {
            check(shift < 21, "invalid frame length prefix");
            first = stream.readUnsignedByte();
            value |= (first & 127) << shift;
            check(first != 0, "noncanonical frame length prefix");
        }
        check(value > 0, "empty wire frame");
        return value;
    }

    private <T extends PacketListener> Packet<?> replay(ProtocolInfo<T> protocol, ByteBuf wire) throws Exception {
        var codec = protocol.codec();
        var encoded = Unpooled.buffer();
        try {
            int start = wire.readerIndex();
            var packet = codec.decode(wire);
            check(!wire.isReadable(), "trailing stock payload for " + packet.type());
            // A packet decoder can use ByteBuf.markReaderIndex internally.
            // Always compare against the complete original packet.
            wire.readerIndex(start);
            codec.encode(encoded, packet);
            if (!ByteBufUtil.equals(wire, encoded)) {
                var again = codec.decode(encoded);
                check(!encoded.isReadable(), "trailing re-encoded bytes");
                if (packet instanceof ClientboundLevelChunkWithLightPacket before) {
                    Modern778NaturalMojang.verifyRoundTrip(before, (ClientboundLevelChunkWithLightPacket) again);
                } else if (packet instanceof ClientboundUpdateTagsPacket before) {
                    // NetworkPayload uses object identity. Compare all registry
                    // keys, tag keys and the ordered integer list for each tag.
                    var actual = ((ClientboundUpdateTagsPacket) again).tags();
                    check(before.tags().keySet().equals(actual.keySet()), "tag registry keys changed");
                    before.tags().forEach((key, payload) ->
                            check(payload.tags().equals(actual.get(key).tags()), "tag entries changed in " + key));
                } else {
                    if (!(packet instanceof ClientboundRegistryDataPacket && packet.equals(again))) {
                        throw new AssertionError("unexplained byte change in " + packet.type() +
                                " input=" + ByteBufUtil.hexDump(wire, 0, Math.min(110, wire.writerIndex())) +
                                " stock=" + ByteBufUtil.hexDump(encoded, 0, Math.min(110, encoded.writerIndex())));
                    }
                }
                mapOrder++;
            }
            frames++;
            return packet;
        } finally {
            encoded.release();
        }
    }

    private void leg(Path path, RegistryAccess access, boolean received, boolean creative) throws Exception {
        var decorator = RegistryFriendlyByteBuf.decorator(access);
        var client = GameProtocols.CLIENTBOUND_TEMPLATE.bind(decorator);
        var server = GameProtocols.SERVERBOUND_TEMPLATE.bind(decorator, new GameProtocols.Context() {
            public boolean hasInfiniteMaterials() { return creative; }
            public boolean canUseCommandBlocks() { return false; }
        });
        int phase = received ? 1 : 0;
        int count = 0;
        try (var in = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            for (int first; (first = in.read()) >= 0;) {
                byte[] bytes = new byte[length(in, first)];
                in.readFully(bytes);
                var wire = Unpooled.wrappedBuffer(bytes);
                int id = bytes[0] & 255;
                try {
                    switch (phase) {
                        case 0 -> {
                            replay(HandshakeProtocols.SERVERBOUND, wire);
                            phase++;
                        }
                        case 1 -> {
                            if (received) replay(LoginProtocols.CLIENTBOUND, wire);
                            else replay(LoginProtocols.SERVERBOUND, wire);
                            if (id == (received ? 2 : 3)) phase++;
                        }
                        case 2 -> {
                            if (received) replay(ConfigurationProtocols.CLIENTBOUND, wire);
                            else replay(ConfigurationProtocols.SERVERBOUND, wire);
                            if (id == 3) phase++;
                        }
                        case 3 -> {
                            var packet = received ? replay(client, wire) : replay(server, wire);
                            if (packet instanceof ClientboundLevelChunkWithLightPacket) chunks++;
                            if (packet instanceof ClientboundAddEntityPacket spawn) {
                                check(spawn.getType() == EntityTypes.PLAYER, "non-player peer");
                                players++;
                            }
                            if (packet instanceof ClientboundLoginPacket join) {
                                var spawn = join.commonPlayerSpawnInfo();
                                check(join.maxPlayers() == 2 && join.chunkRadius() == 2 && !join.onlineMode() &&
                                        !join.enforcesSecureChat() && spawn.dimension().equals(Level.OVERWORLD) &&
                                        !spawn.isFlat() && spawn.seaLevel() == 63 &&
                                        spawn.gameType() == (creative ? GameType.CREATIVE : GameType.SPECTATOR),
                                        "wrong mode or world in PLAY Login");
                                if (SharedConstants.getProtocolVersion() == 777) {
                                    var type = spawn.getClass();
                                    check(!(boolean) type.getMethod("isDebug").invoke(spawn) &&
                                            (long) type.getMethod("seed").invoke(spawn) == expectedSeed,
                                            "wrong 26.3 biome seed or debug flag");
                                }
                                joins++;
                            }
                        }
                        default -> throw new AssertionError("bad phase");
                    }
                    count++;
                } catch (Exception | AssertionError failure) {
                    throw new AssertionError(path.getFileName() + " phase=" + phase + " frame=" + count + " id=" + id,
                            failure);
                } finally {
                    wire.release();
                }
            }
        }
        check(phase == 3, "incomplete trace " + path);
    }

    private void run(String[] args) throws Exception {
        int version = Integer.parseInt(args[0]);
        Path world = Path.of(args[1]);
        Path framesDir = Path.of(args[2]);
        SharedConstants.tryDetectVersion();
        check(Runtime.version().feature() == 25 && SharedConstants.getProtocolVersion() == version &&
                (version == 777 || version == 778), "wrong stock runtime");
        Bootstrap.bootStrap();
        if (version == 777) {
            var settings = NbtIo.readCompressed(world.resolve("data/minecraft/world_gen_settings.dat"),
                    NbtAccounter.create(4 * 1024 * 1024));
            long seed = settings.getCompound("data").orElseThrow().getLong("seed").orElseThrow();
            expectedSeed = (long) Class.forName("net.minecraft.world.level.biome.BiomeManager")
                    .getMethod("obfuscateSeed", long.class).invoke(null, seed);
        }
        try (var vanilla = Modern778NaturalMojang.loadVanilla()) {
            var access = vanilla.registries().compositeAccess();
            for (int i = 3; i < args.length; i += 3) {
                boolean creative = Boolean.parseBoolean(args[i]);
                leg(Path.of(args[i + 1]), access, false, creative);
                leg(Path.of(args[i + 2]), access, true, creative);
            }
            OUTPUT.printf("PASS live protocol=%d frames=%d joins=%d players=%d chunks=%d semantic=%d%n",
                    version, frames, joins, players, chunks, mapOrder);
            var factory = PalettedContainerFactory.create(access);
            check(factory.blockStatesStrategy().entryCount() == 4096 &&
                    factory.biomeStrategy().entryCount() == (version == 777 ? 64 : 4096), "bad section size");
            var total = new Modern778NaturalMojang.Counts();
            var region = world.resolve("dimensions/minecraft/overworld/region");
            for (int z = -7; z <= 7; z++) for (int x = -7; x <= 7; x++) {
                var filename = "chunk.%d.%d.bin".formatted(x, z);
                try {
                    total.add(Modern778NaturalMojang.verifyFrame(framesDir.resolve(filename), region, x, z,
                            access, factory));
                } catch (Exception | AssertionError failure) {
                    throw new AssertionError(filename, failure);
                }
            }
            check(total.frames == 225 && total.chests > 0 && total.spawners > 0 && total.fluids > 0 &&
                    total.mixedBiomeSections > 0 && total.storedSky > 0 && total.omittedSky > 0 &&
                    total.storedBlock > 0 && total.omittedBlock > 0, "insufficient natural-world coverage");
            total.report("PASS terrain protocol=" + version, OUTPUT);
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            new ModernProjectionFrames().run(args);
        } catch (Exception | AssertionError failure) {
            failure.printStackTrace(OUTPUT);
            throw failure;
        }
    }
}
