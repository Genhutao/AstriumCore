package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.boss.BossRegistry;
import com.mcchajian.rt.boss.McBossBar;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.Collection;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.boss.DragonBattle;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Player;

/** Bukkit view of the native End fight. Only the committed native wire owns the battle. */
public final class McDragonBattle implements DragonBattle {
    private static final EnderDragon.Phase[] PHASES = EnderDragon.Phase.values();
    private final McWorld world;
    private McBossBar bar;
    private long[] state;
    private EnderDragon dragon;
    private int displayed;
    private final java.util.Set<McPlayer> viewers =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    McDragonBattle(McWorld world) { this.world = world; }

    static boolean valid(long[] row) {
        return row != null && row.length >= 7 && row[0] >= 0 && row[0] <= Integer.MAX_VALUE
                && (row[1] == 0 || row[1] == 1) && (row[2] == 0 || row[2] == 1)
                && (row[0] == 0 || (row[6] >= 0 && row[6] < PHASES.length));
    }

    /** Read on demand so a death or spawn callback observes the current transaction. */
    boolean read() {
        McWorld.requireEntityThread();
        if (BukkitBridge.world(2) != world) return false;
        try {
            state = NativeBridge.endDragonBattle();
        } catch (UnsatisfiedLinkError legacyHost) {
            state = null;
        }
        if (state != null && !valid(state)) throw new IllegalStateException("Invalid End battle snapshot");
        if (dragon != null && (state == null || state[0] != dragon.getEntityId())) dragon = null;
        return state != null;
    }

    public static McDragonBattle of(EnderDragon target) {
        if (!(target.getWorld() instanceof McWorld world) || world.dimensionId() != 2) return null;
        var battle = world.dragonController();
        return battle.read() && battle.state[0] == target.getEntityId() ? battle : null;
    }

    public static EnderDragon.Phase phaseOf(EnderDragon target) {
        var battle = of(target);
        return battle == null ? EnderDragon.Phase.HOVER : PHASES[(int)battle.state[6]];
    }

    private EnderDragon resolve() {
        if (state == null || state[0] == 0) return null;
        // A retained handle samples the shared entity pool, including slot identity, without JNI.
        if (dragon == null || dragon.getHealth() <= 0) {
            var found = MobViews.byUuid(world, WireEntityUuid.MOB.encode((int)state[0]));
            dragon = found instanceof EnderDragon loaded ? loaded : null;
        }
        return dragon;
    }

    @Override public EnderDragon getEnderDragon() { return read() ? resolve() : null; }

    static McBossBar newBar() {
        McBossBar bar = (McBossBar)BossRegistry.instance().create("Ender Dragon", BarColor.PINK,
                BarStyle.SOLID, BarFlag.PLAY_BOSS_MUSIC, BarFlag.CREATE_FOG);
        bar.title(Component.translatable("entity.minecraft.ender_dragon"));
        bar.setVisible(false);
        bar.setProgress(0);
        return bar;
    }

    @Override public BossBar getBossBar() {
        McWorld.requireEntityThread();
        if (bar == null) bar = newBar();
        return bar;
    }

    static boolean withinRange(double x, double y, double z) {
        double dy = y - 128;
        return x * x + dy * dy + z * z <= 192 * 192;
    }

    private void collect(McPlayer player) {
        if (player != null && player.isOnline() && !player.isDead()
                && withinRange(player.getX(), player.getY(), player.getZ())) viewers.add(player);
    }

    private void hide() {
        if (bar != null) {
            bar.setVisible(false);
            bar.removeAll();
            if (bar.getProgress() != 0) bar.setProgress(0);
        }
        displayed = 0;
    }

    /** The host invokes this on the server thread, including the tick when the last viewer leaves. */
    public static void tick() {
        var level = BukkitBridge.world(2);
        if (level == null) return;
        var battle = level.dragonController();
        EnderDragon active = battle.read() ? battle.resolve() : null;
        if (active == null || active.getHealth() <= 0) {
            battle.hide();
        } else {
            battle.sync(active);
        }
    }

    private void sync(EnderDragon active) {
        int wire = active.getEntityId();
        if (displayed != 0 && displayed != wire) hide();
        displayed = wire;
        BossBar current = getBossBar();
        // Remove former viewers before broadcasting a changed health value. A new
        // viewer receives one ADD containing the new value, never a stale UPDATE.
        try {
            if (state.length == 7) {
                // Older hosts lack the per-tick list. New hosts send a zero sentinel for no viewers.
                for (McPlayer online : PlayerRegistry.online()) if (online.getWorld() == world) collect(online);
            } else {
                for (int i = 7; i < state.length; ++i) {
                    if (state[i] > 0 && state[i] <= Integer.MAX_VALUE) collect(PlayerRegistry.get((int)state[i]));
                }
            }
            for (Player old : current.getPlayers()) if (!viewers.contains(old)) current.removePlayer(old);
            float value = (float)Math.clamp(active.getHealth() / active.getMaxHealth(), 0.0, 1.0);
            if (value != (float)current.getProgress()) current.setProgress(value);
            current.setVisible(true);
            for (McPlayer player : viewers) current.addPlayer(player);
        } finally {
            viewers.clear();
        }
    }

    @Override public Location getEndPortalLocation() {
        if (!read() || state[2] == 0) return null;
        return new Location(world, state[3], state[4], state[5]);
    }

    @Override public boolean hasBeenPreviouslyKilled() {
        if (!read()) throw new IllegalStateException("End battle is no longer available");
        return state[1] != 0;
    }

    // The current host has no crystal respawn sequence or generated gateway slots.
    @Override public RespawnPhase getRespawnPhase() { return RespawnPhase.NONE; }
    @Override public List<EnderCrystal> getRespawnCrystals() { return List.of(); }
    @Override public List<EnderCrystal> getHealingCrystals() { return List.of(); }
    @Override public int getGatewayCount() { return 0; }

    @Override public boolean setRespawnPhase(RespawnPhase phase) {
        if (phase == null || phase == RespawnPhase.NONE) throw new IllegalArgumentException("Invalid respawn phase");
        return false; // No active respawn sequence to advance.
    }

    private static UnsupportedOperationException unsupported(String feature) {
        return new UnsupportedOperationException("No native End battle operation for " + feature);
    }

    @Override public void setPreviouslyKilled(boolean value) { throw unsupported("kill history changes"); }
    @Override public boolean generateEndPortal(boolean withPortals) { throw unsupported("portal generation"); }
    @Override public void initiateRespawn() { throw unsupported("crystal respawn"); }
    @Override public boolean initiateRespawn(Collection<EnderCrystal> crystals) { throw unsupported("crystal respawn"); }
    @Override public void resetCrystals() { throw unsupported("crystal reset"); }
    @Override public boolean spawnNewGateway() { throw unsupported("gateway generation"); }
    @Override public void spawnNewGateway(io.papermc.paper.math.Position position) {
        throw unsupported("gateway generation");
    }
}
