package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.entity.McEntity;

/**
 * {@code /ride <target> mount <vehicle>} / {@code /ride <target> dismount} ——
 * 真实玩家骑乘状态。
 *
 * <p><b>真实路径</b>：载体侧 {@link Player#addPassenger(org.bukkit.entity.Entity)} /
 * {@code removePassenger}（{@code McPlayer} 覆写：状态变更后刷新 native 乘客侧车，
 * 由宿主广播 {@code Set Passengers(0x69)}），乘客侧 {@code bindVehicleForCommand} +
 * {@link Player#leaveVehicle()} 维护 {@code getVehicle()} 与解除骑乘。{@code 0x69}
 * 携带 vehicle 网络实体 id + 乘客 id 列表，客户端据此让乘客真正坐上载体。
 *
 * <p><b>诚实边界</b>：本运行时乘客侧车（{@code EXT_PASSENGER_*}）只对在线玩家载体
 * 刷新 0x69；非玩家实体（生物/矿车等）没有骑行数据源，本命令明确拒绝非玩家载体，
 * 不伪造骑乘成功。{@code mount} 前若目标已在骑乘会先真实 dismount。
 *
 * <p>权限：{@code minecraft.command.ride}（默认 OP）。
 */
public final class RideCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "ride";
    }

    @Override
    public String permission() {
        return "minecraft.command.ride";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/ride <target> mount <vehicle> | /ride <target> dismount";
    }

    @Override
    public String description() {
        return "让玩家骑上/离开载体（真实乘客状态 + 0x69 Set Passengers）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[1]);
        if ("mount".equals(action)) {
            if (args.length != 3) {
                return CommandSupport.usage(sender, this);
            }
            final Player target = resolvePlayer(sender, args[0], "target");
            if (target == null) {
                return false;
            }
            final Player vehicle = resolvePlayer(sender, args[2], "vehicle");
            if (vehicle == null) {
                return false;
            }
            return mount(sender, target, vehicle);
        }
        if ("dismount".equals(action)) {
            if (args.length != 2) {
                return CommandSupport.usage(sender, this);
            }
            final Player target = resolvePlayer(sender, args[0], "target");
            if (target == null) {
                return false;
            }
            return dismount(sender, target);
        }
        return CommandSupport.error(sender, "Unknown ride action: " + args[1]
                + " (expected mount|dismount)");
    }

    private static boolean mount(final CommandSender sender, final Player target,
                                 final Player vehicle) {
        if (target == vehicle) {
            return CommandSupport.error(sender,
                    "A player cannot ride themselves: " + target.getName());
        }
        // 已在骑乘：先真实解除旧载体（触发旧载体 0x69 更新）。
        if (target.getVehicle() != null || hasVehicleOnline(target)) {
            leaveCurrentVehicle(target);
        }
        try {
            if (!vehicle.addPassenger(target)) {
                return CommandSupport.error(sender, "Unable to mount " + target.getName()
                        + " on " + vehicle.getName());
            }
            if (target instanceof McEntity) {
                ((McEntity) target).bindVehicleForCommand(vehicle);
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to mount " + target.getName()
                    + " on " + vehicle.getName() + ": " + ex.getMessage());
        }
        CommandSupport.send(sender, "Mounted " + target.getName() + " on " + vehicle.getName());
        return true;
    }

    private static boolean dismount(final CommandSender sender, final Player target) {
        if (target.getVehicle() == null && !hasVehicleOnline(target)) {
            return CommandSupport.error(sender, target.getName() + " is not riding anything");
        }
        try {
            leaveCurrentVehicle(target);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to dismount " + target.getName()
                    + ": " + ex.getMessage());
        }
        CommandSupport.send(sender, "Dismounted " + target.getName());
        return true;
    }

    /** 真实解除骑乘：优先走 McPlayer.leaveVehicle 覆写（会从载体乘客表移除并刷新 0x69）。 */
    private static void leaveCurrentVehicle(final Player target) {
        if (target.getVehicle() != null) {
            target.leaveVehicle();
            return;
        }
        // 防御：载体指针未绑定时扫描在线玩家乘客表并移除（仍走真实 add/removePassenger 路径）。
        final org.bukkit.Server server = CommandSupport.server(target);
        if (server != null) {
            for (final Player online : server.getOnlinePlayers()) {
                if (online != null && online != target && online.getPassengers().contains(target)) {
                    online.removePassenger(target);
                }
            }
        }
        if (target instanceof McEntity) {
            ((McEntity) target).bindVehicleForCommand(null);
        }
    }

    private static boolean hasVehicleOnline(final Player target) {
        final org.bukkit.Server server = CommandSupport.server(target);
        if (server == null) {
            return false;
        }
        for (final Player online : server.getOnlinePlayers()) {
            if (online != null && online != target && online.getPassengers().contains(target)) {
                return true;
            }
        }
        return false;
    }

    /** 解析单个在线玩家（名字 / @s / 结果为单人的选择器）；非法/多人/不存在明确报错。 */
    private static Player resolvePlayer(final CommandSender sender, final String token,
                                        final String role) {
        if ("@s".equals(token)) {
            if (!CommandSupport.canUseSelectors(sender)) {
                CommandSupport.error(sender,
                        "You do not have permission to use entity selectors.");
                return null;
            }
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                CommandSupport.error(sender, "No player was found matching @s");
            }
            return self;
        }
        if (token.startsWith("@")) {
            try {
                final List<Player> targets = CommandSupport.playerTargets(sender, token);
                if (targets.isEmpty()) {
                    CommandSupport.error(sender, "No player was found matching " + token);
                    return null;
                }
                if (targets.size() > 1) {
                    CommandSupport.error(sender, "Selector " + token + " matched "
                            + targets.size() + " players; /ride " + role
                            + " requires exactly one");
                    return null;
                }
                return targets.get(0);
            } catch (IllegalArgumentException ex) {
                CommandSupport.error(sender, ex.getMessage());
                return null;
            }
        }
        final Player named = CommandSupport.onlinePlayer(sender, token);
        if (named == null) {
            CommandSupport.error(sender, "Player not found: " + token
                    + " (only online players can be ride " + role + ")");
            return null;
        }
        return named;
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
            final Player self = CommandSupport.senderPlayer(sender);
            if (self != null && self.getVehicle() != null) {
                return List.of("dismount", "mount");
            }
            return List.of("mount", "dismount");
        }
        if (args.length == 3 && "mount".equalsIgnoreCase(args[1])) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
