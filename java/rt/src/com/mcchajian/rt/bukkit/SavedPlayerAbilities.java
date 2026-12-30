package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.bukkit.PlayerAbilities.State;
import com.mcchajian.rt.inventory.Nbt;
import org.bukkit.GameMode;

import java.util.Arrays;

/** Preserve an existing named abilities compound and edit only known fields. */
final class SavedPlayerAbilities {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final String ROOT = "abilities";
    private final State initial;
    private final Nbt.CompoundTag original;
    private final boolean absent;
    private boolean issued;

    private SavedPlayerAbilities(State initial, Nbt.CompoundTag original, boolean absent) {
        this.initial = initial;
        this.original = original;
        this.absent = absent;
    }

    State initial() { return initial; }

    private static float speed(Nbt.CompoundTag root, String key, float fallback) {
        var tag = root.get(key);
        if (tag == null) return fallback;
        if (tag instanceof Nbt.FloatTag number && Float.isFinite(number.value())
                && Math.abs(number.value()) <= .5f) return number.value() * 2;
        throw new IllegalArgumentException("Invalid ability speed");
    }

    private static boolean bit(Nbt.CompoundTag root, String key) {
        var tag = root.get(key);
        if (tag == null) return false;
        if (tag instanceof Nbt.ByteTag number && (number.value() == 0 || number.value() == 1)) {
            return number.value() == 1;
        }
        throw new IllegalArgumentException("Invalid ability flag");
    }

    static SavedPlayerAbilities read(byte[] bytes, State joining) {
        if (bytes == null || bytes.length > MAX_BYTES) return null;
        if (bytes.length == 0) return new SavedPlayerAbilities(joining, new Nbt.CompoundTag(), true);
        try {
            var tag = Nbt.fromBoundedBytes(bytes, true, MAX_BYTES, 64, 65536);
            if (!(tag instanceof Nbt.CompoundTag root) ||
                    !Arrays.equals(bytes, Nbt.toNamedBytes(root, ROOT))) return null;
            // Paper reads abilities before applying the authoritative game mode.
            // Saved booleans cannot grant build, invulnerability or flight permission.
            bit(root, "invulnerable");
            bit(root, "mayfly");
            bit(root, "instabuild");
            bit(root, "mayBuild");
            State restored = new State(joining.mode(), joining.allow(), bit(root, "flying"),
                    speed(root, "flySpeed", joining.flySpeed()), speed(root, "walkSpeed", joining.walkSpeed()))
                    .forMode(joining.mode());
            return new SavedPlayerAbilities(restored, root, false);
        } catch (IllegalArgumentException | java.io.UncheckedIOException invalid) {
            return null;
        }
    }

    private static byte value(boolean flag) { return flag ? (byte) 1 : 0; }

    // Both saveData and disconnect can request a snapshot. Until the first
    // change, never materialize an absent root or normalize an existing one.
    // Later snapshots must also handle a revert after an earlier saveData.
    synchronized byte[] write(State live) {
        if (initial.equals(live)) {
            if (!issued) return null;
            return absent ? new byte[0] : Nbt.toNamedBytes(original, ROOT);
        }
        Nbt.CompoundTag root = new Nbt.CompoundTag();
        root.entries().putAll(original.entries());
        boolean creative = live.mode() == GameMode.CREATIVE;
        root.put("walkSpeed", new Nbt.FloatTag(live.walkSpeed() * .5f));
        root.put("flySpeed", new Nbt.FloatTag(live.flySpeed() * .5f));
        root.putByte("instabuild", value(creative));
        root.putByte("flying", value(live.flying()));
        root.putByte("mayfly", value(live.allow()));
        root.putByte("invulnerable", value(creative || live.mode() == GameMode.SPECTATOR));
        root.putByte("mayBuild", value(creative || live.mode() == GameMode.SURVIVAL));
        byte[] encoded = Nbt.toNamedBytes(root, ROOT);
        if (encoded.length > MAX_BYTES) return null;
        issued = true;
        return encoded;
    }
}
