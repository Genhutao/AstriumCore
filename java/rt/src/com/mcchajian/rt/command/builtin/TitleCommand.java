package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;

/**
 * {@code /title <targets> <title|subtitle|actionbar> <text...>} 以及
 * {@code /title <targets> clear|reset|times <fadeIn> <stay> <fadeOut>}。
 *
 * <p><b>真实路径</b>：直接调用 {@link McPlayer} 已接线的真实发包方法
 * （{@code sendTitle} → 0x70/0x6E/0x71，{@code sendActionBar} → 0x55，
 * {@code clearTitle}/{@code resetTitle} → 0x0E），不存在本地伪造状态。
 *
 * <p>权限：{@code minecraft.command.title}（默认 OP）。
 */
public final class TitleCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of(
            "title", "subtitle", "actionbar", "clear", "reset", "times");

    @Override
    public String name() {
        return "title";
    }

    @Override
    public String permission() {
        return "minecraft.command.title";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/title <targets> <title|subtitle|actionbar> <text...> | clear|reset|times <fadeIn> <stay> <fadeOut>";
    }

    @Override
    public String description() {
        return "向玩家显示标题/副标题/动作栏，或清除/设置标题时长";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 2) {
            return CommandSupport.usage(sender, this);
        }
        final String targetToken = args[0];
        final String action = CommandSupport.lower(args[1]);
        if (!ACTIONS.contains(action)) {
            // 先校验 action，再解析目标：非法 action 不应被"Player not found"掩盖。
            return CommandSupport.error(sender, "Unknown title action: " + args[1]
                    + " (expected title|subtitle|actionbar|clear|reset|times)");
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, targetToken);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            if (targetToken.startsWith("@")) {
                return CommandSupport.error(sender, "No player was found matching " + targetToken);
            }
            return CommandSupport.error(sender, "Player not found: " + targetToken);
        }

        switch (action) {
            case "title":
            case "subtitle":
            case "actionbar": {
                if (args.length < 3) {
                    return CommandSupport.usage(sender, this);
                }
                final String text = join(args, 2);
                for (final Player target : targets) {
                    applyText(target, action, text);
                }
                CommandSupport.send(sender, "Displayed " + action + " for "
                        + targets.size() + " player(s)");
                return true;
            }
            case "clear":
            case "reset": {
                if (args.length != 2) {
                    return CommandSupport.usage(sender, this);
                }
                for (final Player target : targets) {
                    if ("clear".equals(action)) {
                        target.clearTitle();
                    } else {
                        target.resetTitle();
                    }
                }
                CommandSupport.send(sender, ("clear".equals(action) ? "Cleared" : "Reset")
                        + " title for " + targets.size() + " player(s)");
                return true;
            }
            case "times": {
                if (args.length != 5) {
                    return CommandSupport.usage(sender, this);
                }
                final Integer fadeIn = CommandSupport.parseInt(args[2]);
                final Integer stay = CommandSupport.parseInt(args[3]);
                final Integer fadeOut = CommandSupport.parseInt(args[4]);
                if (fadeIn == null || stay == null || fadeOut == null
                        || fadeIn.intValue() < 0 || stay.intValue() < 0
                        || fadeOut.intValue() < 0) {
                    return CommandSupport.error(sender,
                            "Invalid title times (expected three non-negative integers in ticks)");
                }
                for (final Player target : targets) {
                    target.setTitleTimes(fadeIn.intValue(), stay.intValue(), fadeOut.intValue());
                }
                CommandSupport.send(sender, "Set title times for " + targets.size()
                        + " player(s): fadeIn=" + fadeIn + ", stay=" + stay
                        + ", fadeOut=" + fadeOut);
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown title action: " + args[1]
                        + " (expected title|subtitle|actionbar|clear|reset|times)");
        }
    }

    private static void applyText(final Player target, final String action, final String text) {
        if (target instanceof McPlayer) {
            final McPlayer mc = (McPlayer) target;
            if ("title".equals(action)) {
                mc.sendTitle(text, null);
            } else if ("subtitle".equals(action)) {
                // 仅下发 0x6E（p0=null 不覆盖当前主标题）。
                mc.sendTitle(null, text, -1, -1, -1);
            } else {
                mc.sendActionBar(text);
            }
            return;
        }
        // 非本运行时 Player 实现：走接口能力（实际在线玩家均为 McPlayer，此为防御回退）。
        if ("title".equals(action)) {
            target.sendTitle(text, null);
        } else if ("subtitle".equals(action)) {
            target.sendTitle(null, text);
        } else {
            target.sendActionBar(text);
        }
    }

    private static String join(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 2) {
            return ACTIONS;
        }
        return List.of();
    }
}
