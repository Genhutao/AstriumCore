package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import com.mcchajian.rt.player.PlayerDamage;

/**
 * {@code /damage <target> <amount> [cause]} —— 对目标玩家造成真实伤害。
 *
 * <p>Resolve the damage registry key, apply matching game rules, then let Bukkit
 * listeners edit or cancel before committing to the entity pool. Health in the
 * reply comes from that pool, including any listener adjustments.</p>
 *
 * <p>权限：{@code minecraft.command.damage}（默认 OP）。
 */
public final class DamageCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "damage";
    }

    @Override
    public String permission() {
        return "minecraft.command.damage";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/damage <target> <amount> [cause]";
    }

    @Override
    public String description() {
        return "对目标玩家造成真实伤害（entityDamage 池结算）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final Double amount = CommandSupport.parseDouble(args[1]);
        if (amount == null || !(amount.doubleValue() > 0.0d) || !Double.isFinite(amount.doubleValue())) {
            return CommandSupport.error(sender, "Invalid damage amount: " + args[1]
                    + " (expected a positive number)");
        }
        String cause = null;
        DamageType type = DamageType.GENERIC;
        if (args.length == 3) {
            cause = args[2].toLowerCase(Locale.ROOT);
            type = DamageType.getDamageType(cause.startsWith("minecraft:")
                    ? cause.substring("minecraft:".length()) : cause);
            if (type == null) {
                return CommandSupport.error(sender, "Unknown damage cause: " + args[2]);
            }
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[0]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            if (args[0].startsWith("@")) {
                return CommandSupport.error(sender, "No player was found matching " + args[0]);
            }
            return CommandSupport.error(sender, "Player not found: " + args[0]);
        }
        int damaged = 0;
        for (final Player selected : targets) {
            // @s can be a network capture or /execute wrapper; event identity,
            // damage protection and the client health packet all use the live player.
            final Player target = CommandSupport.targetPlayer(selected);
            final double before;
            try {
                before = target.getHealth();
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Unable to read health of " + target.getName()
                        + ": " + ex.getMessage());
                continue;
            }
            try {
                if (!PlayerDamage.command(target, type,
                        amount.doubleValue(), false)) {
                    String reason = PlayerDamage.allowed(type) ? "cancelled or ineffective"
                            : type.getKey() + " disabled by game rules";
                    CommandSupport.error(sender, "Unable to damage " + target.getName() + ": " + reason);
                    continue;
                }
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Unable to damage " + target.getName()
                        + ": " + ex.getMessage());
                continue;
            }
            double after;
            try {
                after = target.getHealth();
            } catch (RuntimeException ex) {
                after = Math.max(0.0d, before - amount.doubleValue());
            }
            // Command damage bypasses the native melee health broadcast.
            // Lethal damage is synchronized by the death/respawn path.
            if (after > 0 && after < before && target instanceof com.mcchajian.rt.bukkit.McPlayer live) {
                live.sendHealthUpdate();
            }
            damaged++;
            final StringBuilder line = new StringBuilder("Damaged ")
                    .append(target.getName()).append(" for ").append(amount.doubleValue())
                    .append(" (health ").append(before).append(" -> ").append(after).append(')');
            if (cause != null) {
                line.append(" [cause=").append(cause).append("]");
            }
            if (after <= 0.0d) {
                line.append(" (killed)");
            }
            CommandSupport.send(sender, line.toString());
        }
        return damaged > 0;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3) {
            return List.of("generic", "magic", "fall", "in_fire", "lava", "drown", "starve");
        }
        return List.of();
    }
}
