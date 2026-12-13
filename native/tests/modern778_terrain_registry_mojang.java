import com.mojang.serialization.Codec;
import io.netty.buffer.Unpooled;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Holder;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.network.config.SynchronizeRegistriesTask;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.Strategy;

/** Probes the local stock 26.4 codecs and exports block/biome IDs without starting a server. */
final class Modern778TerrainRegistryMojang {
    private record Loaded(CloseableResourceManager resources, LayeredRegistryAccess<RegistryLayer> layers)
            implements AutoCloseable {
        public void close() {
            resources.close();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    // Match modern778_registry_mojang's trusted-core-only vanilla registry loader.
    private static Loaded loadVanilla() {
        var defaults = new DedicatedServerProperties(new Properties());
        var config = new WorldDataConfiguration(defaults.initialDataPackConfiguration, FeatureFlags.DEFAULT_FLAGS);
        var packs = new WorldLoader.PackConfig(ServerPacksSource.createVanillaTrustedRepository(), config, false, true);
        var init = new WorldLoader.InitConfig(packs, Commands.CommandSelection.DEDICATED, defaults.functionPermissions);
        return WorldLoader.load(init, context -> {
            var dimensions = defaults.createDimensions(context.datapackWorldRegistries())
                    .bake(context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM));
            return new WorldLoader.DataLoadOutput<>(context.dataConfiguration(), dimensions.dimensionsRegistryAccess());
        }, (resources, reloaded, layers, dataConfig) -> new Loaded(resources, layers),
                Runnable::run, Runnable::run).join();
    }

    private static TreeMap<String, String> stringProperties(CompoundTag stateTag) {
        var properties = stateTag.getCompoundOrEmpty("properties");
        var sorted = new TreeMap<String, String>();
        for (String key : properties.keySet()) {
            sorted.put(key, properties.getString(key).orElseThrow());
        }
        return sorted;
    }

    // Reconstruct canonical text from the persistence representation without using the command formatter.
    // Default values omitted by the palette codec are available in the full stock NBT form of the default state.
    private static String fromDiskTag(Tag saved) {
        String rawId = switch (saved) {
            case StringTag name -> name.asString().orElseThrow();
            case CompoundTag compound -> compound.getString("id").orElseThrow();
            default -> throw new AssertionError("Unexpected 26.4 block state tag: " + saved);
        };
        var id = Identifier.parse(rawId);
        var block = BuiltInRegistries.BLOCK.getValue(id);
        require(id.equals(BuiltInRegistries.BLOCK.getKey(block)), "Unknown disk block ID " + rawId);
        var properties = stringProperties(NbtUtils.writeBlockState(block.defaultBlockState()));
        if (saved instanceof CompoundTag compound) {
            var overrides = stringProperties(compound);
            require(properties.keySet().containsAll(overrides.keySet()), "Unknown property in " + saved);
            properties.putAll(overrides);
        }
        var state = new StringBuilder(id.toString());
        if (!properties.isEmpty()) {
            state.append('[');
            properties.forEach((key, value) -> state.append(key).append('=').append(value).append(','));
            state.setCharAt(state.length() - 1, ']');
        }
        return state.toString();
    }

    private static <T> Tag save(Codec<T> codec, T value) {
        return codec.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
    }

    private static <T> T load(Codec<T> codec, Tag encoded) {
        return codec.parse(NbtOps.INSTANCE, encoded).getOrThrow();
    }

    private static void exportBlocks(BufferedWriter table, RegistryAccess registries) throws Exception {
        var map = Block.BLOCK_STATE_REGISTRY;
        int count = map.size();
        require(count > 0 && count <= 65536, "Unexpected block state count " + count);
        table.write("blocks\t" + count + "\n");
        var seen = new HashSet<String>(count);
        var flagsCount = new int[8];
        var diskStrings = 0;
        var diskCompounds = 0;
        var partialCompounds = 0;
        String partialExample = null;
        String defaultExample = null;
        var wire = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            for (int id = 0; id < count; ++id) {
                var state = map.byId(id);
                require(state != null && map.getId(state) == id && Block.stateById(id) == state,
                        "Gap or alias in block-state ID map at " + id);
                var command = BlockStateParser.serialize(state);
                var disk = save(BlockState.CODEC, state);
                require(load(BlockState.CODEC, disk) == state, "Disk round-trip differs for " + command);
                require(command.equals(fromDiskTag(disk)), "Canonical text differs for " + command + ": " + disk);
                require(seen.add(command), "Duplicate block state " + command);
                boolean isDefault = state == state.getBlock().defaultBlockState();
                if (disk instanceof StringTag) {
                    require(isDefault, "Non-default state has compact string");
                    ++diskStrings;
                    if (defaultExample == null && !state.isSingletonState()) {
                        defaultExample = disk + " => " + command;
                    }
                } else {
                    require(!isDefault, "Default state has compound tag");
                    ++diskCompounds;
                    var fullProps = stringProperties(NbtUtils.writeBlockState(state));
                    var savedProps = stringProperties((CompoundTag) disk);
                    if (savedProps.size() < fullProps.size()) {
                        ++partialCompounds;
                        if (partialExample == null) {
                            partialExample = disk + " => " + command;
                        }
                    }
                }
                Block.BLOCK_STATE_REGISTRY_STREAM_CODEC.encode(wire, state);
                require(VarInt.read(wire) == id && !wire.isReadable(), "Wire block-state ID differs at " + id);
                wire.clear();
                var flags = (state.isAir() ? 1 : 0) | (state.getFluidState().isEmpty() ? 0 : 2)
                        | (isDefault ? 4 : 0);
                require((flags & 3) != 3, "Unexpected stock state with both air and fluid flags: " + command);
                ++flagsCount[flags];
                table.write(command + '\t' + flags + '\n');
            }
        } finally {
            wire.release();
        }
        int allDeclaredStates = BuiltInRegistries.BLOCK.stream()
                .mapToInt(block -> block.getStateDefinition().getPossibleStates().size()).sum();
        require(count == allDeclaredStates, "Declared block states differ in number from the ID map");
        System.out.printf("Canonical proof: %d stock states match disk NBT text and wire IDs; "
                        + "%d strings, %d compounds (%d omit default-valued properties); flags: %s%n",
                count, diskStrings, diskCompounds, partialCompounds, java.util.Arrays.toString(flagsCount));
        System.out.printf("Compact disk example: %s%n", defaultExample);
        if (partialExample != null) {
            System.out.printf("Partial disk example: %s%n", partialExample);
        }
    }

    private static void exportBiomes(BufferedWriter table, Loaded loaded, Registry<Biome> biomes) throws Exception {
        var offered = loaded.resources().listPacks().flatMap(pack -> pack.location().knownPackInfo().stream()).toList();
        require(offered.equals(List.of(BuiltInPackSource.CORE_PACK_INFO)), "Expected exactly the Mojang core pack");
        var packets = new ArrayList<Packet<?>>();
        new SynchronizeRegistriesTask(offered, loaded.layers()).handleResponse(offered, packets::add);
        var entries = packets.stream().filter(ClientboundRegistryDataPacket.class::isInstance)
                .map(ClientboundRegistryDataPacket.class::cast)
                .filter(packet -> packet.registry().equals(Registries.BIOME)).findFirst().orElseThrow().entries();
        require(entries.size() == biomes.size(), "Biome configuration packet length differs");
        table.write("biomes\t" + entries.size() + "\n");
        var map = biomes.asHolderIdMap();
        for (int id = 0; id < entries.size(); ++id) {
            var holder = biomes.get(id).orElseThrow();
            require(map.byId(id) == holder && map.getId(holder) == id, "Biome holder ID map differs at " + id);
            var entry = entries.get(id);
            require(holder.key().identifier().equals(entry.id()) && entry.data().isEmpty(),
                    "Biome configuration slot differs at " + id);
            table.write(entry.id().toString() + '\n');
        }
        System.out.printf("Stock biome configuration packet order matches all %d holder IDs%n", entries.size());
    }

    private static int packedIndex(long[] words, int bitWidth, int index) {
        int perWord = 64 / bitWidth;
        return (int) ((words[index / perWord] >>> (index % perWord * bitWidth)) & ((1L << bitWidth) - 1));
    }

    private static <T> PalettedContainer<T> fill(Strategy<T> strategy, List<T> values) {
        var container = new PalettedContainer<>(values.getFirst(), strategy);
        int axis = strategy.countPerAxis();
        for (int y = 0; y < axis; ++y) {
            for (int z = 0; z < axis; ++z) {
                for (int x = 0; x < axis; ++x) {
                    int index = (y * axis + z) * axis + x;
                    require(strategy.getIndex(x, y, z) == index, "Unexpected YZX storage order");
                    container.set(x, y, z, values.get(index % values.size()));
                }
            }
        }
        return container;
    }

    private static <T> void checkPalette(Strategy<T> strategy, List<T> values,
                                          int wireBits, int diskBits, boolean global) {
        var container = fill(strategy, values);
        var map = strategy.globalMap();
        int slots = strategy.entryCount();
        var wire = new FriendlyByteBuf(Unpooled.buffer());
        try {
            container.write(wire);
            require(wire.readableBytes() == container.getSerializedSize(), "Wrong palette wire size");
            require(wire.readUnsignedByte() == wireBits, "Wrong wire bits for " + values.size() + " values");
            if (wireBits == 0) {
                require(VarInt.read(wire) == map.getId(values.getFirst()) && !wire.isReadable(), "Wrong singleton");
            } else {
                var palette = new ArrayList<Integer>();
                if (!global) {
                    int paletteSize = VarInt.read(wire);
                    require(paletteSize == values.size(), "Wrong indirect palette size");
                    for (int i = 0; i < paletteSize; ++i) {
                        palette.add(VarInt.read(wire));
                    }
                }
                int perWord = 64 / wireBits;
                var words = new long[(slots + perWord - 1) / perWord];
                require(wire.readableBytes() == words.length * Long.BYTES, "Unexpected wire length prefix");
                for (int i = 0; i < words.length; ++i) {
                    words[i] = wire.readLong();
                }
                for (int i = 0; i < slots; ++i) {
                    int raw = packedIndex(words, wireBits, i);
                    int expected = map.getId(values.get(i % values.size()));
                    require((global ? raw : palette.get(raw)) == expected, "Wrong wire packing at " + i);
                }
            }
        } finally {
            wire.release();
        }
        var packed = container.pack(strategy);
        require(packed.paletteEntries().equals(values), "Disk palette is not in first-use order");
        require(packed.bitsPerEntry() == diskBits, "Wrong disk bits for " + values.size() + " values");
        if (diskBits == 0) {
            require(packed.storage().isEmpty(), "Singleton disk palette unexpectedly stores data");
        } else {
            var words = packed.storage().orElseThrow().toArray();
            int perWord = 64 / diskBits;
            require(words.length == (slots + perWord - 1) / perWord, "Wrong packed disk word count");
            for (int i = 0; i < slots; ++i) {
                require(packedIndex(words, diskBits, i) == i % values.size(), "Wrong disk packing at " + i);
            }
        }
    }

    private static void checkDiskTags(PalettedContainerFactory factory, BlockState wetStairs) throws Exception {
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        var snowyGrass = grass.setValue(BlockStateProperties.SNOWY, true);
        var mixed = fill(factory.blockStatesStrategy(), List.of(grass, snowyGrass));
        var disk = (CompoundTag) save(factory.blockStatesContainerCodec(), mixed);
        var palette = disk.getListOrEmpty("palette");
        require(palette.size() == 2 && palette.get(0) instanceof StringTag && palette.get(1) instanceof CompoundTag,
                "Unexpected logical mixed disk palette shape");
        var bytes = new ByteArrayOutputStream();
        palette.write(new DataOutputStream(bytes));
        try (var raw = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            require(raw.readUnsignedByte() == 10 && raw.readInt() == 2 && raw.readUnsignedByte() == 8
                            && raw.readUTF().isEmpty() && raw.readUTF().equals("minecraft:grass_block")
                            && raw.readUnsignedByte() == 0,
                    "Mixed disk palette did not encode the empty-key wrapper around its default-state string");
        }
        require(disk.getLongArray("data").orElseThrow().length == 256, "Two block states are four disk bits");
        bytes.reset();
        NbtIo.write(disk, new DataOutputStream(bytes));
        var decoded = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        var loaded = load(factory.blockStatesContainerCodec(), decoded);
        require(loaded.get(0, 0, 0) == grass && loaded.get(1, 0, 0) == snowyGrass,
                "Mixed disk palette did not survive physical binary NBT round trip");
        var partial = new CompoundTag();
        partial.putString("id", "minecraft:oak_stairs");
        var overrides = new CompoundTag();
        overrides.putString("waterlogged", "true");
        partial.put("properties", overrides);
        require(load(BlockState.CODEC, partial) == wetStairs
                        && fromDiskTag(partial).equals(BlockStateParser.serialize(wetStairs)),
                "Partial disk properties did not merge with the block defaults");
        System.out.printf("Disk palette proof: mixed defaults are empty-key wrappers; %s => %s%n",
                partial, fromDiskTag(partial));
    }

    private static void checkSections(Registry<Biome> biomes) throws Exception {
        var factory = PalettedContainerFactory.create(biomes);
        var blockStrategy = factory.blockStatesStrategy();
        var biomeStrategy = factory.biomeStrategy();
        var noiseStrategy = factory.noiseBiomeStrategy();
        require(blockStrategy.entryCount() == 4096 && biomeStrategy.entryCount() == 4096
                && noiseStrategy.entryCount() == 64, "Unexpected section strategy dimensions");
        var blockValues = new ArrayList<BlockState>();
        for (int i = 0; i < 257; ++i) {
            blockValues.add(Block.stateById(i));
        }
        checkPalette(blockStrategy, blockValues.subList(0, 1), 0, 0, false);
        checkPalette(blockStrategy, blockValues.subList(0, 2), 4, 4, false);
        checkPalette(blockStrategy, blockValues.subList(0, 17), 5, 5, false);
        checkPalette(blockStrategy, blockValues.subList(0, 256), 8, 8, false);
        checkPalette(blockStrategy, blockValues, 16, 9, true);
        var biomeValues = new ArrayList<Holder<Biome>>();
        for (int i = 0; i < biomes.size(); ++i) {
            biomeValues.add(biomes.get(i).orElseThrow());
        }
        checkPalette(biomeStrategy, biomeValues.subList(0, 1), 0, 0, false);
        checkPalette(biomeStrategy, biomeValues.subList(0, 2), 1, 1, false);
        checkPalette(biomeStrategy, biomeValues.subList(0, 9), 4, 4, false);
        checkPalette(biomeStrategy, biomeValues.subList(0, 17), 5, 5, false);
        checkPalette(biomeStrategy, biomeValues, 7, 7, false);
        checkPalette(noiseStrategy, biomeValues.subList(0, 8), 3, 3, false);
        checkPalette(noiseStrategy, biomeValues.subList(0, 9), 7, 4, true);
        System.out.printf("Palette proof: 4096 block/biome and 64 noise slots, X fastest then Z then Y; "
                + "stock wire and disk bytes match all test slots (257 block types = 16 wire / 9 disk bits)%n");

        var states = factory.createForBlockStates();
        var wetStairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        states.set(0, 0, 0, Blocks.CAVE_AIR.defaultBlockState());
        states.set(1, 0, 0, Blocks.VOID_AIR.defaultBlockState());
        states.set(2, 0, 0, Blocks.STONE.defaultBlockState());
        states.set(3, 0, 0, Blocks.WATER.defaultBlockState());
        states.set(4, 0, 0, Blocks.LAVA.defaultBlockState());
        states.set(5, 0, 0, wetStairs);
        var biomeContainer = fill(biomeStrategy, List.of(biomes.getOrThrow(Biomes.PLAINS), biomeValues.getFirst()));
        var section = new LevelChunkSection(states, biomeContainer);
        section.recalcBlockCounts();
        var wire = new FriendlyByteBuf(Unpooled.buffer());
        try {
            section.write(wire);
            require(wire.readableBytes() == section.getSerializedSize() && wire.getUnsignedShort(0) == 4
                            && wire.getUnsignedShort(2) == 3,
                    "Unexpected recalculated nonempty-block/fluid header");
            var roundTrip = new LevelChunkSection(factory);
            roundTrip.read(wire);
            require(!wire.isReadable() && roundTrip.getBlockState(5, 0, 0) == wetStairs
                            && roundTrip.getBiome(15, 15, 15) == biomeValues.getFirst(),
                    "Section wire read failed to recover full-resolution positions");
        } finally {
            wire.release();
        }
        System.out.printf("Section count proof: cave and void air skipped, stone/water/lava/wet stairs counted "
                + "as four nonempty blocks, water/lava/wet stairs as three fluids (wire header 00040003)%n");
        checkDiskTags(factory, wetStairs);
    }

    public static void main(String[] args) throws Exception {
        require(Runtime.version().feature() == 25, "Use Java 25");
        SharedConstants.tryDetectVersion();
        require(SharedConstants.getProtocolVersion() == 778, "Expected protocol 778");
        Bootstrap.bootStrap();
        try (var loaded = loadVanilla();
             var table = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.US_ASCII)) {
            var registries = loaded.layers().compositeAccess();
            var biomes = registries.lookupOrThrow(Registries.BIOME);
            table.write("ASTRIUM-778-TERRAIN-1\n");
            exportBlocks(table, registries);
            exportBiomes(table, loaded, biomes);
            checkSections(biomes);
        }
    }
}
