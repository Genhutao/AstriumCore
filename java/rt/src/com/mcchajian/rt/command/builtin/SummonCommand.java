package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;

/**
 * {@code /summon <entity_type> [x y z]} —— 通过 native 实体池真实生成实体。
 *
 * <p><b>真实路径</b>：{@link NativeBridge#worldSummon(String, double, double, double)}
 * 返回实体网络 id（{@code >0} 成功；{@code <=0} 失败），失败原因取
 * {@link NativeBridge#worldLastError()} 并原样报给发送者。未给坐标时使用玩家
 * sender 当前位置；控制台必须给坐标。不做本地假成功。
 *
 * <p>权限：{@code minecraft.command.summon}（默认 OP）。
 */
public final class SummonCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "summon";
    }

    @Override
    public String permission() {
        return "minecraft.command.summon";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/summon <entity_type> [x y z]";
    }

    @Override
    public String description() {
        return "在指定位置生成一个实体（native 实体池）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0 || args.length == 2 || args.length == 3
                || args.length > 4) {
            return CommandSupport.usage(sender, this);
        }
        final String rawType = args[0];
        final String normalized = rawType.toLowerCase(Locale.ROOT);
        final String id = normalized.startsWith("minecraft:")
                ? normalized.substring("minecraft:".length()) : normalized;
        // 模组实体（ns:path，非 minecraft 命名空间）：Java 注册表 + C++ 运行时生物类型表。
        final boolean modEntity = normalized.indexOf(':') >= 0
                && !normalized.startsWith("minecraft:");
        final String entityName;
        if (modEntity) {
            if (com.mcchajian.rt.mixin.RealShadowRuntime.contentFind(
                    "minecraft:entity_type", normalized) == null) {
                return CommandSupport.error(sender, "Unknown entity type: " + rawType);
            }
            if (com.mcchajian.rt.mixin.RealShadowRuntime.runtimeEntityTypeId(normalized) <= 0) {
                return CommandSupport.error(sender, "Failed to summon " + normalized
                        + ": registered by mod in the Java registry, but not mirrored into the"
                        + " C++ runtime mob type table (world layer cannot spawn it).");
            }
            entityName = normalized;
        } else {
            final EntityType type = EntityType.fromName(id);
            if (type == null || type == EntityType.UNKNOWN) {
                return CommandSupport.error(sender, "Unknown entity type: " + rawType);
            }
            entityName = type.getName();
        }
        final double x;
        final double y;
        final double z;
        final Player player = CommandSupport.senderPlayer(sender);
        if (args.length == 1) {
            final Location location = ExecuteCommand.commandOrigin(sender);
            if (location == null && player == null) {
                return CommandSupport.error(sender,
                        "You must specify coordinates when running /" + name()
                                + " from the console.");
            }
            if (location == null) {
                return CommandSupport.error(sender,
                        "Player " + player.getName() + " has no valid location.");
            }
            x = location.getX();
            y = location.getY();
            z = location.getZ();
        } else if (args[1].startsWith("~") || args[2].startsWith("~") || args[3].startsWith("~")
                || args[1].startsWith("^") || args[2].startsWith("^") || args[3].startsWith("^")) {
            try {
                final Location resolved = ExecuteCommand.commandPosition(player,
                        ExecuteCommand.commandOrigin(sender), args, 1);
                x = resolved.getX();
                y = resolved.getY();
                z = resolved.getZ();
            } catch (IllegalArgumentException invalid) {
                return CommandSupport.error(sender, "Invalid coordinate: " + invalid.getMessage());
            }
        } else {
            final Double px = CommandSupport.parseDouble(args[1]);
            final Double py = CommandSupport.parseDouble(args[2]);
            final Double pz = CommandSupport.parseDouble(args[3]);
            if (px == null || py == null || pz == null) {
                final String bad = (px == null) ? args[1] : ((py == null) ? args[2] : args[3]);
                return CommandSupport.error(sender, "Invalid coordinate: " + bad);
            }
            x = px.doubleValue();
            y = py.doubleValue();
            z = pz.doubleValue();
        }
        final int dimension = ExecuteCommand.commandDimension(sender);
        if (dimension < 0 || dimension > 2) {
            return CommandSupport.error(sender, "No active world for this command source.");
        }
        final int networkId;
        try {
            networkId = dimension == 0 ? NativeBridge.worldSummon(entityName, x, y, z)
                    : NativeBridge.worldSummonInDimension(entityName, x, y, z, dimension);
        } catch (LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "Summon data source unavailable:"
                    + " NativeBridge.worldSummon is not bound (" + ex + "); not faking success.");
        }
        if (networkId <= 0) {
            String reason = null;
            try {
                reason = NativeBridge.worldLastError();
            } catch (LinkageError | RuntimeException ignored) {
                // 原因读取失败也保留原始返回码，不伪造原因。
            }
            final String detail = (reason == null || reason.isEmpty())
                    ? ("native worldSummon returned " + networkId) : reason;
            return CommandSupport.error(sender, "Failed to summon " + entityName
                    + ": " + detail);
        }
        CommandSupport.send(sender, "Summoned new " + entityName
                + " at " + x + ", " + y + ", " + z + " (network entity id " + networkId + ")");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            final List<String> names = new ArrayList<>();
            for (final EntityType type : EntityType.values()) {
                if (type != EntityType.UNKNOWN && type != EntityType.PLAYER) {
                    names.add(type.getName());
                }
            }
            return names;
        }
        return List.of();
    }
}
