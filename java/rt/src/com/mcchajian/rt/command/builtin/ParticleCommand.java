package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.WorldEffects;
import com.mcchajian.rt.command.CommandResults;

/**
 * {@code /particle <name> [<pos>] [<delta> <speed> <count> [force|normal] [<viewers>]]} ——
 * 通过真实 {@code level_particles(0x2E)} 包向目标玩家发送粒子。
 *
 * <p><b>真源（非猜测）</b>：
 * <ul>
 *   <li><b>包 ID 0x2E</b>：774 协议 clientbound 注册表实测表
 *       {@code J:/MC-chajian/build/tmp/play_keepalive/ids_result.txt:49}
 *       （{@code 0x2E clientbound/minecraft:level_particles}）。反编译真源：
 *       {@code net/minecraft/network/protocol/game/GamePacketTypes.java}
 *       {@code CLIENTBOUND_LEVEL_PARTICLES}。</li>
 *   <li><b>payload 布局</b>：Paper 1.21.11 反编译
 *       {@code ClientboundLevelParticlesPacket#write}：
 *       {@code bool overrideLimiter} + {@code bool alwaysShow} +
 *       {@code f64 x,y,z} + {@code f32 xDist,yDist,zDist} +
 *       {@code f32 maxSpeed} + {@code i32 count} +
 *       {@code ParticleTypes.STREAM_CODEC}。对
 *       {@code SimpleParticleType}，该 codec = {@code VarInt(registryId)}（无 +1；
 *       {@code ByteBufCodecs.registry(...).dispatch(...)} 的 id 直接写 VarInt，
 *       {@code SimpleParticleType.streamCodec = StreamCodec.unit} 不写额外字节）。</li>
 *   <li><b>注册表</b>：{@link ParticleRegistryIds} 中 97 个简单类型和 18 个带参类型。
 *       {@link ParticleArgument} 将命令选项转换为公开 API 对象，再由公共编码器写入。</li>
 *   <li><b>命令语法/权限</b>：反编译 {@code server/commands/ParticleCommand.java}：
 *       {@code <name> [<pos>] [<delta> <speed> <count> [force|normal] [<viewers>]]}，
 *       默认 viewers = 全体在线玩家，{@code force} 即包的 {@code overrideLimiter}，
 *       {@code alwaysShow} 恒为 false；权限 {@code LEVEL_GAMEMASTERS}
 *       → {@code minecraft.command.particle}。</li>
 * </ul>
 *
 * <p>位置使用执行源的维度与朝向，支持绝对、相对、局部坐标。按普通 32 格或强制 512 格
 * 检查接收者范围；发送时重新检查连接维度。散布偏移量按零点计算。
 *
 * <p>权限：{@code minecraft.command.particle}（默认 OP）。
 */
public final class ParticleCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "particle";
    }

    @Override
    public String permission() {
        return "minecraft.command.particle";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/particle <name> [<pos>] [<delta> <speed> <count> [force|normal] [<viewers>]]";
    }

    @Override
    public String description() {
        return "向玩家发送 115 种协议粒子，支持类型选项和定向投递";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) return CommandSupport.usage(sender, this);
        try {
            return emit(sender, ParticleArgument.grouped(args));
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return CommandSupport.error(sender, invalid.getMessage());
        }
    }

    private boolean emit(CommandSender sender, String[] args) {
        if (args.length == 2 || args.length == 3 || (args.length >= 5 && args.length <= 8) || args.length > 11) {
            return CommandSupport.usage(sender, this);
        }
        ParticleArgument particle = ParticleArgument.parse(sender, args[0]);
        final String particleKey = particle.type().getKey().toString();
        final Location origin = ExecuteCommand.commandOrigin(sender);
        final Location position;
        try {
            position = args.length == 1 ? origin : ExecuteCommand.commandPosition(
                    CommandSupport.senderPlayer(sender), origin, args, 1);
        } catch (IllegalArgumentException invalid) {
            return CommandSupport.error(sender, invalid.getMessage());
        }
        if (position == null) {
            return CommandSupport.error(sender, "You must specify a position when running /particle from the console.");
        }
        double dx = 0, dy = 0, dz = 0, speed = 0;
        int count = 0;
        boolean force = false;
        if (args.length >= 9) {
            try {
                final Location delta = ExecuteCommand.commandPosition(null, new Location(null, 0, 0, 0,
                        position.getYaw(), position.getPitch()), args, 4);
                dx = delta.getX();
                dy = delta.getY();
                dz = delta.getZ();
                if (!Float.isFinite((float) dx) || !Float.isFinite((float) dy) || !Float.isFinite((float) dz)) {
                    return CommandSupport.error(sender, "Particle offset is outside the float range");
                }
            } catch (IllegalArgumentException invalid) {
                return CommandSupport.error(sender, invalid.getMessage());
            }
            final Double sp = CommandSupport.parseDouble(args[7]);
            if (sp == null || sp.doubleValue() < 0.0d
                    || sp.doubleValue() > Float.MAX_VALUE) {
                return CommandSupport.error(sender, "Invalid speed: " + args[7]
                        + " (expected a number >= 0)");
            }
            speed = sp.doubleValue();
            final Integer cnt = CommandSupport.parseInt(args[8]);
            if (cnt == null || cnt.intValue() < 0) {
                return CommandSupport.error(sender, "Invalid count: " + args[8]
                        + " (expected an integer >= 0)");
            }
            count = cnt.intValue();
        }
        if (args.length >= 10) {
            final String mode = CommandSupport.lower(args[9]);
            if ("force".equals(mode)) {
                force = true;
            } else if ("normal".equals(mode)) {
                force = false;
            } else {
                return CommandSupport.error(sender, "Invalid particle mode: " + args[9]
                        + " (expected force|normal)");
            }
        }

        // ---- 目标 viewer（默认全体在线玩家；给了 viewers 必须显式 force|normal） ----
        final List<Player> viewers;
        if (args.length == 11) {
            try {
                viewers = CommandSupport.playerTargets(sender, args[10]);
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
            if (viewers.isEmpty()) {
                return CommandSupport.error(sender, args[10].startsWith("@")
                        ? "No player was found matching " + args[10]
                        : "Player not found: " + args[10]);
            }
        } else {
            final org.bukkit.Server server = CommandSupport.server(sender);
            viewers = (server == null) ? List.of() : List.copyOf(server.getOnlinePlayers());
            if (viewers.isEmpty()) {
                return CommandSupport.error(sender,
                        "The particle was not visible for anybody (no online players).");
            }
        }
        final int delivered;
        try {
            delivered = WorldEffects.particles(ExecuteCommand.commandDimension(sender), viewers,
                    particle.type(), particle.data(), position, dx, dy, dz, speed, count, force);
        } catch (IllegalArgumentException | IllegalStateException | LinkageError unavailable) {
            return CommandSupport.error(sender, "Particle delivery failed: " + unavailable.getMessage());
        }
        CommandResults.report(delivered);
        if (delivered == 0) {
            return CommandSupport.error(sender, "The particle was not visible for anybody in this dimension");
        }
        CommandSupport.send(sender, "Displaying particle " + particleKey + " for " + delivered
                + " player(s)");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return ParticleRegistryIds.namesStartingWith(args[0], Integer.MAX_VALUE);
        }
        if (args.length >= 2 && args.length <= 4) return List.of("~", "~0", "^");
        if (args.length == 10) {
            return List.of("force", "normal");
        }
        if (args.length == 11) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
