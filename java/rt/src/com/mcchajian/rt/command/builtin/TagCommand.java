package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /tag <targets> <add|remove|list> [name]} —— 玩家实体标签（scoreboard tags）。
 *
 * <p><b>真实路径</b>：{@link Player#addScoreboardTag(String)} /
 * {@link Player#removeScoreboardTag(String)} / {@link Player#getScoreboardTags()}
 * （{@code McEntity} 的 Java 侧真实集合，读写同一份数据）。
 *
 * <p>权限：{@code minecraft.command.tag}（默认 OP）。
 */
public final class TagCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of("add", "remove", "list");

    @Override
    public String name() {
        return "tag";
    }

    @Override
    public String permission() {
        return "minecraft.command.tag";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/tag <targets> <add|remove|list> [name]";
    }

    @Override
    public String description() {
        return "管理玩家的实体标签";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String targetToken = args[0];
        final String action = CommandSupport.lower(args[1]);
        if (!ACTIONS.contains(action)) {
            return CommandSupport.error(sender, "Unknown tag action: " + args[1]
                    + " (expected add|remove|list)");
        }
        if ("list".equals(action) && args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        if (!"list".equals(action) && args.length != 3) {
            return CommandSupport.usage(sender, this);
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
        if ("list".equals(action)) {
            for (final Player target : targets) {
                final List<String> tags = new ArrayList<>(target.getScoreboardTags());
                if (tags.isEmpty()) {
                    CommandSupport.send(sender, target.getName() + " has no tags");
                } else {
                    CommandSupport.send(sender, target.getName()
                            + " has the following tags: " + String.join(", ", tags));
                }
            }
            return true;
        }
        final String tag = args[2];
        if (tag == null || tag.isEmpty()) {
            return CommandSupport.error(sender, "Tag name cannot be empty");
        }
        for (final Player target : targets) {
            if ("add".equals(action)) {
                if (target.getScoreboardTags().contains(tag)) {
                    CommandSupport.send(sender, "Tag '" + tag + "' already exists on "
                            + target.getName());
                } else if (target.addScoreboardTag(tag)) {
                    CommandSupport.send(sender, "Added tag '" + tag + "' to " + target.getName());
                } else {
                    CommandSupport.error(sender, "Failed to add tag '" + tag + "' to "
                            + target.getName());
                }
            } else {
                if (target.removeScoreboardTag(tag)) {
                    CommandSupport.send(sender, "Removed tag '" + tag + "' from "
                            + target.getName());
                } else {
                    CommandSupport.send(sender, "Tag '" + tag + "' does not exist on "
                            + target.getName());
                }
            }
        }
        return true;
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
        if (args.length == 3 && "remove".equals(CommandSupport.lower(args[1]))) {
            try {
                final List<Player> targets = CommandSupport.playerTargets(sender, args[0]);
                if (!targets.isEmpty()) {
                    return new ArrayList<>(targets.get(0).getScoreboardTags());
                }
            } catch (IllegalArgumentException ignored) {
                return List.of();
            }
        }
        return List.of();
    }
}
