import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.multiplayer.KnownPacksManager;
import net.minecraft.client.multiplayer.RegistryDataCollector;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.world.level.biome.Biomes;

final class Modern778RegistryClient {
    private record Result(Map<ResourceKey<? extends Registry<?>>, List<Identifier>> registryIds, int entries) {}

    private static void require(boolean condition, String message) {
        Modern778RegistryMojang.require(condition, message);
    }

    private static Result verify(Path path, boolean matchingCore) throws Exception {
        var collector = new RegistryDataCollector();
        var knownPacks = new KnownPacksManager();
        List<KnownPack> answer = List.of();
        ClientboundUpdateTagsPacket tags = null;
        var registries = new LinkedHashMap<ResourceKey<? extends Registry<?>>, List<Identifier>>();
        var lines = Files.readAllLines(path);
        int phase = 0;
        int entries = 0;
        for (var line : lines) {
            var parts = line.split(" ", 3);
            require(parts.length == 3, "Malformed transcript line");
            var frame = Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(parts[2]));
            try {
                require(VarInt.read(frame) == frame.readableBytes(), "Invalid frame length");
                if (parts[0].equals("C>S")) {
                    var packet = ConfigurationProtocols.SERVERBOUND.codec().decode(frame);
                    if (packet instanceof ServerboundSelectKnownPacks selected) {
                        require(phase == 2 && selected.knownPacks().equals(answer), "Unexpected known-pack response");
                        phase = 3;
                    } else if (packet instanceof ServerboundFinishConfigurationPacket) {
                        require(phase == 5, "Unexpected Finish Configuration acknowledgement");
                        phase = 6;
                    } else {
                        throw new AssertionError("Unexpected serverbound packet " + packet.type());
                    }
                } else {
                    require(parts[0].equals("S>C"), "Invalid direction");
                    var packet = ConfigurationProtocols.CLIENTBOUND.codec().decode(frame);
                    if (packet instanceof ClientboundUpdateEnabledFeaturesPacket features) {
                        require(phase == 0 && features.features().size() == 1
                                && features.features().contains(Identifier.withDefaultNamespace("vanilla")),
                                "Unexpected feature flags");
                        phase = 1;
                    } else if (packet instanceof ClientboundSelectKnownPacks offered) {
                        require(phase == 1, "Unexpected known-packs offer");
                        var selected = knownPacks.trySelectingPacks(offered.knownPacks());
                        require(!selected.isEmpty() && selected.equals(offered.knownPacks()), "Client core pack differs");
                        if (matchingCore) {
                            answer = selected;
                        } else {
                            knownPacks.trySelectingPacks(List.of());
                        }
                        phase = 2;
                    } else if (packet instanceof ClientboundRegistryDataPacket data) {
                        require(phase == 3, "Unexpected Registry Data");
                        require(data.entries().stream().allMatch(entry -> entry.data().isPresent() != matchingCore),
                                "Unexpected NBT presence for " + data.registry().identifier());
                        var ids = data.entries().stream().map(entry -> entry.id()).toList();
                        require(registries.putIfAbsent(data.registry(), ids) == null, "Duplicate Registry Data packet");
                        collector.appendContents(data.registry(), data.entries());
                        entries += ids.size();
                    } else if (packet instanceof ClientboundUpdateTagsPacket update) {
                        require(phase == 3 && !registries.isEmpty(), "Unexpected Update Tags");
                        tags = update;
                        collector.appendTags(Modern778RegistryMojang.tags(update));
                        phase = 4;
                    } else if (packet instanceof ClientboundFinishConfigurationPacket) {
                        require(phase == 4, "Unexpected Finish Configuration");
                        phase = 5;
                    } else {
                        throw new AssertionError("Unexpected clientbound packet " + packet.type());
                    }
                }
                require(!frame.isReadable(), "Unread bytes in " + parts[1]);
            } finally {
                frame.release();
            }
        }
        require(phase == 6, "Transcript ended before the configuration acknowledgement");
        try (var resources = knownPacks.createResourceManager()) {
            var access = collector.collectGameRegistries(resources, RegistryAccess.EMPTY, false);
            registries.forEach((key, ids) -> {
                var registry = access.lookupOrThrow(key);
                require(registry.size() == ids.size(), "Wrong number of rebuilt entries in " + key);
                for (int id = 0; id < ids.size(); ++id) {
                    require(registry.get(id).orElseThrow().key().identifier().equals(ids.get(id)),
                            "Wrong rebuilt registry ID in " + key + " at index " + id);
                }
            });
            Modern778RegistryMojang.tags(tags).forEach((key, payload) ->
                    checkTags(access.lookupOrThrow(key), Modern778RegistryMojang.members(payload)));
            var biomes = access.lookupOrThrow(Registries.BIOME);
            int plains = switch (net.minecraft.SharedConstants.getProtocolVersion()) {
                case 775, 776 -> 40;
                case 777 -> 41;
                case 778 -> 42;
                default -> throw new AssertionError("Unknown protocol");
            };
            require(biomes.get(plains).orElseThrow().key().equals(Biomes.PLAINS), "Wrong plains palette ID");
        }
        return new Result(registries, entries);
    }

    private static <T> void checkTags(Registry<T> registry,
                                      Map<Identifier, it.unimi.dsi.fastutil.ints.IntList> expected) {
        var found = new LinkedHashMap<Identifier, int[]>();
        registry.getTags().forEach(tag -> found.put(tag.key().location(),
                tag.stream().mapToInt(holder -> registry.getId(holder.value())).toArray()));
        require(found.keySet().equals(expected.keySet()), "Wrong rebuilt tag names for " + registry.key());
        expected.forEach((name, ids) -> require(Arrays.equals(found.get(name), ids.toIntArray()),
                "Wrong rebuilt tag members for " + name));
    }

    public static void main(String[] args) throws Exception {
        Modern778RegistryMojang.bootstrap(args.length == 2 ? Integer.parseInt(args[1]) : 778);
        Path output = Path.of(args[0]);
        var full = verify(output.resolve("full-nbt.hex"), false);
        var core = verify(output.resolve("matching-core.hex"), true);
        var fullSorted = verify(output.resolve("full-nbt-sorted.hex"), false);
        var coreSorted = verify(output.resolve("matching-core-sorted.hex"), true);
        require(full.equals(core) && full.equals(fullSorted) && full.equals(coreSorted),
                "Registry ID mapping differs between responses");
        System.out.printf("Stock client reconstructed %d registries and %d entries in both modes%n",
                full.registryIds().size(), full.entries());
    }
}
