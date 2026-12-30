import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gameevent.BlockPositionSource;
import net.minecraft.world.phys.Vec3;

/**
 * Optional protocol-774 reference fixture. Compile against a local Paper 1.21.11
 * test installation, without any AstriumCore classes on the class path.
 */
public final class ParticleCodecFixture {
    public static void main(String[] args) {
        var diagnostics = System.err;
        try {
            check();
        } catch (Throwable failure) {
            failure.printStackTrace(diagnostics);
            System.exit(1);
        }
    }

    private static void check() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var registry = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var particle = org.bukkit.Particle.FLAME.builder();
        System.out.printf("builder count=%d extra=%f force=%b all=%b%n",
                particle.count(), particle.extra(), particle.force(), particle.receivers() == null);
        for (var sound : BuiltInRegistries.SOUND_EVENT) {
            if (sound.getRange(1f) != 16f || sound.getRange(2f) != 32f) {
                System.out.printf("range %s %f %f%n", BuiltInRegistries.SOUND_EVENT.getKey(sound),
                        sound.getRange(1f), sound.getRange(2f));
            }
        }
        var state = Blocks.STONE.defaultBlockState();
        var block = new BlockPositionSource(new BlockPos(-7, 212, 19));
        var cases = new ParticleOptions[] {
            ParticleTypes.FLAME,
            new BlockParticleOption(ParticleTypes.BLOCK, state),
            new BlockParticleOption(ParticleTypes.BLOCK_MARKER, state),
            new BlockParticleOption(ParticleTypes.FALLING_DUST, state),
            new BlockParticleOption(ParticleTypes.DUST_PILLAR, state),
            new BlockParticleOption(ParticleTypes.BLOCK_CRUMBLE, state),
            new DustParticleOptions(0x102030, 1.25f),
            new DustColorTransitionOptions(0x112233, 0x9911cc, 0.5f),
            ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, 0x7f102030),
            ColorParticleOption.create(ParticleTypes.FLASH, 0x7f102030),
            ColorParticleOption.create(ParticleTypes.TINTED_LEAVES, 0x7f102030),
            SpellParticleOption.create(ParticleTypes.EFFECT, 0x7f102030, 0.75f),
            SpellParticleOption.create(ParticleTypes.INSTANT_EFFECT, 0x7f102030, 0.75f),
            PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.25f),
            new SculkChargeParticleOptions(-1.5f),
            new ShriekParticleOption(130),
            new TrailParticleOption(new Vec3(-7.25, 212.5, 19.75), 0x102030, 140),
            new VibrationParticleOption(block, 135),
            new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.APPLE, 2))
        };
        for (ParticleOptions option : cases) {
            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registry);
            try {
                // Paper's outbound item sanitizer needs a live MinecraftServer.
                // Validate an independently assembled slot using the inbound codec.
                if (option instanceof ItemParticleOption) {
                    buf.writeVarInt(BuiltInRegistries.PARTICLE_TYPE.getId(option.getType()));
                    buf.writeVarInt(2);
                    buf.writeVarInt(BuiltInRegistries.ITEM.getId(Items.APPLE));
                    buf.writeByte(0);
                    buf.writeByte(0);
                } else {
                    ParticleTypes.STREAM_CODEC.encode(buf, option);
                }
                String packet = ByteBufUtil.hexDump(buf);
                var decoded = ParticleTypes.STREAM_CODEC.decode(buf);
                if (buf.isReadable() || decoded.getType() != option.getType()) {
                    throw new AssertionError("Reference codec round trip failed");
                }
                if (decoded instanceof ItemParticleOption item && (!item.getItem().is(Items.APPLE)
                        || item.getItem().getCount() != 2)) throw new AssertionError("Decoded item mismatch");
                var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registry);
                var json = ParticleTypes.CODEC.encodeStart(ops, option).getOrThrow();
                System.out.printf("codec %s %s %s%n", BuiltInRegistries.PARTICLE_TYPE.getKey(option.getType()),
                        packet, json);
            } finally {
                buf.release();
            }
        }
        var entityBuf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registry);
        try {
            entityBuf.writeVarInt(BuiltInRegistries.PARTICLE_TYPE.getId(ParticleTypes.VIBRATION));
            entityBuf.writeVarInt(1);
            entityBuf.writeVarInt(300);
            entityBuf.writeFloat(1.5f);
            entityBuf.writeVarInt(135);
            String packet = ByteBufUtil.hexDump(entityBuf);
            var option = ParticleTypes.STREAM_CODEC.decode(entityBuf);
            if (entityBuf.isReadable() || !(option instanceof VibrationParticleOption)) {
                throw new AssertionError("Entity vibration did not decode");
            }
            entityBuf.clear();
            ParticleTypes.STREAM_CODEC.encode(entityBuf, option);
            if (!packet.equals(ByteBufUtil.hexDump(entityBuf))) throw new AssertionError("Entity vibration");
            System.out.printf("codec minecraft:vibration_entity %s%n", packet);
        } finally {
            entityBuf.release();
        }
    }
}
