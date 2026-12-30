package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerProgression;
import com.mcchajian.rt.recipe.RecipeBookDisplays;

/**
 * {@code /recipe <give|take> <targets> <recipe|*>} —— 配方书解锁/移除（原版 1.21.11
 * {@code RecipeCommand} 对齐）。
 *
 * <p><b>真实实现</b>：全部 1470 个原版配方（1458 条显示 + 12 个无显示自定义/特殊配方）由真实
 * Paper 1.21.11 抓包得到权威 display id 与原始 {@code ClientboundRecipeBookAdd} entry 字节
 * （{@link RecipeBookDisplays}）。{@code give} 向目标玩家发送 0x48（仅新增条目；条目字节原样
 * 回放），{@code take} 发送 0x49（被移除的 display id）；已知状态进入玩家配方书并随
 * playerdata 持久化/重连重发；{@code *} 覆盖全部 1470 个配方。
 *
 * <p><b>文案对齐原版 en_us</b>：{@code Unlocked %s recipe(s) for %s} /
 * {@code Unlocked %s recipe(s) for %s players} / {@code Took %s recipe(s) from %s} /
 * {@code Took %s recipe(s) from %s players} / {@code No new recipes were learned} /
 * {@code No recipes could be forgotten} / {@code Unknown recipe: %s}（计数为配方数：
 * 单个配方 1，{@code *} 为 1470——与原版一致，非显示条目数）。
 *
 * <p>权限：{@code minecraft.command.recipe}（默认 OP；vanilla 权限等级 2）。
 */
public final class RecipeCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "recipe";
    }

    @Override
    public String permission() {
        return "minecraft.command.recipe";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/recipe <give|take> <targets> <recipe|*>";
    }

    @Override
    public String description() {
        return "配方书解锁/移除（真实 Paper 抓包 display 元数据：1470 配方 / 1458 显示）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length != 3) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        if (!"give".equals(action) && !"take".equals(action)) {
            return CommandSupport.error(sender, "Unknown recipe action: " + args[0]
                    + " (expected give or take).");
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[1]);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, args[1].startsWith("@")
                    ? "No players matched: " + args[1]
                    : "Player not found: " + args[1]);
        }
        final List<String> ids;
        final int countForMessage;
        if ("*".equals(args[2])) {
            ids = RecipeBookDisplays.allIds();
            countForMessage = ids.size();
        } else {
            final String norm = RecipeBookDisplays.normalizeId(args[2]);
            if (norm == null || !RecipeBookDisplays.isKnownRecipe(norm)) {
                return CommandSupport.error(sender, "Unknown recipe: "
                        + (norm != null ? norm : args[2]));
            }
            ids = List.of(norm);
            countForMessage = 1;
        }
        int total = 0;
        for (final Player target : targets) {
            final McPlayer player = CommandSupport.networkPlayer(target);
            if (player == null) {
                return CommandSupport.error(sender, "Unsupported player implementation: "
                        + target.getName());
            }
            final int entityId = player.getNetworkEntityId();
            final int rc = "give".equals(action)
                    ? PlayerProgression.recipeGive(entityId, ids)
                    : PlayerProgression.recipeTake(entityId, ids);
            if (rc == -2) {
                return CommandSupport.error(sender, "Recipe book is not ready for "
                        + target.getName() + " (player has not finished joining); nothing"
                        + " was changed.");
            }
            if (rc == -1) {
                return CommandSupport.error(sender, "Failed to send recipe book update to "
                        + target.getName() + "; nothing was changed for that player.");
            }
            total += rc;
        }
        if ("give".equals(action)) {
            if (total <= 0) {
                return CommandSupport.error(sender, "No new recipes were learned");
            }
            if (targets.size() == 1) {
                CommandSupport.send(sender, "Unlocked " + countForMessage
                        + " recipe(s) for " + targets.get(0).getName());
            } else {
                CommandSupport.send(sender, "Unlocked " + countForMessage
                        + " recipe(s) for " + targets.size() + " players");
            }
            return true;
        }
        if (total <= 0) {
            return CommandSupport.error(sender, "No recipes could be forgotten");
        }
        if (targets.size() == 1) {
            CommandSupport.send(sender, "Took " + countForMessage + " recipe(s) from "
                    + targets.get(0).getName());
        } else {
            CommandSupport.send(sender, "Took " + countForMessage + " recipe(s) from "
                    + targets.size() + " players");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length <= 1) {
            return List.of("give", "take");
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 3) {
            final String prefix = args[2] == null ? "" : args[2].toLowerCase(Locale.ROOT);
            final List<String> out = new ArrayList<String>();
            if ("*".startsWith(prefix)) {
                out.add("*");
            }
            for (final String id : RecipeBookDisplays.allIds()) {
                if (id.startsWith(prefix)) {
                    out.add(id);
                    if (out.size() >= 40) {
                        break;
                    }
                }
            }
            return out;
        }
        return List.of();
    }
}
