import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.AskServer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization.PackedRegistryEntry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundPostEffectsPacket;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.tags.TagNetworkSerialization.NetworkPayload;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.flag.FeatureFlags;

final class Modern778ConfigMojang extends Varint21LengthFieldPrepender {
    private final StringBuilder fixture = new StringBuilder();

    private <T extends PacketListener> void record(String name, ProtocolInfo<T> protocol,
                                                   Packet<? super T> packet) {
        ByteBuf body = Unpooled.buffer();
        try {
            protocol.codec().encode(body, packet);
            recordFrame(name, body);
            Packet<? super T> decoded = protocol.codec().decode(body);
            if (body.isReadable() || decoded.type() != packet.type()) {
                throw new AssertionError(name);
            }
            ByteBuf reencoded = Unpooled.buffer();
            try {
                protocol.codec().encode(reencoded, decoded);
                body.readerIndex(0);
                if (!ByteBufUtil.equals(body, reencoded)) {
                    throw new AssertionError(name + " did not re-encode to the original bytes");
                }
            } finally {
                reencoded.release();
            }
        } finally {
            body.release();
        }
    }

    private void recordFrame(String name, ByteBuf body) {
        ByteBuf frame = Unpooled.buffer();
        try {
            encode(null, body, frame);
            fixture.append(name).append(' ').append(ByteBufUtil.hexDump(frame)).append('\n');
        } finally {
            frame.release();
        }
    }

    private void recordInformationFallback() {
        ByteBuf body = Unpooled.buffer();
        try {
            var codec = ConfigurationProtocols.SERVERBOUND.codec();
            codec.encode(body, new ServerboundClientInformationPacket(new ClientInformation(
                    "", -128, ChatVisiblity.FULL, true, 255, HumanoidArm.LEFT,
                    false, true, ParticleStatus.ALL)));
            body.writerIndex(3);  // Keep dispatch ID, empty locale length, and signed view byte.
            VarInt.write(body, -1);  // Wrapped to HIDDEN.
            body.writeByte(0x80).writeByte(0xFF);
            VarInt.write(body, 128);  // Defaults to LEFT.
            body.writeByte(0).writeByte(2);
            VarInt.write(body, 130);  // Wrapped to DECREASED.
            recordFrame("information_fallback", body);
            var decoded = (ServerboundClientInformationPacket) codec.decode(body);
            var expected = new ClientInformation("", -128, ChatVisiblity.HIDDEN, true, 255,
                    HumanoidArm.LEFT, false, true, ParticleStatus.DECREASED);
            if (body.isReadable() || !decoded.information().equals(expected)) {
                throw new AssertionError("information_fallback");
            }
        } finally {
            body.release();
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        if (SharedConstants.getProtocolVersion() != 778) {
            throw new AssertionError("Expected protocol 778");
        }
        Bootstrap.bootStrap();
        var generator = new Modern778ConfigMojang();
        var serverbound = ConfigurationProtocols.SERVERBOUND;
        var clientbound = ConfigurationProtocols.CLIENTBOUND;
        var core = BuiltInPackSource.CORE_PACK_INFO;
        var pack = new KnownPack("custom team", "\u96EA\uD83D\uDE42", "");
        var twoPacks = List.of(core, pack);
        generator.record("information", serverbound, new ServerboundClientInformationPacket(
                new ClientInformation("en_us", -7, ChatVisiblity.SYSTEM, false, 0xE5,
                        HumanoidArm.RIGHT, true, false, ParticleStatus.MINIMAL)));
        generator.record("information_locale_limit", serverbound, new ServerboundClientInformationPacket(
                new ClientInformation("\u540D".repeat(14) + "\uD83D\uDE42", 12, ChatVisiblity.FULL,
                        true, 0, HumanoidArm.LEFT, false, true, ParticleStatus.ALL)));
        generator.recordInformationFallback();
        generator.record("serverbound_known_packs", serverbound, new ServerboundSelectKnownPacks(twoPacks));
        generator.record("serverbound_no_packs", serverbound, new ServerboundSelectKnownPacks(List.of()));
        var boundaryPacks = Collections.nCopies(64, new KnownPack("", "", ""));
        generator.record("serverbound_64_packs", serverbound, new ServerboundSelectKnownPacks(boundaryPacks));
        generator.record("serverbound_finish", serverbound, ServerboundFinishConfigurationPacket.INSTANCE);

        generator.record("clientbound_core_pack", clientbound, new ClientboundSelectKnownPacks(List.of(core)));
        generator.record("clientbound_known_packs", clientbound, new ClientboundSelectKnownPacks(twoPacks));
        generator.record("clientbound_no_packs", clientbound, new ClientboundSelectKnownPacks(List.of()));
        var largeOffer = new ArrayList<>(boundaryPacks);
        largeOffer.add(pack);
        generator.record("clientbound_65_packs", clientbound, new ClientboundSelectKnownPacks(largeOffer));
        generator.record("feature_flags", clientbound, new ClientboundUpdateEnabledFeaturesPacket(
                FeatureFlags.REGISTRY.toNames(FeatureFlags.DEFAULT_FLAGS)));
        generator.record("clientbound_finish", clientbound, ClientboundFinishConfigurationPacket.INSTANCE);
        generator.record("disconnect", clientbound,
                new ClientboundDisconnectPacket(Component.literal("Offline \u0000\u96EA\uD83D\uDE42")));
        generator.record("disconnect_empty", clientbound, new ClientboundDisconnectPacket(Component.empty()));

        // These examples document deferred packet contracts without running a connection or loading a world.
        var plains = Identifier.withDefaultNamespace("plains");
        var desert = Identifier.withDefaultNamespace("desert");
        generator.record("registry_shape", clientbound, new ClientboundRegistryDataPacket(Registries.BIOME,
                List.of(new PackedRegistryEntry(plains, Optional.empty()),
                        new PackedRegistryEntry(desert, Optional.of(StringTag.valueOf("codec fixture"))))));
        generator.record("tags_shape", clientbound, new ClientboundUpdateTagsPacket(Map.of(Registries.BIOME,
                new NetworkPayload(Map.of(Identifier.withDefaultNamespace("is_overworld"), IntList.of(0, 130))))));
        var postEffects = new ClientboundPostEffectsPacket(
                List.of(Identifier.withDefaultNamespace("blur"), Identifier.withDefaultNamespace("invert")));
        generator.record("post_effects_shape", clientbound, postEffects);
        var root = new RootCommandNode<Object>();
        root.addChild(LiteralArgumentBuilder.literal("probe").then(
                RequiredArgumentBuilder.argument("name", StringArgument.word())
                        .suggests(AskServer.INSTANCE.toBrigadier()).executes(ctx -> 1)).build());
        var commands = new ClientboundCommandsPacket(root,
                new ClientboundCommandsPacket.NodeInspector<Object>() {
                    public boolean isExecutable(CommandNode<? extends Object> node) {
                        return node.getCommand() != null;
                    }
                    public boolean isRestricted(CommandNode<? extends Object> node) {
                        return false;
                    }
                });
        generator.record("commands_shape", clientbound, commands);
        var play = GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                RegistryFriendlyByteBuf.decorator(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)));
        generator.record("play_commands_shape", play, commands);
        generator.record("play_post_effects_shape", play, postEffects);
        Files.writeString(Path.of(args[0]), generator.fixture);
    }
}
