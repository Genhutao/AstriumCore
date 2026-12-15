package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /damage <target> <amount> [cause]} —— 对目标玩家造成真实伤害。
 *
 * <p><b>真实路径</b>：{@link Player#damage(double)} → {@code McEntity.damage} →
 * {@code NativeBridge.entityDamage}（C++ 实体池结算血量/死亡，1 次 JNI）；之后
 * {@link Player#getHealth()} 读回同一份池内存，回执给出 before → after。
 *
 * <p><b>cause 边界</b>：本运行时没有可构造的 {@code DamageType}/{@code DamageSource}
 * 注册表（{@code McPlayer.damage(double, DamageSource)} 也只是转调
 * {@code super.damage(amount)}），因此 cause 仅做 vanilla 名称校验并原样回显，
 * 不会伪造火焰/摔落等来源特有结算；真实效果统一是"扣 amount 血"。
 *
 * <p>权限：{@code minecraft.command.damage}（默认 OP）。
 */
public final class DamageCommand implements BuiltinCommand {

    /** vanilla 1.21 伤害类型名（用于校验；不声称做了来源特有结算）。 */
    private static final Set<String> CAUSES = Set.of(
            "in_fire", "lightning_bolt", "on_fire", "lava", "hot_floor", "in_wall",
            "cramming", "drown", "starve", "cactus", "fall", "fly_into_wall",
            "out_of_world", "generic", "magic", "wither", "dragon_breath", "dry_out",
            "sweet_berry_bush", "freeze", "stalagmite", "outside_border", "generic_kill",
            "sonic_boom", "campfire", "mob_attack", "mob_attack_no_aggro", "player_attack",
            "arrow", "trident", "mob_projectile", "spit", "fireworks", "fireball",
            "unattributed_fireball", "wither_skull", "thrown", "indirect_magic", "thorns",
            "explosion", "player_explosion");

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
        if (args.length == 3) {
            cause = args[2].toLowerCase(Locale.ROOT);
            if (!CAUSES.contains(cause)) {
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
        for (final Player target : targets) {
            final double before;
            try {
                before = target.getHealth();
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Unable to read health of " + target.getName()
                        + ": " + ex.getMessage());
                continue;
            }
            try {
                target.damage(amount.doubleValue());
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
