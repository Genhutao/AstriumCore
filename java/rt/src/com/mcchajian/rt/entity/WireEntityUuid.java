package com.mcchajian.rt.entity;

import java.util.UUID;

/** Strict two-way mapping for synthetic UUID families sent by Add Entity. */
public enum WireEntityUuid {
    ITEM(0x4d43495400003000L),
    EXPERIENCE_ORB(0x4d43585000003000L),
    MOB(0x4d434d4f42534000L),
    END_CRYSTAL(0x4d43435259534000L),
    ITEM_FRAME(0x4d434652414d4000L),
    FIREBALL(0x4d43464952454000L),
    FIREWORK_ROCKET(0x4d43524f434b4000L),
    FISHING_BOBBER(0x4d43464953484000L);

    private final long prefix;

    WireEntityUuid(long prefix) { this.prefix = prefix; }

    private boolean usesSplitId() { return this != ITEM && this != EXPERIENCE_ORB; }

    private long most(int id) {
        return prefix | (usesSplitId() ? (id >>> 16) & 0xfff : id & 0xffff0fffL);
    }

    private long least(int id) {
        if (!usesSplitId()) return 0x8000000000495445L | ((long) id << 24);
        // UUID version and variant occupy six ID bits. The host stores those
        // bits in byte 14 to preserve existing IDs as the counter grows.
        return 0x80006d6f62730001L | ((long) (id & 0x3fff) << 48)
                | ((long) (((id >>> 24) & 0xf0) | ((id >>> 14) & 3)) << 8);
    }

    public UUID encode(int id) {
        return new UUID(most(id), least(id));
    }

    /** Reject zero (synthetic mending), other entity families and malformed aliases. */
    public int decode(UUID uuid) {
        if (uuid == null) return 0;
        long hi = uuid.getMostSignificantBits(), lo = uuid.getLeastSignificantBits();
        if ((hi >>> 32) != (prefix >>> 32)) return 0;
        int id = usesSplitId()
                ? ((int) (hi & 0xfff) << 16) | ((int) (lo >>> 48) & 0x3fff)
                    | ((int) (lo >>> 8) & 3) << 14 | ((int) (lo >>> 8) & 0xf0) << 24
                : (int) (lo >>> 24);
        return id > 0 && most(id) == hi && least(id) == lo ? id : 0;
    }
}
