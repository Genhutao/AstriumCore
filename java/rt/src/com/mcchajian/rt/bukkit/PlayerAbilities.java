package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent.Cause;
import org.bukkit.event.player.PlayerToggleFlightEvent;

/** A single published snapshot feeds Bukkit, the client's abilities and respawns. */
final class PlayerAbilities {
    private static final int INVULNERABLE = 1, FLYING = 2, MAY_FLY = 4, INSTANT_BUILD = 8;
    private static final String SWITCH_PERMISSION = "minecraft.command.gamemode";

    record State(GameMode mode, boolean allow, boolean flying, float flySpeed, float walkSpeed) {
        int flags() {
            int base = switch (mode) {
                case CREATIVE -> INVULNERABLE | INSTANT_BUILD;
                case SPECTATOR -> INVULNERABLE;
                default -> 0;
            };
            return base | (allow ? MAY_FLY : 0) | (flying ? FLYING : 0);
        }

        State forMode(GameMode next) {
            boolean canFly = next == GameMode.CREATIVE || next == GameMode.SPECTATOR;
            boolean inFlight = next == GameMode.SPECTATOR || next == GameMode.CREATIVE && flying;
            return new State(next, canFly, inFlight, flySpeed, walkSpeed);
        }

        // Bukkit exposes twice the native speed. Preserve signed speeds.
        byte[] payload(boolean includeMode) {
            java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(includeMode ? 10 : 9);
            if (includeMode) out.put((byte) mode.getValue());
            return out.put((byte) flags()).putFloat(flySpeed * .5f).putFloat(walkSpeed * .5f).array();
        }
    }

    private final McPlayer owner;
    private volatile State current = new State(GameMode.SURVIVAL, false, false, .1f, .2f);
    private volatile GameMode previous;
    private volatile SavedPlayerAbilities saved;
    private boolean changingMode;

    PlayerAbilities(McPlayer player) { this.owner = player; }
    State state() { return current; }
    GameMode previous() { return previous; }

    /** Login has its own initial packets and must not trigger a change event. */
    void initialize(GameMode mode) {
        current = current.forMode(mode);
    }

    void restore(byte[] data) {
        var parsed = SavedPlayerAbilities.read(data, current);
        if (parsed == null) return;
        current = parsed.initial();
        saved = parsed;
    }

    void reload(SavedPlayerAbilities restored) {
        final var next = restored.initial();
        final var before = current;
        current = next;
        saved = restored;
        if (next.mode() != before.mode()) {
            previous = before.mode();
            Bootstrap.noteGameModeChanged(owner.getNetworkEntityId(), next.mode().getValue());
            owner.sendGameModeSync(next);
        } else {
            owner.sendPlayerAbilities(next);
        }
        if (next.walkSpeed() != before.walkSpeed()) {
            var speed = owner.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED);
            if (speed != null) speed.setBaseValue(next.walkSpeed() * .5f);
        }
    }

    byte[] saved() {
        final var source = saved;
        return source == null ? null : source.write(current);
    }

    private void publish(State state) {
        current = state;
        owner.sendPlayerAbilities(state);
    }

    void allow(boolean enabled) {
        State old = current;
        publish(new State(old.mode, enabled, enabled && old.flying, old.flySpeed, old.walkSpeed));
    }

    void fly(boolean value) {
        State old = current;
        if (value && !old.allow) throw new IllegalArgumentException("Player is not allowed to fly");
        if (value != old.flying) publish(new State(old.mode, old.allow, value, old.flySpeed, old.walkSpeed));
    }

    void speed(float value, boolean air) {
        if (!Float.isFinite(value) || value < -1 || value > 1) {
            throw new IllegalArgumentException("Speed must be between -1 and 1");
        }
        State old = current;
        publish(new State(old.mode, old.allow, old.flying, air ? value : old.flySpeed, air ? old.walkSpeed : value));
        if (!air) {
            var speed = owner.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED);
            if (speed != null) speed.setBaseValue(value * .5f);
        }
    }

    private boolean active(long expires) {
        int id = owner.getNetworkEntityId();
        return (expires == 0 || System.nanoTime() - expires < 0) && (id <= 0 ||
                PlayerRegistry.get(id) == owner && !PlayerTeleports.transferring(owner));
    }

    boolean mode(GameMode next, Cause cause, CommandSender issuer, long expires) {
        if (next == null) throw new IllegalArgumentException("Missing game mode");
        boolean switcher = cause == Cause.GAMEMODE_SWITCHER;
        if (changingMode || !active(expires) || switcher && !owner.hasPermission(SWITCH_PERMISSION)) return false;
        State before = current;
        if (before.mode == next) return true;
        changingMode = true;
        try {
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null && PlayerGameModeChangeEvent.getHandlerList().getRegisteredListeners().length != 0) {
                var event = new PlayerGameModeChangeEvent(owner, next, cause, null);
                plugins.call(event);
                if (!active(expires)) return false;
                if (event.isCancelled()) {
                    if (issuer != null && event.cancelMessage() != null) issuer.sendMessage(event.cancelMessage());
                    return false;
                }
                // Permission can be revoked by the same event, including a de-op.
                if (switcher && !owner.hasPermission(SWITCH_PERMISSION)) return false;
            }
            previous = before.mode;
            State updated = current.forMode(next);
            current = updated;
            int id = owner.getNetworkEntityId();
            if (id > 0) {
                Bootstrap.noteGameModeChanged(id, next.getValue());
                owner.sendGameModeSync(updated);
            }
            return true;
        } finally {
            changingMode = false;
        }
    }

    /** Client requests can change only the flying bit or use the permission-gated mode switcher. */
    void request(int action, long expires) {
        if (!active(expires) || owner.isDead()) return;
        if (action >= 2 && action <= 5) {
            mode(gameMode(action - 2), Cause.GAMEMODE_SWITCHER, owner, expires);
            return;
        }
        if (action != 0 && action != 1) return;
        boolean requested = action == 1;
        State before = current;
        if (!before.allow || before.flying == requested) return;
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && PlayerToggleFlightEvent.getHandlerList().getRegisteredListeners().length != 0) {
            var event = new PlayerToggleFlightEvent(owner, requested);
            plugins.call(event);
            // A listener can directly replace the mode, revoke flight or send the player away.
            if (!active(expires) || owner.isDead()) return;
            State after = current;
            if (event.isCancelled() || after.mode != before.mode || !after.allow || after.flying != before.flying) {
                if (after == before) owner.sendPlayerAbilities(after);
                return;
            }
        }
        fly(requested);
    }

    static GameMode gameMode(int id) {
        return switch (id) {
            case 1 -> GameMode.CREATIVE;
            case 2 -> GameMode.ADVENTURE;
            case 3 -> GameMode.SPECTATOR;
            default -> GameMode.SURVIVAL;
        };
    }
}
