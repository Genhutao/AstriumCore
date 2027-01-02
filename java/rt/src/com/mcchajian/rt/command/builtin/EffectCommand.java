package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.entity.MobPotionEffects;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPotionEffectEvent.Cause;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * {@code /effect give <targets> <effect> [seconds|infinite] [amplifier] [hideParticles]}
 * 与 {@code /effect clear [targets] [effect]} —— 真实状态效果。
 *
 * <p>Names, UUIDs and selectors share the living-entity query path. A command
 * reports only committed changes, including partial success after event vetoes.
 * Player effects use live player slots. Mobs use the native simulation clock.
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

    private static List<LivingEntity> targets(CommandSender sender, String token) {
        // Select first. A limit on an entity selector applies before /effect
        // filters out items and other entities that cannot receive an effect.
        var result = new ArrayList<LivingEntity>();
        for (var entity : EntityQueries.find(sender, token)) {
            if (entity instanceof LivingEntity living) result.add(living);
        }
        if (result.isEmpty()) {
            String reason = token.startsWith("@e") || token.startsWith("@n") || token.length() == 36
                    ? "No living entity was found: " : "Player not found: ";
            throw new IllegalArgumentException(reason + token);
        }
        return result;
    }

    private boolean give(final CommandSender sender, final String[] args) {
        if (args.length < 3 || args.length > 6) {
            return CommandSupport.usage(sender, this);
        }
        final PotionEffectType type = resolveType(args[2]);
        if (type == null) {
            return CommandSupport.error(sender, "Unknown effect: " + args[2]);
        }
        int durationTicks = type.isInstant() ? 1 : DEFAULT_SECONDS * 20;
        if (args.length >= 4) {
            if ("infinite".equalsIgnoreCase(args[3])) {
                durationTicks = PotionEffect.INFINITE_DURATION;
            } else {
                final Integer seconds = CommandSupport.parseInt(args[3]);
                if (seconds == null || seconds.intValue() < 1 || seconds.intValue() > 1_000_000) {
                    return CommandSupport.error(sender, "Invalid duration: " + args[3]
                            + " (expected seconds 1..1000000 or 'infinite')");
                }
                durationTicks = type.isInstant() ? seconds.intValue() : seconds.intValue() * 20;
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
        final List<LivingEntity> targets;
        try {
            targets = targets(sender, args[1]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        final boolean showParticles = !hideParticles;
        int applied = 0;
        String failureDetail = null;
        final PotionEffect effect = new PotionEffect(type, durationTicks, amplifier,
                false, showParticles, showParticles);
        for (final LivingEntity target : targets) {
            try {
                // Player packets historically keep the status icon when only
                // particles are hidden. Mob timers use the vanilla visibility bits.
                var next = target instanceof Player && hideParticles
                        ? new PotionEffect(type, durationTicks, amplifier, false, false, true) : effect;
                if (MobPotionEffects.give(target, next, Cause.COMMAND)) {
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
        CommandResults.report(applied);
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
        final List<LivingEntity> targets;
        if (args.length == 1) {
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /effect clear from the console.");
            }
            targets = List.of(self);
        } else {
            try {
                targets = targets(sender, args[1]);
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
        }
        if (args.length == 3) {
            final PotionEffectType type = resolveType(args[2]);
            if (type == null) {
                return CommandSupport.error(sender, "Unknown effect: " + args[2]);
            }
            int removed = 0;
            for (final LivingEntity target : targets) {
                if (MobPotionEffects.clear(target, type, Cause.COMMAND)) removed++;
            }
            if (removed == 0) {
                return CommandSupport.error(sender, "Target doesn't have the requested effect");
            }
            CommandResults.report(removed);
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
        for (final LivingEntity target : targets) {
            if (MobPotionEffects.clear(target, null, Cause.COMMAND)) {
                removed++;
            }
        }
        if (removed == 0) {
            return CommandSupport.error(sender, "Target has no effects to remove");
        }
        CommandResults.report(removed);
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
            var targets = new ArrayList<>(CommandSupport.tabPlayerTargets(sender));
            if (CommandSupport.canUseSelectors(sender)) {
                targets.add("@e");
                targets.add("@n");
            }
            return targets;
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
