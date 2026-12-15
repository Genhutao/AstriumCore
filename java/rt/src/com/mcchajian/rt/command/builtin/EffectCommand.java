package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * {@code /effect give <targets> <effect> [seconds|infinite] [amplifier] [hideParticles]}
 * 与 {@code /effect clear [targets] [effect]} —— 真实状态效果。
 *
 * <p><b>真实数据源 / 效果落地</b>：
 * <ul>
 *   <li>效果类型来自真实注册表 {@link PotionEffectType#values()}（40 项，
 *       {@code getByName} 解析 {@code speed}/{@code minecraft:speed} 等 id）；</li>
 *   <li>{@code give} 写入 {@link Player#addPotionEffect(PotionEffect, boolean)}
 *       （{@code McPlayer}：真实 ext 侧车效果槽 + 到期 tick + 客户端 0x82/0x4C 同步）；
 *       时长/放大倍率/粒子参数按 vanilla 换算（非瞬时：秒 × 20，默认 30 秒；
 *       {@code infinite} → 无限；amplifier 0..255；hideParticles 反转 showParticles）；</li>
 *   <li>{@code clear} 走 {@link Player#clearActivePotionEffects()} /
 *       {@link Player#removePotionEffect(PotionEffectType)}（真实释放效果槽 → 0x4C）。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：2 个瞬时效果（{@code instant_health}/{@code instant_damage}）在
 * 本运行时的效果模型里没有瞬时结算（{@code McPlayer.addPotionEffect} 明确拒绝），
 * 这里明确报错，不伪装已生效；持续性效果的状态/到期/客户端同步是真实的，但服务端
 * 属性玩法（移速/回血/伤害加成等）由各自玩法子系统决定，不在本命令伪造。
 *
 * <p>权限：{@code minecraft.command.effect}（默认 OP；vanilla 权限等级 2）。
 */
public final class EffectCommand implements BuiltinCommand {

    private static final int DEFAULT_SECONDS = 30;

    @Override
    public String name() {
        return "effect";
    }

    @Override
    public String permission() {
        return "minecraft.command.effect";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/effect <give|clear> <targets> [effect] [seconds|infinite] [amplifier] [hideParticles]";
    }

    @Override
    public String description() {
        return "给予/清除状态效果（真实 potion 效果槽 + 客户端同步）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        if ("give".equals(action)) {
            return give(sender, args);
        }
        if ("clear".equals(action)) {
            return clear(sender, args);
        }
        return CommandSupport.error(sender, "Unknown effect action: " + args[0]
                + " (expected give|clear)");
    }

    private boolean give(final CommandSender sender, final String[] args) {
        if (args.length < 3 || args.length > 6) {
            return CommandSupport.usage(sender, this);
        }
        final PotionEffectType type = resolveType(args[2]);
        if (type == null) {
            return CommandSupport.error(sender, "Unknown effect: " + args[2]);
        }
        if (type.isInstant()) {
            return CommandSupport.error(sender, "Unable to apply instant effect " + effectName(type)
                    + ": no live instant-effect settlement in this runtime "
                    + "(McPlayer rejects instant potion effects; not faking success)");
        }
        int durationTicks = DEFAULT_SECONDS * 20;
        if (args.length >= 4) {
            if ("infinite".equalsIgnoreCase(args[3])) {
                durationTicks = PotionEffect.INFINITE_DURATION;
            } else {
                final Integer seconds = CommandSupport.parseInt(args[3]);
                if (seconds == null || seconds.intValue() < 1 || seconds.intValue() > 1_000_000) {
                    return CommandSupport.error(sender, "Invalid duration: " + args[3]
                            + " (expected seconds 1..1000000 or 'infinite')");
                }
                durationTicks = seconds.intValue() * 20;
            }
        }
        int amplifier = 0;
        if (args.length >= 5) {
            final Integer parsed = CommandSupport.parseInt(args[4]);
            if (parsed == null || parsed.intValue() < 0 || parsed.intValue() > 255) {
                return CommandSupport.error(sender, "Invalid amplifier: " + args[4]
                        + " (expected 0..255)");
            }
            amplifier = parsed.intValue();
        }
        boolean hideParticles = false;
        if (args.length == 6) {
            if ("true".equalsIgnoreCase(args[5])) {
                hideParticles = true;
            } else if ("false".equalsIgnoreCase(args[5])) {
                hideParticles = false;
            } else {
                return CommandSupport.error(sender, "Expected true or false for hideParticles: "
                        + args[5]);
            }
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[1]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "Player not found: " + args[1]);
        }
        final boolean showParticles = !hideParticles;
        int applied = 0;
        String failureDetail = null;
        for (final Player target : targets) {
            final PotionEffect effect = new PotionEffect(type, durationTicks, amplifier,
                    false, showParticles, true);
            try {
                if (target.addPotionEffect(effect, true)) {
                    applied++;
                }
            } catch (RuntimeException ex) {
                failureDetail = ex.getMessage();
            }
        }
        if (applied == 0) {
            return CommandSupport.error(sender, "Unable to apply this effect "
                    + "(target is either immune to effects, or has something stronger)"
                    + (failureDetail == null ? "" : " [" + failureDetail + "]"));
        }
        if (targets.size() == 1) {
            CommandSupport.send(sender, "Applied effect " + effectName(type) + " to "
                    + targets.get(0).getName());
        } else {
            CommandSupport.send(sender, "Applied effect " + effectName(type) + " to "
                    + applied + " targets");
        }
        return true;
    }

    private boolean clear(final CommandSender sender, final String[] args) {
        if (args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final List<Player> targets;
        if (args.length == 1) {
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /effect clear from the console.");
            }
            targets = List.of(self);
        } else {
            try {
                targets = CommandSupport.playerTargets(sender, args[1]);
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
            if (targets.isEmpty()) {
                return CommandSupport.error(sender, "Player not found: " + args[1]);
            }
        }
        if (args.length == 3) {
            final PotionEffectType type = resolveType(args[2]);
            if (type == null) {
                return CommandSupport.error(sender, "Unknown effect: " + args[2]);
            }
            int removed = 0;
            for (final Player target : targets) {
                if (target.hasPotionEffect(type)) {
                    target.removePotionEffect(type);
                    removed++;
                }
            }
            if (removed == 0) {
                return CommandSupport.error(sender, "Target doesn't have the requested effect");
            }
            if (targets.size() == 1) {
                CommandSupport.send(sender, "Removed effect " + effectName(type) + " from "
                        + targets.get(0).getName());
            } else {
                CommandSupport.send(sender, "Removed effect " + effectName(type) + " from "
                        + removed + " targets");
            }
            return true;
        }
        int removed = 0;
        for (final Player target : targets) {
            if (target.clearActivePotionEffects()) {
                removed++;
            }
        }
        if (removed == 0) {
            return CommandSupport.error(sender, "Target has no effects to remove");
        }
        if (targets.size() == 1) {
            CommandSupport.send(sender, "Removed every effect from " + targets.get(0).getName());
        } else {
            CommandSupport.send(sender, "Removed every effect from " + removed + " targets");
        }
        return true;
    }

    /** 解析效果 id（接受 {@code speed} / {@code minecraft:speed} / 大写常量名）。 */
    private static PotionEffectType resolveType(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String token = raw.toLowerCase(Locale.ENGLISH);
        if (token.startsWith("minecraft:")) {
            token = token.substring("minecraft:".length());
        }
        try {
            return PotionEffectType.getByName(token);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    /** 真实注册表 id（key path，如 {@code speed}；不编造本地化显示名）。 */
    private static String effectName(final PotionEffectType type) {
        try {
            return type.getKey().getKey();
        } catch (RuntimeException unavailable) {
            return type.getName().toLowerCase(Locale.ENGLISH);
        }
    }

    private static List<String> effectNames() {
        final Set<String> names = new LinkedHashSet<>();
        for (final PotionEffectType type : PotionEffectType.values()) {
            if (type != null) {
                names.add(effectName(type));
            }
        }
        final List<String> out = new ArrayList<>(names);
        out.sort(String::compareTo);
        return out;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return List.of("give", "clear");
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3) {
            return effectNames();
        }
        if (args.length == 4 && "give".equalsIgnoreCase(args[0])) {
            return List.of("infinite");
        }
        if (args.length == 6 && "give".equalsIgnoreCase(args[0])) {
            return List.of("true", "false");
        }
        return List.of();
    }
}
