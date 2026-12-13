package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.player.PlayerRegistry;
import com.mcchajian.rt.player.PlayerRegistry.AdvancementDefinition;

/** Administers the supported advancement graph through the live player progress service. */
public final class AdvancementCommand implements BuiltinCommand {
    private static final List<String> ACTIONS = List.of("grant", "revoke");
    private static final List<String> MODES = List.of("only", "from", "until", "through", "everything");

    @Override
    public String name() {
        return "advancement";
    }

    @Override
    public String permission() {
        return "minecraft.command.advancement";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/advancement <grant|revoke> <targets> (everything | only <advancement> [criterion]"
                + " | <from|until|through> <advancement>)";
    }

    @Override
    public String description() {
        return "Grant or revoke progress for supported advancements";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 3 || !ACTIONS.contains(args[0]) || !MODES.contains(args[2])) {
            return CommandSupport.usage(sender, this);
        }
        final String mode = args[2];
        final boolean everything = "everything".equals(mode);
        final boolean only = "only".equals(mode);
        if (everything ? args.length != 3 : (args.length < 4 || (!only && args.length != 4))) {
            return CommandSupport.usage(sender, this);
        }
        final List<Player> players;
        try {
            players = CommandSupport.playerTargets(sender, args[1]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (players.isEmpty()) {
            return CommandSupport.error(sender, "No online players matched " + args[1] + ".");
        }

        final List<AdvancementDefinition> definitions = PlayerRegistry.advancementDefinitions();
        final AdvancementDefinition chosen = everything ? null : find(definitions, args[3]);
        if (!everything && chosen == null) {
            return CommandSupport.error(sender, "Unknown or unsupported advancement " + args[3] + ".");
        }
        final String criterion = args.length > 4 ? String.join(" ", List.of(args).subList(4, args.length)) : null;
        if (criterion != null && !chosen.criteria().contains(criterion)) {
            return CommandSupport.error(sender, "Unknown criterion " + criterion + " for " + chosen.id() + ".");
        }
        final List<AdvancementDefinition> selected = select(definitions, chosen, mode);
        final boolean grant = "grant".equals(args[0]);
        int changed = 0;
        int affectedPlayers = 0;
        for (final Player player : players) {
            final UUID uuid = player.getUniqueId();
            int changedForPlayer = 0;
            for (final AdvancementDefinition advancement : selected) {
                if (change(uuid, advancement, criterion, grant)) {
                    changedForPlayer++;
                }
            }
            if (changedForPlayer > 0) {
                changed += changedForPlayer;
                affectedPlayers++;
            }
        }
        if (changed == 0) {
            return CommandSupport.error(sender, "No advancement progress changed.");
        }
        final String progress = criterion != null ? "criterion " + criterion + " for " + chosen.id()
                : changed + (changed == 1 ? " advancement" : " advancements");
        final String affected = players.size() == 1 ? players.getFirst().getName()
                : affectedPlayers + (affectedPlayers == 1 ? " player" : " players");
        CommandSupport.send(sender, (grant ? "Granted " : "Revoked ") + progress
                + (grant ? " to " : " from ") + affected + ".");
        return true;
    }

    private static boolean change(final UUID uuid, final AdvancementDefinition advancement,
                                  final String criterion, final boolean grant) {
        final String id = advancement.id();
        if (criterion != null) {
            return PlayerRegistry.changeAdvancementCriterion(uuid, id, criterion, grant);
        }
        if (grant && PlayerRegistry.isAdvancementDone(uuid, id)) {
            return false;
        }
        boolean changed = false;
        for (final String name : advancement.criteria()) {
            changed |= PlayerRegistry.changeAdvancementCriterion(uuid, id, name, grant);
        }
        return changed;
    }

    static List<AdvancementDefinition> select(final List<AdvancementDefinition> definitions,
                                              final AdvancementDefinition chosen, final String mode) {
        if ("everything".equals(mode)) {
            return definitions;
        }
        final List<AdvancementDefinition> result = new ArrayList<>();
        if ("until".equals(mode) || "through".equals(mode)) {
            AdvancementDefinition current = chosen;
            while (current.parent() != null) {
                current = findCanonical(definitions, current.parent());
                result.add(current);
            }
        }
        result.add(chosen);
        if ("from".equals(mode) || "through".equals(mode)) {
            addDescendants(definitions, chosen.id(), result);
        }
        return result;
    }

    private static void addDescendants(final List<AdvancementDefinition> definitions, final String parent,
                                       final List<AdvancementDefinition> result) {
        for (final AdvancementDefinition child : definitions) {
            if (parent.equals(child.parent())) {
                result.add(child);
                addDescendants(definitions, child.id(), result);
            }
        }
    }

    private static AdvancementDefinition find(final List<AdvancementDefinition> definitions, final String argument) {
        try {
            // Vanilla treats an omitted or empty namespace as minecraft.
            final String id = NamespacedKey.fromString(argument.startsWith(":") ? argument.substring(1) : argument)
                    .asString();
            return findCanonical(definitions, id);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static AdvancementDefinition findCanonical(final List<AdvancementDefinition> definitions, final String id) {
        for (final AdvancementDefinition definition : definitions) {
            if (definition.id().equals(id)) {
                return definition;
            }
        }
        return null;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (sender == null || !sender.hasPermission(permission()) || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return ACTIONS;
        }
        if (!ACTIONS.contains(args[0])) {
            return List.of();
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (!CommandSupport.isPlayerTargetSyntax(sender, args[1])) {
            return List.of();
        }
        if (args.length == 3) {
            return MODES;
        }
        final String mode = args[2];
        if (!MODES.contains(mode) || "everything".equals(mode)) {
            return List.of();
        }
        final List<AdvancementDefinition> definitions = PlayerRegistry.advancementDefinitions();
        if (args.length == 4) {
            return definitions.stream().map(AdvancementDefinition::id).toList();
        }
        if (args.length == 5 && "only".equals(mode)) {
            final AdvancementDefinition advancement = find(definitions, args[3]);
            return advancement == null ? List.of() : advancement.criteria();
        }
        return List.of();
    }
}
