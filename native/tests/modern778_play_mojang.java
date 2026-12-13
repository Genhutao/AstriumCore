import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.tags.TagNetworkSerialization.NetworkPayload;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

final class Modern778PlayMojang extends Varint21LengthFieldPrepender {
    private final StringBuilder fixture = new StringBuilder();

    private <T extends PacketListener> Packet<? super T> record(String name, ProtocolInfo<T> writer,
            ProtocolInfo<T> reader, Packet<? super T> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf frame = Unpooled.buffer();
        ByteBuf reencoded = Unpooled.buffer();
        try {
            writer.codec().encode(body, packet);
            encode(null, body, frame);
            var decoded = reader.codec().decode(body);
            if (body.isReadable() || decoded.type() != packet.type()) {
                throw new AssertionError(name + " did not decode as one complete packet");
            }
            reader.codec().encode(reencoded, decoded);
            body.readerIndex(0);
            if (packet instanceof ClientboundLoginPacket original && decoded instanceof ClientboundLoginPacket login) {
                // The stock decoder uses a hash set. Join level keys have set semantics.
                if (!login.levels().equals(original.levels())) {
                    throw new AssertionError(name + " changed the level key set");
                }
                checkJoinBytesAfterLevels(name, body, reencoded);
            } else if (!ByteBufUtil.equals(body, reencoded)) {
                throw new AssertionError(name + " did not re-encode to the original bytes");
            }
            fixture.append(name).append(' ').append(ByteBufUtil.hexDump(frame)).append('\n');
            return decoded;
        } finally {
            reencoded.release();
            frame.release();
            body.release();
        }
    }

    private static void checkJoinBytesAfterLevels(String name, ByteBuf original, ByteBuf reencoded) {
        if (VarInt.read(original) != VarInt.read(reencoded) || original.readInt() != reencoded.readInt()
                || original.readBoolean() != reencoded.readBoolean()) {
            throw new AssertionError(name + " changed fields before the level keys");
        }
        for (ByteBuf buf : List.of(original, reencoded)) {
            int count = VarInt.read(buf);
            for (int i = 0; i < count; ++i) {
                buf.skipBytes(VarInt.read(buf));
            }
        }
        if (!ByteBufUtil.equals(original, reencoded)) {
            throw new AssertionError(name + " changed fields after the level keys");
        }
    }

    private RegistryAccess verifyRegistryOrder(MultiPackResourceManager resources, Set<KnownPack> packs,
            RegistryAccess server, List<net.minecraft.core.HolderLookup.RegistryLookup<?>> staticLookups,
            java.util.Map<ResourceKey<? extends net.minecraft.core.Registry<?>>, NetworkPayload> tags) {
        var received = new HashMap<ResourceKey<? extends net.minecraft.core.Registry<?>>,
                RegistryDataLoader.NetworkedRegistryData>();
        RegistrySynchronization.packRegistries(server.createSerializationContext(NbtOps.INSTANCE), server,
                packs, (key, entries) -> received.put(key, new RegistryDataLoader.NetworkedRegistryData(
                        entries, tags.getOrDefault(key, NetworkPayload.EMPTY))));
        var key = Registries.DIMENSION_TYPE;
        var ordered = received.get(key).elements();
        if (!packs.isEmpty()) {
            var config = ConfigurationProtocols.CLIENTBOUND;
            record("stock_dimension_order", config, config, new ClientboundRegistryDataPacket(key, ordered));
        }
        var client = RegistryDataLoader.load(received, resources, staticLookups,
                RegistryDataLoader.SYNCHRONIZED_REGISTRIES, Runnable::run).join();
        var serverRegistry = server.lookupOrThrow(key);
        var clientRegistry = client.lookupOrThrow(key);
        if (ordered.size() != serverRegistry.size() || ordered.size() != clientRegistry.size()) {
            throw new AssertionError("dimension registry count");
        }
        for (int i = 0; i < ordered.size(); ++i) {
            var id = ordered.get(i).id();
            var element = ResourceKey.create(key, id);
            if (serverRegistry.getId(serverRegistry.getOrThrow(element).value()) != i
                    || clientRegistry.getId(clientRegistry.getOrThrow(element).value()) != i
                    || ordered.get(i).data().isPresent() != packs.isEmpty()) {
                throw new AssertionError("dimension ordering or payload presence at " + i + " for " + id);
            }
        }
        return client;
    }

    private static CommonPlayerSpawnInfo spawn(LevelStem stem, ResourceKey<Level> level, GameType mode,
            Optional<GameType> previous, Optional<GlobalPos> death, int cooldown) {
        var generator = stem.generator();
        return new CommonPlayerSpawnInfo(stem.type(), level, mode, previous, generator instanceof FlatLevelSource,
                death, cooldown, generator.getSeaLevel());
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        if (SharedConstants.getProtocolVersion() != 778) {
            throw new AssertionError("Expected protocol 778");
        }
        Bootstrap.bootStrap();
        var probe = new Modern778PlayMojang();
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource().fullResources()))) {
            var layers = RegistryLayer.createRegistryAccess();
            var staticAccess = layers.getLayer(RegistryLayer.STATIC);
            var pendingTags = TagLoader.loadTagsForExistingRegistries(resources, staticAccess);
            var staticLookups = TagLoader.buildUpdatedLookups(staticAccess, pendingTags);
            var world = RegistryDataLoader.load(resources, staticLookups,
                    RegistryDataLoader.WORLD_REGISTRIES, Runnable::run).join();
            layers = layers.replaceFrom(RegistryLayer.WORLD, world);
            var serverAccess = layers.compositeAccess();
            var tags = TagNetworkSerialization.serializeTagsToNetwork(layers);
            probe.verifyRegistryOrder(resources, Set.of(), serverAccess, staticLookups, tags);
            var clientAccess = probe.verifyRegistryOrder(resources, Set.of(BuiltInPackSource.CORE_PACK_INFO),
                    serverAccess, staticLookups, tags);

            var clientbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(serverAccess));
            var clientReader = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(clientAccess));
            var serverbound = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(serverAccess),
                    new GameProtocols.Context() {
                        public boolean hasInfiniteMaterials() { return false; }
                        public boolean canUseCommandBlocks() { return false; }
                    });

            var presets = world.lookupOrThrow(Registries.WORLD_PRESET);
            var normal = presets.getOrThrow(WorldPresets.NORMAL).value().createWorldDimensions();
            var levels = new LinkedHashSet<>(List.of(Level.OVERWORLD, Level.NETHER, Level.END));
            if (!normal.levels().equals(levels)) {
                throw new AssertionError("stock normal level keys");
            }
            var normalSpawn = spawn(normal.get(LevelStem.OVERWORLD).orElseThrow(), Level.OVERWORLD,
                    GameType.SURVIVAL, Optional.empty(), Optional.empty(), 0);
            var join = new ClientboundLoginPacket(0x01020304, false, levels, 300, 16, 12, false,
                    true, false, normalSpawn, true, false);
            var decoded = (ClientboundLoginPacket) probe.record("join_normal", clientbound, clientReader, join);
            if (!decoded.commonPlayerSpawnInfo().dimensionType().unwrapKey().equals(normalSpawn.dimensionType().unwrapKey())
                    || !decoded.commonPlayerSpawnInfo().dimension().equals(Level.OVERWORLD)) {
                throw new AssertionError("join resolved the wrong dimension");
            }
            var customLevel = ResourceKey.create(Registries.DIMENSION, Identifier.parse("example:deep/normal"));
            var customSpawn = spawn(normal.get(LevelStem.OVERWORLD).orElseThrow(), customLevel,
                    GameType.SURVIVAL, Optional.empty(), Optional.empty(), 0);
            probe.record("respawn_custom_level", clientbound, clientReader,
                    new ClientboundRespawnPacket(customSpawn, ClientboundRespawnPacket.KEEP_ATTRIBUTE_MODIFIERS));

            var flat = presets.getOrThrow(WorldPresets.FLAT).value().overworld().orElseThrow();
            var death = GlobalPos.of(Level.NETHER, new BlockPos(-123456, -64, 234567));
            var flatSpawn = spawn(flat, Level.OVERWORLD, GameType.SPECTATOR, Optional.of(GameType.CREATIVE),
                    Optional.of(death), 130);
            probe.record("join_flat", clientbound, clientReader, new ClientboundLoginPacket(-2, true,
                    Set.of(Level.OVERWORLD), 20, 8, 5, true, false, true, flatSpawn, false, true));
            probe.record("respawn_flat", clientbound, clientReader,
                    new ClientboundRespawnPacket(flatSpawn, ClientboundRespawnPacket.KEEP_ALL_DATA));
            var netherSpawn = spawn(normal.get(LevelStem.NETHER).orElseThrow(), Level.NETHER, GameType.ADVENTURE,
                    Optional.of(GameType.SURVIVAL), Optional.empty(), 0);
            probe.record("respawn_nether", clientbound, clientReader, new ClientboundRespawnPacket(netherSpawn, (byte) 0));
            var endSpawn = spawn(normal.get(LevelStem.END).orElseThrow(), Level.END, GameType.CREATIVE,
                    Optional.empty(), Optional.empty(), 0);
            probe.record("respawn_end", clientbound, clientReader,
                    new ClientboundRespawnPacket(endSpawn, ClientboundRespawnPacket.KEEP_ENTITY_DATA));

            var absolute = new PositionMoveRotation(new Vec3(12.25, -63.0, -42.5), Vec3.ZERO, 135.5f, -22.25f);
            var relative = new PositionMoveRotation(new Vec3(-0.0, 0.5, -1.75),
                    new Vec3(-0.125, 1.25, 0.0625), -180.0f, 45.5f);
            probe.record("position_absolute", clientbound, clientReader,
                    ClientboundPlayerPositionPacket.of(130, absolute, Set.of()));
            probe.record("position_relative", clientbound, clientReader, ClientboundPlayerPositionPacket.of(1, relative,
                    Set.of(Relative.X, Relative.Z, Relative.Y_ROT, Relative.DELTA_Y, Relative.ROTATE_DELTA)));
            probe.record("rotation_relative_yaw", clientbound, clientReader,
                    new ClientboundPlayerRotationPacket(120.25f, true, -32.5f, false));
            probe.record("rotation_relative_pitch", clientbound, clientReader,
                    new ClientboundPlayerRotationPacket(-0.0f, false, 89.5f, true));
            probe.record("rotation_reply", serverbound, serverbound,
                    new ServerboundMovePlayerPacket.Rot(120.25f, -32.5f, false, false));
            probe.record("rotation_move", serverbound, serverbound,
                    new ServerboundMovePlayerPacket.Rot(-0.0f, 89.5f, true, true));
            probe.record("teleport_ack", serverbound, serverbound, new ServerboundAcceptTeleportationPacket(
                    130, absolute.position().x, absolute.position().y, absolute.position().z,
                    absolute.yRot(), absolute.xRot()));
            probe.record("teleport_ack_signed", serverbound, serverbound,
                    new ServerboundAcceptTeleportationPacket(-1, -0.0, 1.5, -128.5, -0.0f, 17.75f));
        }
        Files.writeString(Path.of(args[0]), probe.fixture);
    }
}
