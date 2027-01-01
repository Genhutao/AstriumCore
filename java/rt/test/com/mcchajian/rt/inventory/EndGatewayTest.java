package com.mcchajian.rt.inventory;

import com.destroystokyo.paper.event.player.PlayerTeleportEndGatewayEvent;
import com.mcchajian.rt.bukkit.McWorld;
import java.util.Arrays;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.EndGateway;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Isolated decoding and API contracts. The live Paper probe covers stale writes and reloading. */
public final class EndGatewayTest {
    private static final NamespacedKey KEY = new NamespacedKey("probe", "kept");

    private static void check(boolean ok, String error) {
        if (!ok) throw new AssertionError(error);
    }

    private static CompoundTag example() {
        return new CompoundTag().putString("id", "minecraft:end_gateway").putInt("x", -31)
                .putInt("y", 76).putInt("z", 72).put("Age", new LongTag(4294967301L))
                .put("exit_portal", new IntArrayTag(new int[]{19, 88, -71}))
                .putByte("ExactTeleport", (byte) 1).put("opaque", new LongArrayTag(new long[]{-1, 13}))
                .put("PublicBukkitValues", new CompoundTag().putString("probe:kept", "value"));
    }

    private static CompoundTag decode(byte[] bytes) {
        return EndGatewayState.document(bytes, -31, 76, 72);
    }

    private static void reject(CompoundTag value) {
        check(decode(toNamedBytes(value, "")) == null, "malformed document accepted");
    }

    private static void documents() {
        byte[] raw = toNamedBytes(example(), "");
        var decoded = decode(raw);
        check(decoded != null && Arrays.equals(raw, McPersistentDataContainer.encodeStored(decoded, "")),
                "disk NBT and opaque tag");
        check(decode(null) == null && decode(toBytes(example())) == null &&
                decode(toNamedBytes(example(), "wrong")) == null, "named root");
        for (int i = 0; i < raw.length; i++)
            check(decode(Arrays.copyOf(raw, i)) == null, "truncated document " + i);
        check(decode(Arrays.copyOf(raw, raw.length + 1)) == null, "trailing bytes");
        check(decode(new byte[(2 << 20) + 1]) == null, "oversize");
        check(decode(toNamedBytes(example().putString("id", "end_gateway"), "")) != null, "legacy id");
        reject(example().putString("id", "minecraft:chest"));
        reject(example().putInt("x", 31));
        reject(example().putInt("y", 78));
        reject(example().putInt("z", 3));
        reject(example().putInt("Age", 41));
        reject(example().putInt("ExactTeleport", 1));
        reject(example().putString("PublicBukkitValues", "not-a-compound"));
        reject(example().put("exit_portal", new IntArrayTag(new int[]{1, 2})));
        reject(example().put("exit_portal", new IntArrayTag(new int[]{1, 2, 3, 4})));
        reject(example().put("exit_portal", new CompoundTag()));
        var defaults = new CompoundTag().putString("id", "minecraft:end_gateway")
                .putInt("x", -31).putInt("y", 76).putInt("z", 72);
        var empty = new EndGatewayState(null, -31, 76, 72, 0, true, null, decode(toNamedBytes(defaults, "")));
        check(!empty.isExactTeleport() && empty.getAge() == 0 && empty.getExitLocation() == null,
                "optional fields");
    }

    private static void api() throws ReflectiveOperationException {
        var world = new McWorld();
        var first = new EndGatewayState(world, -31, 76, 72, 0, true, null, example());
        var exit = first.getExitLocation();
        check(exit.getWorld() == world && exit.getBlockX() == 19 && exit.getBlockZ() == -71, "world");
        exit.setX(-5);
        check(first.getExitLocation().getX() == 19, "write-through getter");
        var detached = (EndGateway) first.copy();
        check(detached.isSnapshot() && !detached.isPlaced() && detached.isExactTeleport() &&
                detached.getAge() == 4294967301L && detached.getExitLocation().getWorld() == null,
                "detached state");
        detached.getPersistentDataContainer().remove(KEY);
        check("value".equals(first.getPersistentDataContainer().get(KEY, PersistentDataType.STRING)), "PDC alias");
        detached.setExitLocation(new Location(null, -1.4, 4.9, 0));
        check(detached.getExitLocation().getBlockX() == -2 && detached.getExitLocation().getBlockY() == 4,
                "floor");
        detached.setAge(Long.MAX_VALUE);
        detached.setExactTeleport(false);
        detached.setExitLocation(null);
        check(detached.update() && detached.getAge() == Long.MAX_VALUE && !detached.isExactTeleport() &&
                detached.getExitLocation() == null && first.getAge() == 4294967301L, "optional exit and age");
        try {
            first.setExitLocation(new Location(null, 1, 2, 3));
            throw new AssertionError("detached destination accepted on placed gateway");
        } catch (IllegalArgumentException expected) { }
        try {
            detached.setExitLocation(new Location(null, Double.NaN, 2, 3));
            throw new AssertionError("nonfinite exit");
        } catch (IllegalArgumentException expected) { }
        var event = new PlayerTeleportEndGatewayEvent(null, first.getLocation(), first.getExitLocation(), first);
        check(event.getGateway() == first && event.getCause() == PlayerTeleportEvent.TeleportCause.END_GATEWAY &&
                event.getHandlers() == PlayerTeleportEvent.getHandlerList(), "Paper handler inheritance");
        check(PlayerTeleportEndGatewayEvent.class.getDeclaredMethod("getHandlerList").invoke(null)
                == event.getHandlers(), "dispatchable shared source");
        var replacement = new Location(world, 51.2, 67, 63.2, 30, -5);
        event.setTo(replacement);
        event.setCancelled(true);
        check(event.isCancelled() && event.getTo() == replacement, "cancellable destination");
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        documents();
        api();
        System.out.println("EndGatewayTest passed: bounded disk NBT, deep copies, PDC and Paper event inheritance");
    }
}
