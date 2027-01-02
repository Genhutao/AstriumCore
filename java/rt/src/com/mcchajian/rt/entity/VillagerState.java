package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McWorld;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Villager;

/** Immutable, revision-bound native merchant snapshot. Offer contents are copied lazily. */
public final class VillagerState {
    public static final int MAX_BOOK_BYTES = 256 * 1024;
    private final int dimension, wire;
    private final long revision;
    private final UUID uuid;
    private final Villager.Type type;
    private final Villager.Profession profession;
    private final int level, experience, restocks;

    private VillagerState(int dimension, int wire, long[] row) {
        this.dimension = dimension;
        this.wire = wire;
        revision = row[0];
        uuid = new UUID(row[1],row[2]);
        type = Keys.TYPES[(int)row[3]];
        profession = Keys.JOBS[(int)row[4]];
        level = (int)row[5];
        experience = (int)row[6];
        restocks = (int)row[7];
    }

    private VillagerState(VillagerState original, long revision, int level, int experience, int restocks) {
        this.dimension = original.dimension;
        this.wire = original.wire;
        this.uuid = original.uuid;
        this.type = original.type;
        this.profession = original.profession;
        this.revision = revision;
        this.level = level;
        this.experience = experience;
        this.restocks = restocks;
    }

    private static final class Keys {
        static final Villager.Type[] TYPES = Villager.Type.values();
        static final Villager.Profession[] JOBS = Villager.Profession.values();
    }

    static VillagerState read(int dimension, int wire) {
        MobViews.requirePrimary();
        long[] row = NativeBridge.villagerInfo(dimension,wire);
        return row == null ? null : new VillagerState(dimension,wire,row);
    }

    /** Null if this instance has disappeared, changed identity or left this world. */
    public static VillagerState read(Villager villager) {
        Objects.requireNonNull(villager,"villager");
        if (!(villager.getWorld() instanceof McWorld world)) return null;
        var state = read(world.dimensionId(),villager.getEntityId());
        return state != null && state.uuid.equals(villager.getUniqueId()) ? state : null;
    }

    /** A transient menu association. A closed menu must release it with zero. */
    public static boolean trading(Villager villager, int playerWire) {
        if (playerWire < 0) throw new IllegalArgumentException("Invalid trading player");
        var state = read(villager);
        return state != null && NativeBridge.villagerTrading(state.dimension,state.wire,playerWire);
    }

    public long revision() { return revision; }
    public UUID uuid() { return uuid; }
    public Villager.Type type() { return type; }
    public Villager.Profession profession() { return profession; }
    public int level() { return level; }
    public int experience() { return experience; }
    public int restocks() { return restocks; }

    /** A fresh copy, empty before the first trade setup, or null on a stale read. */
    public byte[] book() {
        MobViews.requirePrimary();
        return NativeBridge.villagerBook(dimension,wire,revision);
    }

    /**
     * Commits the complete trade update only if this exact revision is still live.
     * A null payload retains the previous book. An empty payload clears it.
     * Read another snapshot after success. Conflicts return false without writes.
     */
    public boolean apply(int level, int experience, int restocks, byte[] book) {
        return apply(type,profession,level,experience,restocks,book);
    }

    /** Returns the exact state just committed, without resolving the actor a second time. */
    public VillagerState commit(int level, int experience, int restocks, byte[] book) {
        long next = write(type,profession,level,experience,restocks,book);
        return next == 0 ? null : new VillagerState(this,next,level,experience,restocks);
    }

    boolean apply(Villager.Type appearance, Villager.Profession job, int level, int xp, int restocks, byte[] book) {
        return write(appearance,job,level,xp,restocks,book) != 0;
    }

    private long write(Villager.Type appearance, Villager.Profession job, int level, int xp, int restocks, byte[] book) {
        MobViews.requirePrimary();
        if (level < 1 || level > 5 || xp < 0 || restocks < 0 || (book != null && book.length > MAX_BOOK_BYTES))
            throw new IllegalArgumentException("Invalid villager level, experience, restocks or trade payload");
        if (appearance == null || appearance.ordinal() < 0 || appearance.ordinal() >= Keys.TYPES.length ||
                Keys.TYPES[appearance.ordinal()] != appearance || job == null || job.ordinal() < 0 ||
                job.ordinal() >= Keys.JOBS.length || Keys.JOBS[job.ordinal()] != job)
            throw new IllegalArgumentException("Unknown villager type or profession");
        return NativeBridge.villagerEdit(dimension,wire,revision,appearance.ordinal(),job.ordinal(),level,xp,restocks,book);
    }
}
