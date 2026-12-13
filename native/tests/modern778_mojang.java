import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.UUID;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.login.ClientboundApplyOptionsPacket;
import net.minecraft.network.protocol.login.ClientboundKeyPacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.ClientboundSetupCompressionPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.network.protocol.login.ServerboundOptionsAppliedPacket;

// Uses the actual LOGIN dispatch codecs and their VarInt21 framer in memory.
final class Modern778Mojang extends Varint21LengthFieldPrepender {
    private final StringBuilder fixture = new StringBuilder();

    private <T extends PacketListener> void record(String name, ProtocolInfo<T> protocol,
                                                   Packet<? super T> packet) {
        ByteBuf body = Unpooled.buffer();
        ByteBuf frame = Unpooled.buffer();
        try {
            protocol.codec().encode(body, packet);
            encode(null, body, frame);
            Packet<? super T> decoded = protocol.codec().decode(body);
            if (body.isReadable() || decoded.type() != packet.type()) {
                throw new AssertionError(name);
            }
            fixture.append(name).append(' ').append(ByteBufUtil.hexDump(frame)).append('\n');
        } finally {
            frame.release();
            body.release();
        }
    }

    public static void main(String[] args) throws Exception {
        var generator = new Modern778Mojang();
        var serverbound = LoginProtocols.SERVERBOUND;
        var clientbound = LoginProtocols.CLIENTBOUND;
        var profileId = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        var sessionId = UUID.fromString("ffeeddcc-bbaa-9988-7766-554433221100");
        generator.record("start", serverbound, new ServerboundHelloPacket("Codec778", profileId));
        generator.record("start_utf16_limit", serverbound,
                new ServerboundHelloPacket("\u540d".repeat(14) + "\uD83D\uDE42", profileId));
        generator.record("login_acknowledged", serverbound, ServerboundLoginAcknowledgedPacket.INSTANCE);
        generator.record("options_applied", serverbound, ServerboundOptionsAppliedPacket.INSTANCE);

        // Fixed X25519 public datum, using the public key from RFC 7748 section 6.1.
        var der = HexFormat.of().parseHex("302a300506032b656e032100"
                + "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a");
        var publicKey = KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(der));
        generator.record("key_authenticate", clientbound,
                new ClientboundKeyPacket(0xFEDCBA9876543210L, "server", publicKey, true));
        generator.record("key_no_authentication", clientbound,
                new ClientboundKeyPacket(0xFEDCBA9876543210L, "", publicKey, false));

        var properties = new PropertyMap(ImmutableMultimap.<String, Property>builder()
                .put("textures", new Property("textures", "offline-value", "offline-signature"))
                .put("textures", new Property("textures", "unsigned", null))
                .put("cosmetic", new Property("cosmetic", "\u96ea", ""))
                .build());
        generator.record("success", clientbound, new ClientboundLoginFinishedPacket(
                new GameProfile(profileId, "Codec778", properties), sessionId, (byte) 0x83));
        generator.record("success_empty_properties", clientbound, new ClientboundLoginFinishedPacket(
                new GameProfile(profileId, "Codec778"), sessionId, (byte) 0));
        generator.record("set_compression", clientbound, new ClientboundSetupCompressionPacket(256));
        generator.record("set_compression_negative", clientbound, new ClientboundSetupCompressionPacket(-1));
        generator.record("apply_options", clientbound, new ClientboundApplyOptionsPacket((byte) 0x81));
        Files.writeString(Path.of(args[0]), generator.fixture);
    }
}
