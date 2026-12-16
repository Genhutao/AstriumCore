package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;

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
 *   <li><b>注册表</b>：{@link ParticleRegistryIds}（{@code build/tmp/particle_dump/particle_ids.tsv}
 *       实测导出：115 类 = 97 个 SimpleParticleType + 18 个带参类型）。只真实编码 97 个
 *       简单粒子；带参类型（dust/block/…）的 options 布局未编码，明确拒绝（不猜）。</li>
 *   <li><b>命令语法/权限</b>：反编译 {@code server/commands/ParticleCommand.java}：
 *       {@code <name> [<pos>] [<delta> <speed> <count> [force|normal] [<viewers>]]}，
 *       默认 viewers = 全体在线玩家，{@code force} 即包的 {@code overrideLimiter}，
 *       {@code alwaysShow} 恒为 false；权限 {@code LEVEL_GAMEMASTERS}
 *       → {@code minecraft.command.particle}。</li>
 * </ul>
 *
 * <p>发送走 {@link NativeBridge#sendPlayPacket(int, int, byte[])} 定向到每个 viewer 连接
 * （native {@code play_send_encoded_packet} 按 entity id 查 PLAY 槽直发），不在本地伪造
 * 粒子状态。
 *
 * <p><b>诚实边界</b>：坐标支持绝对与 {@code ~}/{@code ~n}（players 相对自身位置，
 * 控制台相对坐标报错）；{@code ^ ^ ^} 局部坐标不受支持并明确报错；{@code delta} 中的
 * {@code ~}/{@code ~n} 按偏移量（以 0 为基准）解释；带参粒子类型明确拒绝。
 *
 * <p>权限：{@code minecraft.command.particle}（默认 OP）。
 */
public final class ParticleCommand implements BuiltinCommand {

    /** 774 clientbound level_particles 包 ID（ids_result.txt:49）。 */
    private static final int PACKET_LEVEL_PARTICLES = 0x2E;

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
        return "向玩家发送真实 level_particles(0x2E) 粒子包（97 个简单粒子类型）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0 || args.length == 2 || args.length == 3
                || (args.length >= 5 && args.length <= 8) || args.length > 11) {
            return CommandSupport.usage(sender, this);
        }
        final String nameToken = args[0];
        final Integer particleId = ParticleRegistryIds.simpleId(nameToken);
        if (particleId == null) {
            if (ParticleRegistryIds.isComplex(nameToken)) {
                return CommandSupport.error(sender, "Particle '" + nameToken
                        + "' requires options; complex particle option encoding is not"
                        + " implemented (only " + ParticleRegistryIds.simpleCount()
                        + " simple particle types are sent)");
            }
            return CommandSupport.error(sender, "Unknown particle: " + nameToken
                    + " (1.21.11 particle registry snapshot has "
                    + ParticleRegistryIds.simpleCount()
                    + " simple types; complex types need options; use tab completion)");
        }
        final String particleKey = ParticleRegistryIds.key(nameToken);
        final Player self = CommandSupport.senderPlayer(sender);
        final Location base = (self == null) ? null : self.getLocation();

        // ---- 位置与散布：[pos] 省略时用玩家自身位置（控制台必须给坐标） ----
        double x;
        double y;
        double z;
        double dx = 0.0d;
        double dy = 0.0d;
        double dz = 0.0d;
        double speed = 0.0d;
        int count = 0;
        boolean force = false;
        if (args.length == 1) {
            if (base == null) {
                return CommandSupport.error(sender, "You must specify a position when running"
                        + " /" + name() + " from the console.");
            }
            x = base.getX();
            y = base.getY();
            z = base.getZ();
        } else {
            if (base == null && hasRelative(args[1], args[2], args[3])) {
                return CommandSupport.error(sender, "Cannot resolve relative coordinates (~)"
                        + " without a command source position (console must use absolute"
                        + " coordinates).");
            }
            final Double px = parseCoord(args[1], base == null ? 0.0d : base.getX(), base != null);
            final Double py = parseCoord(args[2], base == null ? 0.0d : base.getY(), base != null);
            final Double pz = parseCoord(args[3], base == null ? 0.0d : base.getZ(), base != null);
            if (px == null || py == null || pz == null) {
                final String bad = (px == null) ? args[1] : ((py == null) ? args[2] : args[3]);
                return CommandSupport.error(sender, coordinateError(bad));
            }
            x = px.doubleValue();
            y = py.doubleValue();
            z = pz.doubleValue();
        }
        if (args.length >= 9) {
            final Double qx = parseCoord(args[4], 0.0d, true);
            final Double qy = parseCoord(args[5], 0.0d, true);
            final Double qz = parseCoord(args[6], 0.0d, true);
            if (qx == null || qy == null || qz == null) {
                final String bad = (qx == null) ? args[4] : ((qy == null) ? args[5] : args[6]);
                return CommandSupport.error(sender, coordinateError(bad));
            }
            dx = qx.doubleValue();
            dy = qy.doubleValue();
            dz = qz.doubleValue();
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
        final byte[] payload = encode(force, x, y, z, dx, dy, dz, speed, count,
                particleId.intValue());
        int delivered = 0;
        String lastError = null;
        for (final Player viewer : viewers) {
            if (viewer == null) {
                continue;
            }
            final int entityId = (viewer instanceof McPlayer)
                    ? ((McPlayer) viewer).getNetworkEntityId() : 0;
            if (entityId <= 0) {
                continue; // 无真实连接：不伪造送达
            }
            try {
                final int rc = NativeBridge.sendPlayPacket(entityId, PACKET_LEVEL_PARTICLES,
                        payload);
                if (rc > 0) {
                    delivered++;
                } else if (rc < 0) {
                    lastError = "NativeBridge.sendPlayPacket rejected particle payload (rc="
                            + rc + ")";
                }
            } catch (LinkageError | RuntimeException ex) {
                lastError = "Particle packet channel unavailable: " + ex;
            }
        }
        if (delivered == 0) {
            return CommandSupport.error(sender, "The particle was not visible for anybody"
                    + (lastError == null ? " (viewers have no active PLAY connection)"
                            : " (" + lastError + ")"));
        }
        CommandSupport.send(sender, "Displaying particle " + particleKey + " for " + delivered
                + " player(s)");
        return true;
    }

    private static boolean hasRelative(final String... tokens) {
        for (final String token : tokens) {
            if (token != null && token.startsWith("~")) {
                return true;
            }
        }
        return false;
    }

    private static String coordinateError(final String token) {
        if (token != null && token.startsWith("^")) {
            return "Local coordinates (^) are not supported by /particle: " + token
                    + " (use absolute or ~ coordinates)";
        }
        return "Invalid coordinate: " + token;
    }

    /**
     * 坐标解析：绝对数值；{@code ~}（基准）与 {@code ~n}（基准 + n，需 hasBase）。
     * 局部坐标 {@code ^} 与非法数值返回 null。
     */
    private static Double parseCoord(final String token, final double base,
                                     final boolean hasBase) {
        if (token == null || token.isEmpty() || token.charAt(0) == '^') {
            return null;
        }
        if (token.charAt(0) == '~') {
            if (!hasBase) {
                return null;
            }
            if (token.length() == 1) {
                return Double.valueOf(base);
            }
            final Double off = CommandSupport.parseDouble(token.substring(1));
            return (off == null) ? null : Double.valueOf(base + off.doubleValue());
        }
        return CommandSupport.parseDouble(token);
    }

    /**
     * 774 level_particles payload：bool overrideLimiter(force) + bool alwaysShow(false)
     * + f64 x,y,z + f32 xDist,yDist,zDist + f32 maxSpeed + i32 count + VarInt particleId。
     */
    private static byte[] encode(final boolean force, final double x, final double y,
                                 final double z, final double dx, final double dy,
                                 final double dz, final double speed, final int count,
                                 final int particleId) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        out.write(force ? 1 : 0);
        out.write(0); // alwaysShow：vanilla ParticleCommand 恒传 false
        writeDouble(out, x);
        writeDouble(out, y);
        writeDouble(out, z);
        writeFloat(out, (float) dx);
        writeFloat(out, (float) dy);
        writeFloat(out, (float) dz);
        writeFloat(out, (float) speed);
        writeInt(out, count);
        writeVarInt(out, particleId);
        return out.toByteArray();
    }

    private static void writeVarInt(final ByteArrayOutputStream out, int value) {
        while ((value & ~0x7f) != 0) {
            out.write((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static void writeInt(final ByteArrayOutputStream out, final int value) {
        out.write((value >>> 24) & 0xff);
        out.write((value >>> 16) & 0xff);
        out.write((value >>> 8) & 0xff);
        out.write(value & 0xff);
    }

    private static void writeFloat(final ByteArrayOutputStream out, final float value) {
        writeInt(out, Float.floatToIntBits(value));
    }

    private static void writeDouble(final ByteArrayOutputStream out, final double value) {
        final long bits = Double.doubleToLongBits(value);
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((bits >>> shift) & 0xff));
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return ParticleRegistryIds.namesStartingWith(args[0], 100);
        }
        if (args.length == 10) {
            return List.of("force", "normal");
        }
        if (args.length == 11) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
