package com.mcchajian.rt.inventory;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.EndGateway;
import static com.mcchajian.rt.inventory.Nbt.*;

final class EndGatewayState extends NbtTileState implements EndGateway {
    private static final String EXIT = "exit_portal";
    private static final String EXACT = "ExactTeleport";
    private static final String AGE = "Age";
    static final Codec CODEC = new Codec("end_gateway", NativeBridge::worldEndGateway,
            NativeBridge::worldWriteEndGateway, doc ->
            (doc.get(AGE) == null || doc.get(AGE) instanceof LongTag) &&
            (doc.get(EXACT) == null || doc.get(EXACT) instanceof ByteTag) &&
            (doc.get(EXIT) == null || doc.get(EXIT) instanceof IntArrayTag exit && exit.value().length == 3),
            EndGatewayState::new);

    static CompoundTag document(byte[] bytes, int x, int y, int z) {
        return CODEC.document(bytes, x, y, z);
    }

    EndGatewayState(World world, int x, int y, int z, int state, boolean snapshot, byte[] raw, CompoundTag doc) {
        super(CODEC, world, x, y, z, state, snapshot, raw, doc);
    }

    @Override public Location getExitLocation() {
        if (!(current().get(EXIT) instanceof IntArrayTag exit)) return null;
        int[] at = exit.value();
        return new Location(isPlaced() ? getWorld() : null, at[0], at[1], at[2]);
    }

    @Override public void setExitLocation(Location dest) {
        if (dest == null) {
            change(EXIT, null);
            return;
        }
        if (dest.getWorld() != (isPlaced() ? getWorld() : null))
            throw new IllegalArgumentException("Cannot set exit location to different world");
        dest.checkFinite();
        change(EXIT, new IntArrayTag(new int[]{dest.getBlockX(), dest.getBlockY(), dest.getBlockZ()}));
    }

    @Override public boolean isExactTeleport() {
        return current().get(EXACT) instanceof ByteTag exact && exact.value() != 0;
    }
    @Override public void setExactTeleport(boolean exact) { change(EXACT, new ByteTag((byte) (exact ? 1 : 0))); }
    @Override public long getAge() { return current().get(AGE) instanceof LongTag age ? age.value() : 0L; }
    @Override public void setAge(long age) { change(AGE, new LongTag(age)); }
}
