package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /kill [player]} —— 把目标玩家血量置 0（真实 C++ 实体池
 * {@code entitySetHealth}，池内 {@code dead} 位同时置 1）。
 *
 * <p>数据源：{@link Player#setHealth(double)}（{@code McEntity} 的真实实现，1 次 JNI
 * 写 C++ 实体池）；读回用 {@link Player#getHealth()}（0-JNI 直读池）。池不可用时明确报错，
 * 不假装击杀成功。
 *
 * <p>权限：{@code minecraft.command.kill}（默认 OP）。
 */
public final class KillCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "kill";
    }

    @Override
    public String permission() {
        return "minecraft.command.kill";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/kill [player]";
    }

    @Override
    public String description() {
        return "击杀玩家";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        final Player self = CommandSupport.senderPlayer(sender);
        final Player target;
        if (args.length == 1) {
            target = CommandSupport.onlinePlayer(sender, args[0]);
            if (target == null) {
                return CommandSupport.error(sender, "Player not found: " + args[0]);
            }
        } else {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            target = self;
        }
        try {
            final double health = target.getHealth();
            if (health > 0.0d && !com.mcchajian.rt.player.PlayerDamage.command(
                    CommandSupport.targetPlayer(target), org.bukkit.damage.DamageType.GENERIC_KILL, health, true)) {
                return CommandSupport.error(sender, "Could not kill " + target.getName());
            }
        } catch (IllegalStateException ex) {
            // 实体池不可用（宿主未导出池基址）：明确报错，不假装击杀。
            return CommandSupport.error(sender, "Cannot kill " + target.getName() + ": "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Killed " + target.getName());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }
}
