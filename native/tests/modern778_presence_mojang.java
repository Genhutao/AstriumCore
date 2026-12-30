import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.entity.EntityTypes;

/** Check captured peer updates against the local, unmodified 26.4 packet codecs. */
final class Modern778PresenceMojang {
    private static final Map<Integer, Class<?>> KINDS = Map.of(
        0x01, ClientboundAddEntityPacket.class,
        0x24, ClientboundEntityPositionSyncPacket.class,
        0x47, ClientboundPlayerInfoRemovePacket.class,
        0x48, ClientboundPlayerInfoUpdatePacket.class,
        0x4f, ClientboundRemoveEntitiesPacket.class);

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        if (Runtime.version().feature() != 25 || SharedConstants.getProtocolVersion() != 778)
            throw new AssertionError("Expected Java 25 and Minecraft 26.4");
        Bootstrap.bootStrap();
        int player = BuiltInRegistries.ENTITY_TYPE.getId(EntityTypes.PLAYER);
        if (player != 161) throw new AssertionError("Unexpected 26.4 player type " + player);
        var registries = RegistryLayer.createRegistryAccess().getLayer(RegistryLayer.STATIC);
        var protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
        var counts = new HashMap<Integer, Integer>();
        int frames = 0;
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            String[] pair = line.split(" ");
            int id = Integer.parseInt(pair[0]);
            var raw = Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(pair[1]));
            var encoded = Unpooled.buffer();
            try {
                int size = VarInt.read(raw);
                if (size != raw.readableBytes() || size > 128 || raw.getUnsignedByte(raw.readerIndex()) != id)
                    throw new AssertionError("Malformed peer frame " + frames);
                raw.markReaderIndex();
                var decoded = protocol.codec().decode(raw);
                if (decoded.getClass() != KINDS.get(id) || raw.isReadable())
                    throw new AssertionError("Wrong packet type or extra bytes at " + frames);
                protocol.codec().encode(encoded, decoded);
                raw.resetReaderIndex();
                if (!ByteBufUtil.equals(raw, encoded))
                    throw new AssertionError("Stock bytes changed at frame " + frames + " id=" + id);
                counts.merge(id, 1, Integer::sum);
                ++frames;
            } finally {
                raw.release();
                encoded.release();
            }
        }
        if (!counts.keySet().equals(KINDS.keySet())) throw new AssertionError("Missing peer events " + counts);
        System.out.println("PASS stock 26.4 player_type=" + player + " frames=" + frames + " counts=" + counts);
    }
}
