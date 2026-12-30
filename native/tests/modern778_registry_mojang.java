import com.google.gson.GsonBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntList;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization.PackedRegistryEntry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTagVisitor;
import net.minecraft.nbt.Tag;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.network.config.JoinWorldTask;
import net.minecraft.server.network.config.SynchronizeRegistriesTask;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.tags.TagNetworkSerialization.NetworkPayload;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.dimension.DimensionType;

final class Modern778RegistryMojang extends Varint21LengthFieldPrepender {
    private static final java.io.PrintStream OUTPUT = System.out;  // before stock logging redirects System.out
    record Loaded(CloseableResourceManager resources, LayeredRegistryAccess<RegistryLayer> layers,
                  WorldDataConfiguration config) implements AutoCloseable {
        public void close() {
            resources.close();
        }
    }

    // The stock encoder walks the backing map directly. Supply an ordered map only for the stable fixtures.
    private static final Constructor<CompoundTag> COMPOUND_TAG = compoundConstructor();

    private static Constructor<CompoundTag> compoundConstructor() {
        try {
            var constructor = CompoundTag.class.getDeclaredConstructor(Map.class);
            constructor.setAccessible(true);
            return constructor;
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private static Tag sortedNbt(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            Map<String, Tag> keys = new TreeMap<>();
            compound.forEach((key, value) -> keys.put(key, sortedNbt(value)));
            try {
                return COMPOUND_TAG.newInstance(keys);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        }
        if (tag instanceof ListTag list) {
            var sorted = new ListTag();
            list.forEach(value -> sorted.add(sortedNbt(value)));
            return sorted;
        }
        return tag;
    }

    private static ClientboundRegistryDataPacket sortedRegistryNbt(ClientboundRegistryDataPacket packet) {
        var entries = packet.entries().stream().map(entry -> new PackedRegistryEntry(entry.id(),
                entry.data().map(Modern778RegistryMojang::sortedNbt))).toList();
        var sorted = new ClientboundRegistryDataPacket(packet.registry(), entries);
        require(sorted.equals(packet), "Sorting NBT keys changed the packet contents");
        return sorted;
    }

    record Entry(String identifier, String snbtSha256) {}
    record PackedRegistry(String identifier, List<Entry> entries) {}
    record Pack(String namespace, String id, String version) {}
    record Dimension(int id, int minY, int height, int logicalHeight, boolean skyLight, boolean ceiling) {}
    record StaticIds(Map<String, Dimension> dimensionTypes, Map<String, Integer> blockStates,
                     Map<String, Integer> biomes) {}
    record Manifest(String version, int protocol, List<String> enabledFeatures, List<Pack> knownPacks,
                    int registryEntries, int fullNbtEntries, int matchingCoreNbtEntries,
                    int tagRegistries, int tags, StaticIds ids, List<PackedRegistry> registries) {}

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void bootstrap() {
        bootstrap(778);
    }

    static void bootstrap(int protocol) {
        SharedConstants.tryDetectVersion();
        require(protocol >= 775 && protocol <= 778 && SharedConstants.getProtocolVersion() == protocol,
                "Unexpected stock registry protocol, expected " + protocol);
        Bootstrap.bootStrap();
    }

    // 26.3 renamed the world-generation lookup and introduced record accessors
    // for tag packets. Use the same stock registry generator for all four JARs.
    private static HolderLookup.Provider worldRegistries(WorldLoader.DataLoadContext context) {
        String name = SharedConstants.getProtocolVersion() < 777 ? "datapackWorldgen" : "datapackWorldRegistries";
        try {
            return (HolderLookup.Provider) context.getClass().getMethod(name).invoke(context);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    static <K,V> Map<K,V> tagMap(Object input) {
        try {
            var field = input.getClass().getDeclaredField("tags");
            field.setAccessible(true);
            return (Map<K,V>)field.get(input);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static Map<ResourceKey<? extends Registry<?>>, NetworkPayload> tags(ClientboundUpdateTagsPacket packet) {
        return tagMap(packet);
    }

    static Map<Identifier, IntList> members(NetworkPayload payload) {
        return tagMap(payload);
    }

    private static NetworkPayload orderedPayload(Map<Identifier, IntList> contents) {
        try {
            var ctor = NetworkPayload.class.getDeclaredConstructor(Map.class);
            ctor.setAccessible(true);
            return ctor.newInstance(contents);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean sameTags(ClientboundUpdateTagsPacket left, Packet<?> right) {
        if (!(right instanceof ClientboundUpdateTagsPacket other)) return false;
        var lhs = tags(left);
        var rhs = tags(other);
        return lhs.keySet().equals(rhs.keySet()) && lhs.entrySet().stream().allMatch(
                entry -> members(entry.getValue()).equals(members(rhs.get(entry.getKey()))));
    }

    static Loaded loadVanilla() {
        var defaults = new DedicatedServerProperties(new Properties());
        var config = new WorldDataConfiguration(defaults.initialDataPackConfiguration, FeatureFlags.DEFAULT_FLAGS);
        var packs = new WorldLoader.PackConfig(ServerPacksSource.createVanillaTrustedRepository(), config, false, true);
        var init = new WorldLoader.InitConfig(packs, Commands.CommandSelection.DEDICATED, defaults.functionPermissions);
        return WorldLoader.load(init, context -> {
            var dimensions = defaults.createDimensions(worldRegistries(context))
                    .bake(context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM));
            return new WorldLoader.DataLoadOutput<>(context.dataConfiguration(), dimensions.dimensionsRegistryAccess());
        }, (resources, reloaded, layers, dataConfig) -> new Loaded(resources, layers, dataConfig),
                Runnable::run, Runnable::run).join();
    }

    private static <T> int registryId(Registry<T> registry, Holder.Reference<T> entry) {
        int id = registry.asHolderIdMap().getId(entry);
        require(id >= 0 && registry.get(id).orElseThrow() == entry, "Unexpected registry ID for " + entry.key());
        return id;
    }

    private static StaticIds staticIds(RegistryAccess access) {
        Map<String, Dimension> dimensions = new LinkedHashMap<>();
        var dimensionTypes = access.lookupOrThrow(Registries.DIMENSION_TYPE);
        dimensionTypes.listElements().forEach(entry -> {
            var value = entry.value();
            int id = registryId(dimensionTypes, entry);
            ByteBuf wire = Unpooled.buffer();
            try {
                DimensionType.STREAM_CODEC.encode(new RegistryFriendlyByteBuf(wire, access), entry);
                require(VarInt.read(wire) == id && !wire.isReadable(), "Dimension type wire ID differs");
            } finally {
                wire.release();
            }
            dimensions.put(entry.key().identifier().toString(), new Dimension(id, value.minY(), value.height(),
                    value.logicalHeight(), value.hasSkyLight(), value.hasCeiling()));
        });
        Map<String, Integer> blocks = new LinkedHashMap<>();
        for (var block : List.of(Blocks.AIR, Blocks.CAVE_AIR, Blocks.VOID_AIR, Blocks.BEDROCK,
                Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.SHORT_GRASS)) {
            var name = BuiltInRegistries.BLOCK.getKey(block).toString();
            // Include both grass-block states. The other selected blocks have one state each.
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var key = state.hasProperty(BlockStateProperties.SNOWY)
                        ? name + "[snowy=" + state.getValue(BlockStateProperties.SNOWY) + "]" : name;
                int id = Block.BLOCK_STATE_REGISTRY.getId(state);
                require(id >= 0 && Block.stateById(id) == state, "Unexpected block state ID for " + key);
                blocks.put(key, id);
            }
        }
        var biomes = access.lookupOrThrow(Registries.BIOME);
        return new StaticIds(dimensions, blocks, Map.of(Biomes.PLAINS.identifier().toString(),
                registryId(biomes, biomes.getOrThrow(Biomes.PLAINS))));
    }

    private <T extends PacketListener> void frame(StringBuilder transcript, String label, ProtocolInfo<T> protocol,
                                                   Packet<? super T> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf framed = Unpooled.buffer();
        try {
            protocol.codec().encode(body, packet);
            encode(null, body, framed);
            transcript.append(label).append(' ').append(ByteBufUtil.hexDump(framed)).append('\n');
        } finally {
            framed.release();
            body.release();
        }
    }

    @SuppressWarnings("unchecked")
    private void clientbound(StringBuilder transcript, String label, Packet<?> packet) {
        // Only stock CONFIGURATION packets from the tasks below enter this method.
        frame(transcript, "S>C " + label, ConfigurationProtocols.CLIENTBOUND,
                (Packet<? super ClientConfigurationPacketListener>) packet);
    }

    private void transcript(Path outputDir, String mode, ClientboundUpdateEnabledFeaturesPacket features,
                            ClientboundSelectKnownPacks offer, List<KnownPack> answer,
                            List<Packet<?>> registries, ClientboundUpdateTagsPacket stockTags,
                            ClientboundUpdateTagsPacket sortedTags, Packet<?> finish) throws Exception {
        var output = new StringBuilder();
        clientbound(output, "feature_flags", features);
        clientbound(output, "known_packs", offer);
        frame(output, "C>S known_packs", ConfigurationProtocols.SERVERBOUND, new ServerboundSelectKnownPacks(answer));
        var sorted = new StringBuilder(output);
        for (var packet : registries) {
            var data = (ClientboundRegistryDataPacket) packet;
            String label = "registry_data/" + data.registry().identifier();
            clientbound(output, label, data);
            clientbound(sorted, label, sortedRegistryNbt(data));
        }
        clientbound(output, "update_tags", stockTags);
        clientbound(sorted, "update_tags", sortedTags);
        var suffix = new StringBuilder();
        clientbound(suffix, "finish", finish);
        frame(suffix, "C>S finish", ConfigurationProtocols.SERVERBOUND, ServerboundFinishConfigurationPacket.INSTANCE);
        write(outputDir.resolve(mode + ".hex"), output.append(suffix));
        write(outputDir.resolve(mode + "-sorted.hex"), sorted.append(suffix));
    }

    static void write(Path path, CharSequence text) throws Exception {
        if (Path.of("-").equals(path.getParent())) {
            // A source-file launcher can supply verified bytes over stdout
            // even on hosts which restrict writes by external Java runtimes.
            var encoded = java.util.Base64.getEncoder().encodeToString(text.toString().getBytes(StandardCharsets.UTF_8));
            OUTPUT.println("ASTRIUM_FILE " + path.getFileName() + " " + encoded);
        } else {
            Files.writeString(path, text, StandardCharsets.UTF_8);
        }
    }

    private static void json(Path path, Object value) throws Exception {
        var gson = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
        write(path, gson.toJson(value) + '\n');
    }

    void generate(Path output, Loaded loaded) throws Exception {
        var offered = loaded.resources().listPacks().flatMap(pack -> pack.location().knownPackInfo().stream()).toList();
        require(offered.equals(List.of(BuiltInPackSource.CORE_PACK_INFO)), "Expected only the Mojang core pack");
        var featureNames = FeatureFlags.REGISTRY.toNames(loaded.config().enabledFeatures());
        var features = new ClientboundUpdateEnabledFeaturesPacket(featureNames);
        var start = new ArrayList<Packet<?>>();
        var syncTask = new SynchronizeRegistriesTask(offered, loaded.layers());
        syncTask.start(start::add);
        require(start.size() == 1, "Expected only the known-packs offer");
        var offer = (ClientboundSelectKnownPacks) start.getFirst();

        var full = new ArrayList<Packet<?>>();
        var core = new ArrayList<Packet<?>>();
        var mismatch = new ArrayList<Packet<?>>();
        syncTask.handleResponse(List.of(), full::add);
        syncTask.handleResponse(offered, core::add);
        syncTask.handleResponse(List.of(new KnownPack("minecraft", "core", "different-version")), mismatch::add);
        require(full.size() == core.size() && full.size() > 1, "Synchronization output differs in shape");
        int tagIndex = full.size() - 1;
        require(full.size() == mismatch.size() && full.subList(0, tagIndex).equals(mismatch.subList(0, tagIndex))
                && sameTags((ClientboundUpdateTagsPacket) full.getLast(), mismatch.getLast()),
                "A mismatched offer must produce the full-NBT response");
        var finish = new ArrayList<Packet<?>>();
        new JoinWorldTask().start(finish::add);
        require(finish.size() == 1, "Expected only Finish Configuration");

        var access = loaded.layers().compositeAccess();
        var registryManifest = new ArrayList<PackedRegistry>();
        var digest = MessageDigest.getInstance("SHA-256");
        int totalEntries = 0;
        for (int index = 0; index < full.size() - 1; ++index) {
            var fullRegistry = (ClientboundRegistryDataPacket) full.get(index);
            var coreRegistry = (ClientboundRegistryDataPacket) core.get(index);
            require(fullRegistry.registry().equals(coreRegistry.registry()), "Registry packet order differs");
            registryManifest.add(registryManifest(access, fullRegistry, coreRegistry, digest));
            totalEntries += fullRegistry.entries().size();
        }
        var tagsPacket = (ClientboundUpdateTagsPacket) full.getLast();
        require(sameTags(tagsPacket, core.getLast()), "Known packs changed tags");
        Map<String, Map<String, List<Integer>>> tags = new TreeMap<>();
        Map<ResourceKey<? extends Registry<?>>, NetworkPayload> ordered = new LinkedHashMap<>();
        tags(tagsPacket).entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().identifier().toString()))
                .forEach(entry -> {
                    Map<Identifier, IntList> members = new TreeMap<>(Comparator.comparing(Identifier::toString));
                    members.putAll(members(entry.getValue()));
                    ordered.put(entry.getKey(), orderedPayload(members));
                    Map<String, List<Integer>> names = new TreeMap<>();
                    members.forEach((tag, ids) -> names.put(tag.toString(), List.copyOf(ids)));
                    tags.put(entry.getKey().identifier().toString(), names);
                });
        var sortedTags = new ClientboundUpdateTagsPacket(ordered);
        require(sameTags(tagsPacket, sortedTags), "Sorting tag map keys changed the packet contents");
        transcript(output, "full-nbt", features, offer, List.of(), full.subList(0, full.size() - 1),
                tagsPacket, sortedTags, finish.getFirst());
        transcript(output, "matching-core", features, offer, offered, core.subList(0, core.size() - 1),
                tagsPacket, sortedTags, finish.getFirst());
        json(output.resolve("tags.json"), tags);
        json(output.resolve("manifest.json"), new Manifest(SharedConstants.getCurrentVersion().name(),
                SharedConstants.getProtocolVersion(),
                featureNames.stream().map(Identifier::toString).sorted().toList(),
                offered.stream().map(pack -> new Pack(pack.namespace(), pack.id(), pack.version())).toList(),
                totalEntries, totalEntries, 0, tags.size(), tags.values().stream().mapToInt(Map::size).sum(),
                staticIds(access), registryManifest));
    }

    private static PackedRegistry registryManifest(RegistryAccess access, ClientboundRegistryDataPacket full,
                                                   ClientboundRegistryDataPacket core, MessageDigest digest) {
        var registry = access.lookupOrThrow(full.registry());
        require(full.entries().size() == core.entries().size(), "Registry entry count differs");
        var entries = new ArrayList<Entry>();
        for (int id = 0; id < full.entries().size(); ++id) {
            var entry = full.entries().get(id);
            var knownEntry = core.entries().get(id);
            require(entry.id().equals(knownEntry.id()) && knownEntry.data().isEmpty(), "Expected matching ID only");
            require(registry.get(id).orElseThrow().key().identifier().equals(entry.id()), "Stock registry ID differs");
            var visitor = new StringTagVisitor();
            entry.data().orElseThrow().accept(visitor);
            String snbt = visitor.build();
            entries.add(new Entry(entry.id().toString(), HexFormat.of().formatHex(
                    digest.digest(snbt.getBytes(StandardCharsets.UTF_8)))));
        }
        return new PackedRegistry(full.registry().identifier().toString(), entries);
    }

    public static void main(String[] args) throws Exception {
        bootstrap();
        try (var loaded = loadVanilla()) {
            new Modern778RegistryMojang().generate(Path.of(args[0]), loaded);
        }
    }
}
