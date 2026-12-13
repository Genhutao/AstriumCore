import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;

final class Modern778WorldMojang {
    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        check(SharedConstants.getProtocolVersion() == 778, "unexpected Minecraft protocol");
        Bootstrap.bootStrap();
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource().fullResources()))) {
            var layers = RegistryLayer.createRegistryAccess();
            var staticAccess = layers.getLayer(RegistryLayer.STATIC);
            var pendingTags = TagLoader.loadTagsForExistingRegistries(resources, staticAccess);
            var staticLookups = TagLoader.buildUpdatedLookups(staticAccess, pendingTags);
            var world = RegistryDataLoader.load(resources, staticLookups,
                    RegistryDataLoader.WORLD_REGISTRIES, Runnable::run).join();
            var access = layers.replaceFrom(RegistryLayer.WORLD, world).compositeAccess();
            var biomes = access.lookupOrThrow(Registries.BIOME);
            var plains = biomes.getOrThrow(Biomes.PLAINS);
            String ids = "%d %d %d %d %d%n".formatted(Block.getId(Blocks.AIR.defaultBlockState()),
                    Block.getId(Blocks.BEDROCK.defaultBlockState()), Block.getId(Blocks.DIRT.defaultBlockState()),
                    Block.getId(Blocks.GRASS_BLOCK.defaultBlockState()), biomes.getId(plains.value()));
            if (args.length == 1) {
                Files.writeString(Path.of(args[0]), ids);
                return;
            }
            var frame = Unpooled.wrappedBuffer(Files.readAllBytes(Path.of(args[0])));
            var encoded = Unpooled.buffer();
            try {
                check(VarInt.read(frame) == frame.readableBytes(), "incorrect frame length");
                check(frame.getUnsignedByte(frame.readerIndex()) == 0x2f, "incorrect stock packet ID");
                var original = frame.duplicate();
                var codec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access)).codec();
                var packet = (ClientboundLevelChunkWithLightPacket) codec.decode(frame);
                check(!frame.isReadable(), "trailing frame bytes");
                check(packet.x() == 0 && packet.z() == 0, "unexpected spawn chunk coordinates");
                codec.encode(encoded, packet);
                check(ByteBufUtil.equals(original, encoded), "stock codec did not round-trip original wire bytes");
                var chunk = packet.chunkData();
                var heightmaps = chunk.getHeightmaps();
                check(heightmaps.keySet().equals(Map.of(Heightmap.Types.WORLD_SURFACE, 0,
                        Heightmap.Types.MOTION_BLOCKING, 0, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0).keySet()),
                      "unexpected transmitted heightmaps");
                for (var map : heightmaps.values()) {
                    check(map.length == 37, "unexpected heightmap long count");
                    for (int i = 0; i < 256; i++) {
                        check(((map[i / 7] >>> ((i % 7) * 9)) & 511L) == 5, "changed heightmap value");
                    }
                }
                var factory = PalettedContainerFactory.create(biomes);
                var sections = chunk.getReadBuffer();
                for (int sy = -4; sy < 20; sy++) {
                    var section = new LevelChunkSection(factory);
                    section.read(sections);
                    check(section.hasOnlyAir() == (sy != -4), "unexpected empty section at " + sy);
                    for (int y = 0; y < 16; y++) {
                        var block = sy != -4 || y > 4 ? Blocks.AIR : y == 0 ? Blocks.BEDROCK :
                                y == 4 ? Blocks.GRASS_BLOCK : Blocks.DIRT;
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                check(section.getBlockState(x, y, z).is(block), "wrong block layer at " + sy + "/" + y);
                                check(section.getBiome(x, y, z).is(Biomes.PLAINS), "unexpected biome");
                            }
                        }
                    }
                }
                check(!sections.isReadable(), "client section decoder left unread bytes");
                var light = packet.lightData();
                var skyMask = light.skyYMask();
                check(skyMask.cardinality() == 25 && skyMask.nextSetBit(0) == 1 && skyMask.length() == 26,
                      "unexpected populated sky mask");
                check(light.emptySkyYMask().cardinality() == 1 && light.emptySkyYMask().get(0),
                      "unexpected below-world sky mask");
                check(light.blockYMask().isEmpty() && light.blockUpdates().isEmpty() &&
                      light.emptyBlockYMask().cardinality() == 26 && light.emptyBlockYMask().length() == 26,
                      "unexpected block light");
                var skies = light.skyUpdates();
                check(skies.size() == 25, "unexpected sky array count");
                for (int i = 0; i < skies.size(); i++) {
                    var bytes = skies.get(i);
                    check(bytes.length == 2048, "unexpected sky array size");
                    for (int j = 0; j < bytes.length; j++) {
                        check((bytes[j] & 255) == (i == 0 && j < 640 ? 0 : 255), "unexpected sky nibble");
                    }
                }
            } finally {
                encoded.release();
                frame.release();
            }
        }
        System.out.println("Stock 26.4 PLAY decoder round-tripped saved chunk, Y=-64..319, and verified blocks, biomes, maps and light");
    }
}
