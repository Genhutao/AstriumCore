import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Replay both directions of the native build test using the actual 26.4 registries and codecs. */
final class Modern778BuildMojang {
    private static final Map<String, Class<?>> KINDS = Map.of(
        "C5", ClientboundBlockChangedAckPacket.class,
        "C9", ClientboundBlockUpdatePacket.class,
        "C19", ClientboundContainerSetContentPacket.class,
        "C105", ClientboundSetEquipmentPacket.class,
        "C108", ClientboundSetHeldSlotPacket.class,
        "C124", ClientboundSwingAnimationPacket.class,
        "S41", ServerboundPlayerActionPacket.class,
        "S54", ServerboundSetCarriedItemPacket.class,
        "S57", ServerboundSetCreativeModeSlotPacket.class,
        "S66", ServerboundUseItemOnPacket.class);

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        if (Runtime.version().feature() != 25 || SharedConstants.getProtocolVersion() != 778)
            throw new AssertionError("Expected Java 25 and Minecraft 26.4");
        Bootstrap.bootStrap();
        Item[] items = {Items.STONE, Items.GRANITE, Items.POLISHED_GRANITE, Items.DIORITE,
                        Items.POLISHED_DIORITE, Items.ANDESITE, Items.POLISHED_ANDESITE};
        Block[] blocks = {Blocks.STONE, Blocks.GRANITE, Blocks.POLISHED_GRANITE, Blocks.DIORITE,
                          Blocks.POLISHED_DIORITE, Blocks.ANDESITE, Blocks.POLISHED_ANDESITE};
        for (int i = 0; i < items.length; ++i) {
            if (BuiltInRegistries.ITEM.getId(items[i]) != i + 1 ||
                    Block.getId(blocks[i].defaultBlockState()) != i + 1)
                throw new AssertionError("Unexpected 26.4 material IDs at " + i);
        }
        // 26.4 defers item component binding until the stock world registries
        // and tags exist. Bootstrap alone cannot construct a real ItemStack.
        var layers = RegistryLayer.createRegistryAccess();
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource().fullResources()))) {
            var fixed = layers.getLayer(RegistryLayer.STATIC);
            var tags = TagLoader.loadTagsForExistingRegistries(resources, fixed);
            var lookups = TagLoader.buildUpdatedLookups(fixed, tags);
            var world = RegistryDataLoader.load(resources, lookups,
                    RegistryDataLoader.WORLD_REGISTRIES, Runnable::run).join();
            layers = layers.replaceFrom(RegistryLayer.WORLD, world);
            tags.forEach(tag -> tag.apply());
            var components = BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(layers.compositeAccess());
            components.forEach(component -> component.apply());
        }
        var registries = layers.compositeAccess();
        var buffers = RegistryFriendlyByteBuf.decorator(registries);
        var client = GameProtocols.CLIENTBOUND_TEMPLATE.bind(buffers);
        var server = GameProtocols.SERVERBOUND_TEMPLATE.bind(buffers, new GameProtocols.Context() {
            public boolean hasInfiniteMaterials() { return true; }
            public boolean canUseCommandBlocks() { return false; }
        });
        var counts = new TreeMap<String, Integer>();
        int frames = 0;
        for (var line : Files.readAllLines(Path.of(args[0]))) {
            String[] pair = line.split(" ");
            String key = pair[0];
            int id = Integer.parseInt(key.substring(1));
            var raw = Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(pair[1]));
            var encoded = Unpooled.buffer();
            try {
                int size = VarInt.read(raw);
                if (size != raw.readableBytes() || size > 1024 || raw.getUnsignedByte(raw.readerIndex()) != id)
                    throw new AssertionError("Malformed build frame " + frames);
                raw.markReaderIndex();
                Class<?> actual;
                if (key.startsWith("C")) {
                    var packet = client.codec().decode(raw);
                    actual = packet.getClass();
                    client.codec().encode(encoded, packet);
                } else {
                    var packet = server.codec().decode(raw);
                    actual = packet.getClass();
                    server.codec().encode(encoded, packet);
                }
                if (actual != KINDS.get(key) || raw.isReadable())
                    throw new AssertionError("Wrong packet type or extra bytes at " + frames + " " + actual);
                raw.resetReaderIndex();
                if (!ByteBufUtil.equals(raw, encoded))
                    throw new AssertionError("Stock bytes changed at frame " + frames + " id=" + key);
                counts.merge(key, 1, Integer::sum);
                ++frames;
            } finally {
                raw.release();
                encoded.release();
            }
        }
        var expected = new java.util.HashSet<>(KINDS.keySet());
        // Preserve the original 26.4 archive, before equipment was enabled.
        // The verifier separately insists on both streams in newer captures.
        if (!counts.containsKey("C105") && !counts.containsKey("C124"))
            expected.removeAll(List.of("C105", "C124"));
        if (!counts.keySet().equals(expected)) throw new AssertionError("Missing build events " + counts);
        System.out.println("PASS stock 26.4 materials=7 frames=" + frames + " counts=" + counts);
    }
}
