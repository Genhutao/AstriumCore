package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.Input;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;

/** Raw key snapshots and effective movement can differ after a plugin veto. */
final class PlayerMovement {
    static final int SNEAK = 1, SPRINT = 2, GLIDE = 4, SWIM = 16, GLOW = 64; // bit 8 belongs to the bed session
    private static final int START_GLIDE = 130, WAKE = 131;
    private static final int STOP_SPRINT = 128;
    private static final int START_SPRINT = 129;

    private record Keys(int flags) implements Input {
        @Override public boolean isForward() { return (flags & 1) != 0; }
        @Override public boolean isBackward() { return (flags & 2) != 0; }
        @Override public boolean isLeft() { return (flags & 4) != 0; }
        @Override public boolean isRight() { return (flags & 8) != 0; }
        @Override public boolean isJump() { return (flags & 16) != 0; }
        @Override public boolean isSneak() { return (flags & 32) != 0; }
        @Override public boolean isSprint() { return (flags & 64) != 0; }
    }

    private static final Keys[] KEYS = new Keys[128];
    static {
        for (int i = 0; i < KEYS.length; ++i) KEYS[i] = new Keys(i);
    }

    private final McPlayer owner;
    private volatile Keys input = KEYS[0];
    private volatile int pose;
    private boolean managed;

    PlayerMovement(McPlayer owner) { this.owner = owner; }

    Input input() { return input; }
    boolean sneaking() { return (pose & SNEAK) != 0; }
    boolean sprinting() { return (pose & SPRINT) != 0; }
    boolean gliding() { return (pose & GLIDE) != 0; }
    boolean swimming() { return (pose & SWIM) != 0; }

    boolean needsEvent(int action) {
        if (action == START_GLIDE || action == WAKE) return true; // equipment and collision checks need the host thread
        if (action >= STOP_SPRINT) return PlayerToggleSprintEvent.getHandlerList().getRegisteredListeners().length != 0;
        final Keys prior = input;
        final Keys next = KEYS[action];
        return prior != next && (PlayerInputEvent.getHandlerList().getRegisteredListeners().length != 0 ||
                prior.isSneak() != next.isSneak() &&
                        PlayerToggleSneakEvent.getHandlerList().getRegisteredListeners().length != 0);
    }

    // Called on the main thread for listener work. The no-listener path
    // only publishes immutable input and synchronizes the two effective bits.
    void accept(int action, boolean dispatch, long expires) {
        final int id = owner.getNetworkEntityId();
        if (id <= 0 || PlayerRegistry.get(id) != owner || (dispatch && System.nanoTime() - expires >= 0)) return;
        if (action == WAKE) {
            if (dispatch && owner.isSleeping()) owner.sleep.leave(true, true, false);
            return;
        }
        if (owner.isSleeping()) return;
        if (action == START_GLIDE) {
            if (dispatch) owner.gliding.start(expires);
            return;
        }
        final var manager = dispatch ? BukkitBridge.pluginManager() : null;
        final var world = dispatch ? owner.getWorld() : null;
        final boolean sprint = action >= STOP_SPRINT;
        final Keys prior = input;
        final Keys next = sprint ? prior : KEYS[action];
        if (!sprint && prior == next) return;
        final boolean toggle = sprint || prior.isSneak() != next.isSneak();
        final boolean enabled = sprint ? action == START_SPRINT : next.isSneak();
        boolean allowed = true;
        if (manager != null) {
            if (!sprint) manager.call(new PlayerInputEvent(owner, next));
            if (sprint) {
                var event = new PlayerToggleSprintEvent(owner, enabled);
                manager.call(event);
                allowed = !event.isCancelled();
            } else if (toggle) {
                var event = new PlayerToggleSneakEvent(owner, enabled);
                manager.call(event);
                allowed = !event.isCancelled();
            }
        }
        if (dispatch && (System.nanoTime() - expires >= 0 || PlayerRegistry.get(id) != owner ||
                owner.getWorld() != world || PlayerTeleports.transferring(owner))) return;
        synchronized (this) {
            if (input != prior) return;
            if (toggle && allowed) change(sprint ? SPRINT : SNEAK, enabled, false);
            // The key was pressed even when the resulting crouch was vetoed.
            if (!sprint) input = next;
        }
    }

    synchronized void change(int mask, boolean value, boolean echo) {
        final int bits = value ? pose | mask : pose & ~mask;
        if (bits == pose) return;
        if (((pose ^ bits) & GLIDE) != 0) owner.gliding.reset();
        pose = bits;
        publish(bits, echo);
    }

    synchronized void correctPose() { publish(pose, true); }

    private void publish(int bits, boolean echo) {
        final int id = owner.getNetworkEntityId();
        if (id <= 0 || PlayerRegistry.get(id) != owner) return;
        try {
            managed = NativeBridge.publishPlayerMotion(id, bits, echo);
        } catch (UnsatisfiedLinkError olderHost) {
            managed = false;
        }
    }

    // Older hosts drive sprinting from their survival tick. Once the two
    // states are bound, an older tick sample must never undo a fresh input.
    synchronized void observeSprint(boolean enabled) {
        if (!managed) pose = enabled ? pose | SPRINT : pose & ~SPRINT;
    }

    synchronized void reset() {
        input = KEYS[0];
        change(SNEAK | SPRINT | GLIDE | SWIM, false, false);
    }
}
