import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import org.bukkit.Axis;
import org.bukkit.Color;
import org.bukkit.Effect;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.CraftEffect;

/** Optional reference. Use a local 1.21.11 test installation without AstriumCore on the class path. */
public final class WorldEffectCodecFixture {
    public static void main(String[] args) {
        var out = System.out;
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var registry = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var codec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                data -> new RegistryFriendlyByteBuf(data, registry)).codec();
        for (var event : Effect.values()) {
            out.printf("%s %d %s %s %s%n", event.name(), event.getId(), event.getType(),
                    event.getData() == null ? "-" : event.getData().getName(), Effect.getById(event.getId()));
        }
        encode(Effect.RECORD_PLAY, Material.MUSIC_DISC_13, 1309);
        encode(Effect.SMOKE, BlockFace.EAST, 5);
        encode(Effect.STEP_SOUND, Material.STONE, 1);
        encode(Effect.POTION_BREAK, Color.fromRGB(1, 2, 3), 0x010203);
        encode(Effect.ELECTRIC_SPARK, Axis.Z, 2);
        encode(Effect.VAULT_ACTIVATE, true, 1);
        encode(Effect.BONE_MEAL_USE, 42, 42);
        var bytes = Unpooled.buffer();
        try {
            codec.encode(bytes, new ClientboundLevelEventPacket(2000, new BlockPos(-7, 212, 19), 5, false));
            String frame = ByteBufUtil.hexDump(bytes);
            if (!"2d000007d0fffffe40000130d40000000500".equals(frame)) throw new AssertionError(frame);
            out.println("encoded=" + frame);
        } finally {
            bytes.release();
        }
    }

    private static void encode(Effect effect, Object value, int expected) {
        if (!effect.isApplicable(value) || CraftEffect.getDataValue(effect, value) != expected) {
            throw new AssertionError(effect + " " + value);
        }
    }
}
