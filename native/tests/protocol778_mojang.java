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

import java.util.Properties;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRecipeBookAddPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.RegistryDataLoader.NetworkedRegistryData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.tags.TagLoader;
import net.minecraft.tags.TagNetworkSerialization.NetworkPayload;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

// Decode actual 26.x sessions using vanilla's protocol objects and
// network registry loader, including its local core pack fallback.
final class Protocol778Mojang {
    private static final PrintStream OUTPUT = System.out;
    private final int protocol = SharedConstants.getProtocolVersion();
    private int reordered;
    private final boolean blockBiomes = protocol == 778;
    private RegistryAccess registries;
    private PalettedContainerFactory palettes;
    private int sections;
    private int frames, sessions, chunks, joins, full, known, recipeBooks, inventories, semantic, movements;

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    // The outer packet decoder leaves section palettes opaque. Read them
    // through the actual client container format and verify every cell.
    private void checkTerrain(ClientboundLevelChunkWithLightPacket chunk) throws ReflectiveOperationException {
        String method = protocol < 777 ? "getChunkData" : "chunkData";
        var sectionsData = (ClientboundLevelChunkPacketData) chunk.getClass().getMethod(method).invoke(chunk);
        var data = sectionsData.getReadBuffer();
        try {
            int height = StockTerrain.height(chunks);
            for (int index = 0; index < height; ++index) {
                var section = new LevelChunkSection(palettes);
                int begin = data.readerIndex();
                int blocks = data.getUnsignedShort(begin);
                int fluid = data.getUnsignedShort(begin + 2);
                section.read(data);
                var biomes = section.getBiomes();
                int occupied = 0, wet = 0;
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    var state = section.getBlockState(x, y, z);
                    if (!state.isAir()) occupied++;
                    if (!state.getFluidState().isEmpty()) wet++;
                    if (blockBiomes) {
                        check(biomes.get(x, y, z).equals(biomes.get(x & ~3, y & ~3, z & ~3)),
                              "inconsistent 774 quart biome projection");
                    } else if (((x | y | z) & 3) == 0) {
                        check(biomes.get(x >> 2, y >> 2, z >> 2).isBound(), "unbound quart biome");
                    }
                }
                check(occupied == blocks && wet == fluid && section.hasOnlyAir() == (blocks == 0) &&
                      section.hasFluid() == (wet != 0), "inconsistent nonempty or fluid count");
                sections++;
            }
            check(!data.isReadable(), "trailing overworld terrain");
        } finally {
            data.release();
        }
    }

    private static Map<Integer, List<Long>> heights(ByteBuf data) {
        data.skipBytes(8); // chunk x,z were checked by the caller
        int size = VarInt.read(data);
        check(size >= 0 && size < 16, "invalid height-map count");
        Map<Integer, List<Long>> result = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            int type = VarInt.read(data);
            int length = VarInt.read(data);
            check(length >= 0 && length < 1024, "invalid height-map size");
            var array = new ArrayList<Long>();
            for (int j = 0; j < length; j++) array.add(data.readLong());
            check(result.putIfAbsent(type, array) == null, "duplicate height-map key");
        }
        return result;
    }

    private static void compareChunks(ByteBuf wire, ByteBuf encoded) {
        check(VarInt.read(wire) == VarInt.read(encoded), "changed chunk id");
        check(wire.getLong(wire.readerIndex()) == encoded.getLong(encoded.readerIndex()), "changed chunk position");
        check(heights(wire).equals(heights(encoded)), "changed height-map data");
        int sections = VarInt.read(wire);
        check(sections >= 0 && sections == VarInt.read(encoded) &&
                ByteBufUtil.equals(wire.readSlice(sections), encoded.readSlice(sections)), "changed chunk sections");
        int entities = VarInt.read(wire);
        check(entities >= 0 && entities <= 65536 && entities == VarInt.read(encoded), "changed block entity count");
        for (int i = 0; i < entities; i++) {
            check(wire.readByte() == encoded.readByte() && wire.readShort() == encoded.readShort() &&
                    VarInt.read(wire) == VarInt.read(encoded), "changed block entity position or type");
            // FriendlyByteBuf.readNbt compares compound keys regardless of order.
            check(Objects.equals(FriendlyByteBuf.readNbt(wire), FriendlyByteBuf.readNbt(encoded)), "changed block entity NBT");
        }
        check(ByteBufUtil.equals(wire, encoded), "changed chunk light");
    }

    private static Map<String, Set<Integer>> recipeProperties(ByteBuf buf, int packetId) {
        check(VarInt.read(buf) == packetId, "wrong recipe update id");
        Map<String, Set<Integer>> result = new LinkedHashMap<>();
        int size = VarInt.read(buf);
        check(size > 0 && size <= 128, "wrong recipe property table size");
        for (int i = 0; i < size; i++) {
            int length = VarInt.read(buf);
            check(length > 0 && length <= 512, "invalid recipe key length");
            String key = ByteBufUtil.hexDump(buf.readSlice(length));
            int count = VarInt.read(buf);
            check(count >= 0 && count < BuiltInRegistries.ITEM.size(), "invalid recipe property set size");
            Set<Integer> ids = new HashSet<>();
            for (int j = 0; j < count; j++) {
                int id = VarInt.read(buf);
                check(id > 0 && id < BuiltInRegistries.ITEM.size() && ids.add(id), "duplicate or unknown recipe item");
            }
            check(result.putIfAbsent(key, ids) == null, "duplicate recipe property");
        }
        return result;
    }

    private static String rawKey(ByteBuf data) {
        int size = VarInt.read(data);
        check(size >= 0 && size < 131072, "invalid identifier length");
        return ByteBufUtil.hexDump(data.readSlice(size));
    }

    private record AdvancementState(String definitions, Set<String> removed,
                                    Map<String, Map<String, String>> progress, boolean show) {}

    private AdvancementState advancementState(ByteBuf data, int packetId) {
        check(VarInt.read(data) == packetId, "wrong advancement id");
        data.skipBytes(1); // reset flag, included in the exact prefix comparison
        int added = VarInt.read(data);
        check(added >= 0 && added <= 8192, "invalid added advancements");
        var decorated = new RegistryFriendlyByteBuf(data, registries);
        for (int i = 0; i < added; i++) {
            AdvancementHolder.STREAM_CODEC.decode(decorated);
            // 26.3+ PositionedAdvancement stores x,y after the holder.
            if (protocol >= 777) decorated.skipBytes(8);
        }
        String definitions = ByteBufUtil.hexDump(data, 0, data.readerIndex());
        int size = VarInt.read(data);
        check(size >= 0 && size <= 8192, "invalid removed advancements");
        Set<String> removed = new HashSet<>();
        for (int i = 0; i < size; i++) check(removed.add(rawKey(data)), "duplicate removed advancement");
        size = VarInt.read(data);
        check(size >= 0 && size <= 8192, "invalid progress count");
        Map<String, Map<String, String>> progress = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            String name = rawKey(data);
            int count = VarInt.read(data);
            check(count >= 0 && count <= 8192, "invalid criteria count");
            Map<String, String> criteria = new LinkedHashMap<>();
            for (int j = 0; j < count; j++) {
                String criterion = rawKey(data);
                String date = data.readBoolean() ? ByteBufUtil.hexDump(data.readSlice(8)) : "";
                check(criteria.putIfAbsent(criterion, date) == null, "duplicate criterion");
            }
            check(progress.putIfAbsent(name, criteria) == null, "duplicate progress");
        }
        boolean show = data.readBoolean();
        check(!data.isReadable(), "trailing advancement data");
        return new AdvancementState(definitions, removed, progress, show);
    }

    private static Object tagField(Object source) {
        // Prior to 26.3 the tag members were only accessible to the codec.
        try {
            var field = source.getClass().getDeclaredField("tags");
            field.setAccessible(true);
            return field.get(source);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<ResourceKey<? extends Registry<?>>, NetworkPayload> tags(ClientboundUpdateTagsPacket packet) {
        return (Map<ResourceKey<? extends Registry<?>>, NetworkPayload>)tagField(packet);
    }

    private static void compareTags(ClientboundUpdateTagsPacket first, ClientboundUpdateTagsPacket second) {
        var left = tags(first);
        var right = tags(second);
        check(left.keySet().equals(right.keySet()), "different tag registry keys");
        left.forEach((key, payload) -> check(tagField(payload).equals(tagField(right.get(key))),
                                            "different tag entries: " + key));
    }

    private <T extends PacketListener> Packet<?> roundTrip(ProtocolInfo<T> protocol, int id, byte[] body,
                                                            int phase, boolean client) throws Exception {
        var wire = Unpooled.buffer();
        var encoded = Unpooled.buffer();
        try {
            VarInt.write(wire, id);
            wire.writeBytes(body);
            var codec = protocol.codec();
            var packet = codec.decode(wire);
            check(!wire.isReadable(), "extra stock payload bytes=" + wire.readableBytes());
            if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) checkTerrain(chunk);
            wire.readerIndex(0);
            codec.encode(encoded, packet);
            if (!ByteBufUtil.equals(wire, encoded)) {
                // Both versions may reorder map entries. Decode the encoded
                // packet in full, then compare the complete map values.
                var again = codec.decode(encoded);
                check(!encoded.isReadable(), "trailing re-encoded bytes");
                encoded.readerIndex(0);
                if (phase == 3 && client && StockBoxLiterals.matches(this.protocol, id, wire, encoded)) {
                    reordered++;
                } else if (phase == 3 && !client && StockClick.matches(this.protocol, id)) {
                    StockClick.compare(wire, encoded, this.protocol);
                    reordered++;
                } else if (packet instanceof ClientboundLevelChunkWithLightPacket) {
                    compareChunks(wire, encoded);
                } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket) {
                    check(VarInt.read(wire) == id && VarInt.read(encoded) == id &&
                          wire.readLong() == encoded.readLong() && VarInt.read(wire) == VarInt.read(encoded) &&
                          Objects.equals(FriendlyByteBuf.readNbt(wire), FriendlyByteBuf.readNbt(encoded)) &&
                          !wire.isReadable() && !encoded.isReadable(), "changed block entity update");
                } else if (packet instanceof ClientboundUpdateRecipesPacket) {
                    check(recipeProperties(wire, id).equals(recipeProperties(encoded, id)), "changed recipe properties");
                    check(ByteBufUtil.equals(wire, encoded), "changed stonecutter recipes");
                } else if (packet instanceof ClientboundUpdateAdvancementsPacket) {
                    check(advancementState(wire, id).equals(advancementState(encoded, id)), "changed advancement data");
                } else if (packet instanceof ClientboundUpdateTagsPacket tags && again instanceof ClientboundUpdateTagsPacket other) {
                    compareTags(tags, other);
                } else {
                    // Login stores dimensions in a Set and Set Time uses a Map
                    // keyed by clock. Require equality of every decoded field.
                    // Mojang also collapses a compound containing only "text"
                    // into a StringTag. Record equality covers the decoded
                    // component and overlay flag as well as the login fields.
                    check((packet instanceof ClientboundRegistryDataPacket ||
                           packet instanceof ClientboundLoginPacket || packet instanceof ClientboundSystemChatPacket ||
                           packet instanceof ClientboundSetTimePacket)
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

    private RegistryAccess configure(List<ClientboundRegistryDataPacket> registry, ClientboundUpdateTagsPacket tags,
                                     RegistryAccess.Frozen builtins, ResourceProvider resources) {
        int expectedRegistries = new int[]{28, 29, 32, 34}[protocol - 775];
        int expectedEntries = new int[]{382, 397, 432, 601}[protocol - 775];
        check(registry.size() == expectedRegistries && tags != null && tags(tags).size() == (blockBiomes ? 16 : 15),
              "missing CONFIG registries or tags");
        Map<ResourceKey<? extends Registry<?>>, NetworkedRegistryData> input = new LinkedHashMap<>();
        int withData = 0, entries = 0;
        for (var packet : registry) {
            for (var entry : packet.entries()) {
                if (entry.data().isPresent()) withData++;
            }
            entries += packet.entries().size();
            var data = new NetworkedRegistryData(packet.entries(), tags(tags).getOrDefault(packet.registry(), NetworkPayload.EMPTY));
            check(input.putIfAbsent(packet.registry(), data) == null, "duplicate dynamic registry");
        }
        check(entries == expectedEntries && (withData == entries || withData == 0), "partial registry data");
        if (withData == 0) known++; else full++;
        var loaded = RegistryDataLoader.load(input, withData == 0 ? resources : ResourceProvider.EMPTY,
                builtins.listRegistries().toList(), RegistryDataLoader.SYNCHRONIZED_REGISTRIES, Runnable::run).join();
        check(loaded.registries().count() == expectedRegistries, "network registry load failed");
        var access = new RegistryAccess.ImmutableRegistryAccess(Stream.concat(builtins.registries(), loaded.registries()));
        // 26.4 binds built-in item defaults only after the matching dynamic
        // registries exist. Use the actual network lookups for each replay.
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(access).forEach(binding -> binding.apply());
        return access;
    }

    private void trace(Path path, RegistryAccess.Frozen builtins, ResourceProvider resources) throws Exception {
        var entries = new ArrayList<ClientboundRegistryDataPacket>();
        ClientboundUpdateTagsPacket tags = null;
        ProtocolInfo<ClientGamePacketListener> clientbound = null;
        ProtocolInfo<ServerGamePacketListener> serverbound = null;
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
                            roundTrip(HandshakeProtocols.SERVERBOUND, id, body, phase, false);
                            phase++;
                        }
                        case 1 -> {
                            if (client) roundTrip(LoginProtocols.CLIENTBOUND, id, body, phase, true);
                            else roundTrip(LoginProtocols.SERVERBOUND, id, body, phase, false);
                            if (!client && id == 3) phase++;
                        }
                        case 2 -> {
                            if (client) {
                                var packet = roundTrip(ConfigurationProtocols.CLIENTBOUND, id, body, phase, true);
                                if (packet instanceof ClientboundRegistryDataPacket registry) entries.add(registry);
                                if (packet instanceof ClientboundUpdateTagsPacket received) {
                                    check(tags == null, "duplicate tag packet");
                                    tags = received;
                                }
                            } else {
                                roundTrip(ConfigurationProtocols.SERVERBOUND, id, body, phase, false);
                                if (id == 3) {
                                    registries = configure(entries, tags, builtins, resources);
                                    palettes = PalettedContainerFactory.create(registries);
                                    var buffers = RegistryFriendlyByteBuf.decorator(registries);
                                    clientbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(buffers);
                                    serverbound = GameProtocols.SERVERBOUND_TEMPLATE.bind(buffers, new GameProtocols.Context() {
                                        public boolean hasInfiniteMaterials() { return true; }
                                        public boolean canUseCommandBlocks() { return false; }
                                    });
                                    phase++;
                                }
                            }
                        }
                        case 3 -> {
                            if (client) {
                                var packet = roundTrip(clientbound, id, body, phase, true);
                                if (packet instanceof ClientboundLoginPacket) joins++;
                                if (packet instanceof ClientboundLevelChunkWithLightPacket) chunks++;
                                if (packet instanceof ClientboundRecipeBookAddPacket) recipeBooks++;
                                if (packet instanceof ClientboundContainerSetContentPacket) inventories++;
                            } else {
                                var packet = roundTrip(serverbound, id, body, phase, false);
                                if (packet instanceof ServerboundMovePlayerPacket move && move.hasPosition()) movements++;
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
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        int protocol = SharedConstants.getProtocolVersion();
        check(Runtime.version().feature() == 25 && protocol >= 775 && protocol <= 778 &&
              SharedConstants.getCurrentVersion().name().equals(args[0]), "unexpected runtime or game version");
        var replay = new Protocol778Mojang();
        var defaults = new DedicatedServerProperties(new Properties());
        var config = new WorldDataConfiguration(defaults.initialDataPackConfiguration, FeatureFlags.DEFAULT_FLAGS);
        var pack = new WorldLoader.PackConfig(ServerPacksSource.createVanillaTrustedRepository(), config, false, true);
        try (var resources = pack.createResourceManager().getSecond()) {
            var layer = RegistryLayer.valueOf(protocol >= 777 ? "WORLD" : "WORLDGEN");
            var builtIns = RegistryLayer.createRegistryAccess().getAccessForLoading(layer);
            TagLoader.loadTagsForExistingRegistries(resources, builtIns).forEach(binding -> binding.apply());
            for (int i = 1; i < args.length; i++) replay.trace(Path.of(args[i]), builtIns, resources);
        }
        check(replay.sessions > 0, "no PLAY evidence");
        OUTPUT.printf("PASS stock %s sessions=%d frames=%d joins=%d chunks=%d full=%d known=%d " +
                      "recipes=%d inventories=%d movements=%d semantic=%d sections=%d reordered=%d%n",
                      args[0], replay.sessions, replay.frames, replay.joins, replay.chunks, replay.full,
                      replay.known, replay.recipeBooks, replay.inventories, replay.movements, replay.semantic,
                      replay.sections, replay.reordered);
    }
}
