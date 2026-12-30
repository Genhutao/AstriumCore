import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/** Offline comparison of ordinary uncompressed native 778 frames with the closed stock 26.4 save. */
final class Modern778NaturalMojang {
    private static final java.io.PrintStream OUTPUT = System.out;
    private static final int SOURCE_DATA_VERSION = 5136; // The closed, pinned 26.4 fixture.
    private static final int MIN_SECTION = -4;
    private static final int SECTION_COUNT = 24;
    private static final int MIN_LIGHT_SECTION = MIN_SECTION - 1;
    private static final int LIGHT_COUNT = SECTION_COUNT + 2;
    private static final int SECTOR_BYTES = 4096;
    private static final int MAX_FRAME_BYTES = (1 << 21) - 1 + 3;
    private static final Set<String> SPAWNER_DATA = Set.of("SpawnData", "Delay", "MinSpawnDelay", "MaxSpawnDelay",
            "SpawnCount", "MaxNearbyEntities", "RequiredPlayerRange", "SpawnRange");

    record Loaded(CloseableResourceManager resources, LayeredRegistryAccess<RegistryLayer> registries)
            implements AutoCloseable {
        public void close() { resources.close(); }
    }

    private record EntityInfo(BlockEntityType<?> type, CompoundTag tag) {}

    static final class Counts {
        int frames, sections, mixedBiomeSections, states, biomes, nonempty, fluids, heightValues;
        int storedSky, omittedSky, storedBlock, omittedBlock, chests, spawners;
        long bytes;

        void add(Counts c) {
            frames += c.frames;
            sections += c.sections;
            mixedBiomeSections += c.mixedBiomeSections;
            states += c.states;
            biomes += c.biomes;
            nonempty += c.nonempty;
            fluids += c.fluids;
            heightValues += c.heightValues;
            storedSky += c.storedSky;
            omittedSky += c.omittedSky;
            storedBlock += c.storedBlock;
            omittedBlock += c.omittedBlock;
            chests += c.chests;
            spawners += c.spawners;
            bytes += c.bytes;
        }

        void report(String label) {
            report(label, System.out);
        }

        void report(String label, java.io.PrintStream output) {
            int lightValues = (storedSky + omittedSky + storedBlock + omittedBlock) * 4096;
            var biomeLabel = projected() ? "sampled_quart_biomes" : "per_block_biomes";
            output.printf("%s frames=%d bytes=%d sections=%d block_states=%d %s=%d "
                            + "mixed_biome_sections=%d nonempty_blocks=%d fluids=%d height_values=%d "
                            + "sky_stored=%d sky_omitted=%d block_stored=%d block_omitted=%d light_values=%d "
                            + "chests=%d spawners=%d%n",
                    label, frames, bytes, sections, states, biomeLabel, biomes, mixedBiomeSections, nonempty, fluids,
                    heightValues, storedSky, omittedSky, storedBlock, omittedBlock, lightValues, chests, spawners);
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static boolean projected() {
        return SharedConstants.getProtocolVersion() == 777;
    }

    // Load the same trusted vanilla packs as the existing stock configuration registry probe.
    static Loaded loadVanilla() {
        var defaults = new DedicatedServerProperties(new Properties());
        var config = new WorldDataConfiguration(defaults.initialDataPackConfiguration, FeatureFlags.DEFAULT_FLAGS);
        var packs = new WorldLoader.PackConfig(ServerPacksSource.createVanillaTrustedRepository(), config, false, true);
        var init = new WorldLoader.InitConfig(packs, Commands.CommandSelection.DEDICATED, defaults.functionPermissions);
        return WorldLoader.load(init, context -> {
            var dimensions = defaults.createDimensions(context.datapackWorldRegistries())
                    .bake(context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM));
            return new WorldLoader.DataLoadOutput<>(context.dataConfiguration(), dimensions.dimensionsRegistryAccess());
        }, (resources, reloaded, layers, dataConfig) -> new Loaded(resources, layers), Runnable::run, Runnable::run).join();
    }

    // Stock RegionFile opens read/write (and can pad a file on close); use a read-only sector locator
    // for this inline fixture, then let the Mojang compression and NBT readers decode its record.
    private static CompoundTag readSaved(Path regionDir, int cx, int cz) throws Exception {
        Path path = regionDir.resolve("r.%d.%d.mca".formatted(Math.floorDiv(cx, 32), Math.floorDiv(cz, 32)));
        int index = Math.floorMod(cx, 32) + 32 * Math.floorMod(cz, 32);
        byte[] payload;
        RegionFileVersion compression;
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            check(file.length() >= 2 * SECTOR_BYTES, "truncated Anvil header");
            file.seek(index * Integer.BYTES);
            int location = file.readInt();
            long start = (long) (location >>> 8) * SECTOR_BYTES;
            int size = (location & 255) * SECTOR_BYTES;
            check(start >= 2 * SECTOR_BYTES && size > 0 && start + size <= file.length(),
                    "missing or invalid Anvil allocation");
            file.seek(start);
            int length = file.readInt();
            check(length > 1 && length <= size - Integer.BYTES, "invalid inline Anvil record length");
            int compressionId = file.readUnsignedByte();
            check((compressionId & 128) == 0 && compressionId != RegionFileVersion.VERSION_CUSTOM.getId(),
                    "expected an inline Anvil record with stock compression");
            compression = RegionFileVersion.fromId(compressionId);
            check(compression != null, "unknown Anvil compression " + compressionId);
            payload = new byte[length - 1];
            file.readFully(payload);
        }
        try (var decoded = new DataInputStream(compression.wrap(new ByteArrayInputStream(payload)))) {
            var nbt = NbtIo.read(decoded, NbtAccounter.create(32L * 1024 * 1024));
            check(decoded.read() == -1, "trailing saved chunk NBT bytes");
            int version = projected() ? SOURCE_DATA_VERSION : SharedConstants.getCurrentVersion().dataVersion().version();
            check(nbt.getInt("DataVersion").orElseThrow() == version
                    && nbt.getInt("xPos").orElseThrow() == cx && nbt.getInt("zPos").orElseThrow() == cz
                    && nbt.getInt("yPos").orElseThrow() == MIN_SECTION
                    && (projected() ? nbt.getString("status").orElseThrow().equals("minecraft:full")
                                    : SerializableChunkData.getChunkStatusFromTag(nbt) == ChunkStatus.FULL)
                    && nbt.getBooleanOr("isLightOn", false), "saved record is not a matching lit full 26.4 chunk");
            return nbt;
        }
    }

    private static Map<Integer, CompoundTag> savedSections(CompoundTag saved) {
        var sections = new HashMap<Integer, CompoundTag>();
        var list = saved.getList("sections").orElseThrow();
        for (int i = 0; i < list.size(); i++) {
            var tag = list.getCompound(i).orElseThrow();
            int sy = tag.getByte("Y").orElseThrow();
            check(sy >= MIN_LIGHT_SECTION && sy < MIN_LIGHT_SECTION + LIGHT_COUNT && sections.put(sy, tag) == null,
                    "out-of-range or duplicate saved section Y=" + sy);
        }
        return sections;
    }

    private static LevelChunkSection savedTerrain(CompoundTag tag, PalettedContainerFactory factory) {
        if (tag == null) return new LevelChunkSection(factory);
        var states = tag.contains("block_states")
                ? factory.blockStatesContainerCodec().parse(NbtOps.INSTANCE, tag.get("block_states")).getOrThrow()
                : factory.createForBlockStates();
        // The 26.3 disk codec cannot read 26.4's full-resolution biome array.
        // Check it directly below against the client-decoded quart samples.
        var biomes = !projected() && tag.contains("biomes")
                ? factory.biomeContainerCodec().parse(NbtOps.INSTANCE, tag.get("biomes")).getOrThrow()
                : factory.createForBiomes();
        return new LevelChunkSection(states, biomes);
    }

    private static boolean verifySampledBiomes(CompoundTag section, LevelChunkSection received) {
        var nbt = section.getCompound("biomes").orElseThrow();
        var palette = nbt.getList("palette").orElseThrow();
        check(palette.size() > 0 && palette.size() <= 68, "invalid 26.4 biome palette");
        int bits = Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1);
        var data = bits == 0 ? null : new SimpleBitStorage(bits, 4096, nbt.getLongArray("data").orElseThrow());
        String first = null;
        boolean mixed = false;
        for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
            int center = ((y * 4 + 2) * 16 + z * 4 + 2) * 16 + x * 4 + 2;
            var want = palette.getString(data == null ? 0 : data.get(center)).orElseThrow();
            var got = received.getBiomes().get(x, y, z).unwrapKey().orElseThrow().identifier().toString();
            if (!want.equals(got)) {
                throw new AssertionError("wrong projected biome at quart (%d,%d,%d): %s vs %s"
                        .formatted(x, y, z, got, want));
            }
            if (first == null) first = want;
            mixed |= !first.equals(want);
        }
        return mixed;
    }

    private static LevelChunkSection[] verifySections(Map<Integer, CompoundTag> saved, ClientboundLevelChunkPacketData wire,
                                                       PalettedContainerFactory factory, Counts counts) {
        var result = new LevelChunkSection[SECTION_COUNT];
        var data = wire.getReadBuffer();
        try {
            for (int i = 0; i < SECTION_COUNT; i++) {
                int sy = i + MIN_SECTION;
                var want = savedTerrain(saved.get(sy), factory);
                result[i] = want;
                int start = data.readerIndex();
                int wireNonempty = data.getUnsignedShort(start);
                int wireFluids = data.getUnsignedShort(start + 2);
                var got = new LevelChunkSection(factory);
                got.read(data);
                int nonempty = 0, fluids = 0;
                var firstBiome = want.getBiomes().get(0, 0, 0);
                boolean sample = projected();
                boolean mixedBiomes = sample && verifySampledBiomes(saved.get(sy), got);
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    var state = want.getBlockState(x, y, z);
                    var actual = got.getBlockState(x, y, z);
                    if (state != actual) {
                        throw new AssertionError("block mismatch at local (%d,%d,%d): %s, expected %s"
                                .formatted(x, sy * 16 + y, z, actual, state));
                    }
                    if (!sample) {
                        var biome = want.getBiomes().get(x, y, z);
                        var actualBiome = got.getBiomes().get(x, y, z);
                        if (!biome.equals(actualBiome)) {
                            throw new AssertionError("biome mismatch at local (%d,%d,%d): %s, expected %s"
                                    .formatted(x, sy * 16 + y, z, actualBiome, biome));
                        }
                        mixedBiomes |= !biome.equals(firstBiome);
                    }
                    if (!state.isAir()) nonempty++;
                    if (!state.getFluidState().isEmpty()) fluids++;
                }
                check(wireNonempty == nonempty && wireFluids == fluids && got.hasOnlyAir() == (nonempty == 0)
                                && got.hasFluid() == (fluids != 0),
                        "wrong section Y=%d nonempty/fluid counts: %d/%d, expected %d/%d".formatted(
                                sy, wireNonempty, wireFluids, nonempty, fluids));
                counts.sections++;
                counts.states += 4096;
                counts.biomes += sample ? 64 : 4096;
                counts.nonempty += nonempty;
                counts.fluids += fluids;
                if (mixedBiomes) counts.mixedBiomeSections++;
            }
            check(!data.isReadable(), "trailing section bytes: " + data.readableBytes());
            return result;
        } finally {
            data.release();
        }
    }

    private static void verifyHeightmaps(CompoundTag saved, Map<Heightmap.Types, long[]> wire, Counts counts) {
        var maps = saved.getCompound("Heightmaps").orElseThrow();
        var expected = new HashSet<Heightmap.Types>();
        for (var kind : Heightmap.Types.values()) {
            if (!kind.sendToClient()) continue;
            expected.add(kind);
            var diskRaw = maps.getLongArray(kind.getSerializationKey()).orElseThrow();
            var wireRaw = wire.get(kind);
            check(wireRaw != null, "missing wire heightmap " + kind);
            // Overworld height 384, encoded as 256 nine-bit (0..384) first-free-Y offsets.
            var want = new SimpleBitStorage(9, 256, diskRaw);
            var got = new SimpleBitStorage(9, 256, wireRaw);
            for (int i = 0; i < 256; i++) {
                check(want.get(i) <= 384 && want.get(i) == got.get(i), "different " + kind + " height at column " + i);
                counts.heightValues++;
            }
        }
        check(expected.equals(wire.keySet()), "unexpected wire heightmap types " + wire.keySet());
    }

    private static void verifyLight(Map<Integer, CompoundTag> saved, ClientboundLevelChunkWithLightPacket wire,
                                    Counts counts) {
        var light = wire.lightData();
        for (boolean sky : new boolean[]{true, false}) {
            var mask = sky ? light.skyYMask() : light.blockYMask();
            var empty = sky ? light.emptySkyYMask() : light.emptyBlockYMask();
            var updates = sky ? light.skyUpdates() : light.blockUpdates();
            var key = sky ? "SkyLight" : "BlockLight";
            check(!mask.intersects(empty) && mask.length() <= LIGHT_COUNT && empty.length() <= LIGHT_COUNT
                    && mask.cardinality() + empty.cardinality() == LIGHT_COUNT && updates.size() == mask.cardinality(),
                    "invalid or incomplete " + key + " masks/arrays");
            // Stock skylight propagates through absent layers using local Y=0 of the nearest
            // saved layer above, or full sky if no layer is stored above. Absent block light is zero.
            var above = new DataLayer(15);
            int next = updates.size();
            for (int i = LIGHT_COUNT - 1; i >= 0; i--) {
                int sy = MIN_LIGHT_SECTION + i;
                var tag = saved.get(sy);
                boolean stored = tag != null && tag.contains(key);
                var source = stored ? new DataLayer(tag.getByteArray(key).orElseThrow()) : above;
                if (sky && stored) above = source;
                var actual = mask.get(i) ? new DataLayer(updates.get(--next)) : new DataLayer();
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int want = stored ? source.get(x, y, z) : sky ? source.get(x, 0, z) : 0;
                    int got = actual.get(x, y, z);
                    if (got != want) {
                        throw new AssertionError("%s %s mismatch at local (%d,%d,%d): %d, expected %d"
                                .formatted(stored ? "stored" : "omitted", key, x, sy * 16 + y, z, got, want));
                    }
                }
                if (sky && stored) counts.storedSky++;
                else if (sky) counts.omittedSky++;
                else if (stored) counts.storedBlock++;
                else counts.omittedBlock++;
            }
            check(next == 0, "unused " + key + " arrays");
        }
    }

    private static Map<BlockPos, EntityInfo> wireEntities(ClientboundLevelChunkWithLightPacket packet) {
        var entities = new HashMap<BlockPos, EntityInfo>();
        packet.chunkData().forEachBlockEntityTag(packet.x(), packet.z(), (pos, type, tag) -> {
            var key = pos.immutable(); // Stock iteration reuses one mutable position.
            check(entities.put(key, new EntityInfo(type, tag)) == null, "duplicate wire block entity at " + key);
        });
        return entities;
    }

    private static void verifyEntities(CompoundTag saved, LevelChunkSection[] sections,
                                        ClientboundLevelChunkWithLightPacket wire, RegistryAccess registries, Counts counts) {
        var actual = wireEntities(wire);
        var savedList = saved.getList("block_entities").orElseThrow();
        for (int i = 0; i < savedList.size(); i++) {
            var nbt = savedList.getCompound(i).orElseThrow();
            var pos = new BlockPos(nbt.getInt("x").orElseThrow(), nbt.getInt("y").orElseThrow(), nbt.getInt("z").orElseThrow());
            int index = Math.floorDiv(pos.getY(), 16) - MIN_SECTION;
            check(Math.floorDiv(pos.getX(), 16) == wire.x() && Math.floorDiv(pos.getZ(), 16) == wire.z()
                    && index >= 0 && index < SECTION_COUNT, "invalid saved block entity position " + pos);
            var kind = switch (nbt.getString("id").orElseThrow()) {
                case "minecraft:chest" -> BlockEntityTypes.CHEST;
                case "minecraft:mob_spawner" -> BlockEntityTypes.MOB_SPAWNER;
                default -> throw new AssertionError("unexpected fixture block entity at " + pos + ": " + nbt);
            };
            var state = sections[index].getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
            var entity = BlockEntity.loadStatic(pos, state, nbt, registries);
            var got = actual.remove(pos);
            check(entity != null && entity.getType() == kind && got != null && got.type() == kind,
                    "missing or wrong block entity type at " + pos);
            var update = entity.getUpdateTag(registries);
            if (kind == BlockEntityTypes.CHEST) {
                check(update.isEmpty() && got.tag() == null, "chest should carry the stock absent tag at " + pos);
                counts.chests++;
            } else {
                check(update.keySet().equals(SPAWNER_DATA) && update.equals(got.tag()),
                        "spawner update differs from stock at " + pos + ": " + got.tag() + ", expected " + update);
                for (String key : SPAWNER_DATA) {
                    check(update.get(key).equals(nbt.get(key)), "spawner field differs from disk at " + pos + ": " + key);
                }
                counts.spawners++;
            }
        }
        check(actual.isEmpty(), "wire transmitted unsaved block entities: " + actual.keySet());
    }

    private static boolean sameArrays(java.util.List<byte[]> a, java.util.List<byte[]> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!Arrays.equals(a.get(i), b.get(i))) return false;
        return true;
    }

    static void verifyRoundTrip(ClientboundLevelChunkWithLightPacket a, ClientboundLevelChunkWithLightPacket b) {
        check(a.x() == b.x() && a.z() == b.z(), "stock re-encode changed chunk coordinates");
        var am = a.chunkData().getHeightmaps();
        var bm = b.chunkData().getHeightmaps();
        check(am.keySet().equals(bm.keySet()), "stock re-encode changed heightmap types");
        am.forEach((kind, words) -> check(Arrays.equals(words, bm.get(kind)), "stock re-encode changed " + kind));
        var ad = a.chunkData().getReadBuffer();
        var bd = b.chunkData().getReadBuffer();
        try {
            check(ByteBufUtil.equals(ad, bd), "stock re-encode changed opaque section bytes");
        } finally {
            ad.release();
            bd.release();
        }
        check(wireEntities(a).equals(wireEntities(b)), "stock re-encode changed block entities");
        var al = a.lightData();
        var bl = b.lightData();
        check(al.skyYMask().equals(bl.skyYMask()) && al.blockYMask().equals(bl.blockYMask())
                && al.emptySkyYMask().equals(bl.emptySkyYMask()) && al.emptyBlockYMask().equals(bl.emptyBlockYMask())
                && sameArrays(al.skyUpdates(), bl.skyUpdates()) && sameArrays(al.blockUpdates(), bl.blockUpdates()),
                "stock re-encode changed light data");
    }

    static Counts verifyFrame(Path file, Path region, int cx, int cz, RegistryAccess registries,
                                      PalettedContainerFactory factory) throws Exception {
        long size = Files.size(file);
        check(size > 0 && size <= MAX_FRAME_BYTES, "invalid frame file size " + size);
        var bytes = Unpooled.wrappedBuffer(Files.readAllBytes(file));
        var encoded = Unpooled.buffer();
        try {
            check(VarInt.read(bytes) == bytes.readableBytes(), "invalid or incomplete uncompressed frame length");
            var codec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)).codec();
            var decoded = codec.decode(bytes);
            check(!bytes.isReadable(), "trailing frame bytes");
            check(decoded instanceof ClientboundLevelChunkWithLightPacket, "not stock PLAY ChunkWithLight: " + decoded.type());
            var packet = (ClientboundLevelChunkWithLightPacket) decoded;
            check(packet.x() == cx && packet.z() == cz, "chunk coordinates disagree with frame name");
            codec.encode(encoded, packet);
            var again = (ClientboundLevelChunkWithLightPacket) codec.decode(encoded);
            check(!encoded.isReadable(), "trailing stock re-encoded payload bytes");
            verifyRoundTrip(packet, again); // Map and compound ordering need not be identical on the wire.
            var saved = readSaved(region, cx, cz);
            var savedSections = savedSections(saved);
            var counts = new Counts();
            counts.frames++;
            counts.bytes += size;
            var sections = verifySections(savedSections, packet.chunkData(), factory, counts);
            verifyHeightmaps(saved, packet.chunkData().getHeightmaps(), counts);
            verifyLight(savedSections, packet, counts);
            verifyEntities(saved, sections, packet, registries, counts);
            return counts;
        } finally {
            bytes.release();
            encoded.release();
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            verify(args);
        } catch (Exception | AssertionError failure) {
            // Bootstrap may have redirected System.err through the game logger.
            failure.printStackTrace(OUTPUT);
            throw failure;
        }
    }

    private static void verify(String[] args) throws Exception {
        boolean sampled = args.length == 3 && args[2].equals("--projected-26-3");
        boolean source = args.length == 3 && args[2].equals("--source-26-4");
        check(args.length == 2 || sampled || source,
                "usage: Modern778NaturalMojang <region-directory> <frame-directory> [--projected-26-3|--source-26-4]");
        check(Runtime.version().feature() == 25, "Java 25 required");
        var region = Path.of(args[0]);
        var frames = Path.of(args[1]);
        SharedConstants.tryDetectVersion();
        check(SharedConstants.getProtocolVersion() == (sampled ? 777 : 778), "wrong stock protocol");
        Bootstrap.bootStrap();
        try (var loaded = loadVanilla()) {
            var registries = loaded.registries().compositeAccess();
            var factory = PalettedContainerFactory.create(registries);
            check(factory.blockStatesStrategy().entryCount() == 4096
                    && factory.biomeStrategy().entryCount() == (sampled ? 64 : 4096), "wrong section layout");
            var total = new Counts();
            int radius = sampled || source ? 7 : 2;
            for (int cx = -radius; cx <= radius; cx++) for (int cz = -radius; cz <= radius; cz++) {
                String name = "chunk.%d.%d.bin".formatted(cx, cz);
                if ((sampled || source) && !Files.isRegularFile(frames.resolve(name))) continue;
                try {
                    var counts = verifyFrame(frames.resolve(name), region, cx, cz, registries, factory);
                    if (!sampled && !source) counts.report(name);
                    total.add(counts);
                } catch (Exception | AssertionError error) {
                    throw new AssertionError(name + ": " + error.getMessage(), error);
                }
            }
            check((sampled || source ? total.frames >= 25 : total.frames == 25)
                    && total.chests > 0 && total.spawners > 0 && total.fluids > 0
                    && total.mixedBiomeSections > 0 && total.storedSky > 0 && total.omittedSky > 0
                    && total.storedBlock > 0 && total.omittedBlock > 0,
                    "fixture did not exercise expected natural-world coverage");
            total.report(sampled ? "PASS stock Mojang 26.3 PLAY/26.4 NBT" : "PASS stock Mojang 26.4 PLAY/NBT", OUTPUT);
        }
    }
}
