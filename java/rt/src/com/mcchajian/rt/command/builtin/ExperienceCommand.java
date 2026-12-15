package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /experience add|set|query ...}（别名 {@code /xp}）—— 真实经验/等级读写。
 *
 * <p><b>真实数据源 / 效果</b>：{@code McPlayer} 的 level / exp 进度 / totalExperience
 * 字段与 vanilla 经验公式（{@code getExperiencePointsNeededForNextLevel}、
 * {@code calculateTotalExperiencePoints}、{@code setExperienceLevelAndProgress}），
 * 每次变更立即经 0x65 {@code Set Experience} 同步客户端。
 *
 * <p>语义对齐 vanilla {@code ExperienceCommand}（1.21.11）：
 * <ul>
 *   <li>{@code add <targets> <amount> [points|levels]}：points 加总经验并重算等级/进度；
 *       levels 增减等级；</li>
 *   <li>{@code set <targets> <amount> [points|levels]}：points 只设当前等级内进度
 *       （不得超过升级所需经验，否则报 vanilla {@code Cannot set experience points above
 *       the maximum points for the player's current level}）；levels 只设等级；</li>
 *   <li>{@code query <target> <points|levels>}：读真实进度/等级。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.experience}（默认 OP；vanilla 权限等级 2）。
 */
public final class ExperienceCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of("add", "set", "query");
    private static final List<String> TYPES = List.of("points", "levels");

    @Override
    public String name() {
        return "experience";
    }

    @Override
    public String permission() {
        return "minecraft.command.experience";
    }

    @Override
    public List<String> aliases() {
        return List.of("xp");
    }

    @Override
    public String usage() {
        return "/experience <add|set|query> <targets> <amount> [points|levels]";
    }

    @Override
    public String description() {
        return "读写玩家经验/等级（真实 0x65 同步）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        if ("add".equals(action) || "set".equals(action)) {
            if (args.length < 3 || args.length > 4) {
                return CommandSupport.usage(sender, this);
            }
            return modify(sender, "add".equals(action), args);
        }
        if ("query".equals(action)) {
            if (args.length != 3) {
                return CommandSupport.usage(sender, this);
            }
            return query(sender, args);
        }
        return CommandSupport.error(sender, "Unknown experience action: " + args[0]
                + " (expected add|set|query)");
    }

    private boolean modify(final CommandSender sender, final boolean add, final String[] args) {
        final String type = (args.length == 4)
                ? CommandSupport.lower(args[3]) : "points";
        if (!TYPES.contains(type)) {
            return CommandSupport.error(sender, "Unknown experience type: " + args[3]
                    + " (expected points|levels)");
        }
        final Integer parsed = CommandSupport.parseInt(args[2]);
        if (parsed == null) {
            return CommandSupport.error(sender, "Invalid amount: " + args[2]);
        }
        final int amount = parsed.intValue();
        if (!add && amount < 0) {
            return CommandSupport.error(sender, "Invalid amount: " + args[2]
                    + " (expected >= 0)");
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
        final boolean levels = "levels".equals(type);
        int changed = 0;
        String lastError = null;
        for (final Player target : targets) {
            if (levels) {
                if (add) {
                    final long after = (long) target.getLevel() + (long) amount;
                    if (amount == 0) {
                        changed++;
                    } else if (after < 0L) {
                        target.setLevel(0);
                        target.setExp(0.0f);
                        target.setTotalExperience(0);
                        changed++;
                    } else {
                        target.giveExpLevels(amount);
                        changed++;
                    }
                } else {
                    target.setLevel(amount);
                    changed++;
                }
            } else if (add) {
                if (amount == 0) {
                    changed++;
                } else {
                    long next = (long) target.calculateTotalExperiencePoints() + (long) amount;
                    if (next < 0L) {
                        next = 0L;
                    }
                    if (next > Integer.MAX_VALUE) {
                        next = Integer.MAX_VALUE;
                    }
                    target.setTotalExperience((int) next);
                    changed++;
                }
            } else {
                final int needed = target.getExperiencePointsNeededForNextLevel();
                if (needed <= 0 || amount >= needed) {
                    lastError = "Cannot set experience points above the maximum points for "
                            + "the player's current level";
                    continue;
                }
                target.setExp((float) amount / (float) needed);
                changed++;
            }
        }
        if (changed == 0) {
            return CommandSupport.error(sender, lastError != null ? lastError
                    : "Nothing changed");
        }
        final String unit = levels ? "experience levels" : "experience points";
        if (targets.size() == 1) {
            if (add) {
                CommandSupport.send(sender, "Gave " + amount + " " + unit + " to "
                        + targets.get(0).getName());
            } else {
                CommandSupport.send(sender, "Set " + amount + " " + unit + " on "
                        + targets.get(0).getName());
            }
        } else {
            if (add) {
                CommandSupport.send(sender, "Gave " + amount + " " + unit + " to "
                        + targets.size() + " players");
            } else {
                CommandSupport.send(sender, "Set " + amount + " " + unit + " on "
                        + targets.size() + " players");
            }
        }
        return true;
    }

    private boolean query(final CommandSender sender, final String[] args) {
        final String type = CommandSupport.lower(args[2]);
        if (!TYPES.contains(type)) {
            return CommandSupport.error(sender, "Unknown experience type: " + args[2]
                    + " (expected points|levels)");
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
        if (targets.size() != 1) {
            return CommandSupport.error(sender, "Expected a single player: " + args[1]);
        }
        final Player target = targets.get(0);
        if ("levels".equals(type)) {
            CommandSupport.send(sender, target.getName() + " has " + target.getLevel()
                    + " experience levels");
        } else {
            final int needed = target.getExperiencePointsNeededForNextLevel();
            final int points = (int) Math.floor((double) target.getExp() * (double) needed);
            CommandSupport.send(sender, target.getName() + " has " + points
                    + " experience points");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return ACTIONS;
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3) {
            final String action = (args[0] == null) ? "" : args[0].toLowerCase(Locale.ENGLISH);
            if ("query".equals(action)) {
                return TYPES;
            }
            return List.of();
        }
        if (args.length == 4) {
            return TYPES;
        }
        return List.of();
    }
}
