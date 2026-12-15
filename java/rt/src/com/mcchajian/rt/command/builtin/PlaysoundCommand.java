package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;

/**
 * {@code /playsound <sound> <source> <targets> [pos] [volume] [pitch] [minVolume]} ——
 * 通过真实 {@code sound_effect(0x73)} 包播放音效。
 *
 * <p><b>真实路径</b>：按 774 实测布局在 Java 侧编码 payload（Holder id+1 / SoundSource
 * ordinal / 1/8 格定点坐标 / volume / pitch / seed），经
 * {@link NativeBridge#sendPlayPacket(int, int, byte[])} 定向发给目标玩家连接（不在本地
 * 伪造播放状态）。包布局与 SoundSource ordinal 的真源见
 * {@code native/src/net/play_state.h} 的 {@code sound_effect(0x73)} 注释。
 *
 * <p><b>诚实边界（声音注册表）</b>：本运行时没有完整 sound 名字→numeric registry id
 * 表；这里仅内置 native 已固化验证的 10 个 sound id（block.chest.open 等）。其他声音名
 * 明确报 {@code Unknown sound}，不猜测 id。{@code minVolume} 只做 0..1 校验——0x73 包
 * 本身不带 minVolume，本实现按目标列表直接投递，不模拟距离衰减筛选。
 *
 * <p>权限：{@code minecraft.command.playsound}（默认 OP）。
 */
public final class PlaysoundCommand implements BuiltinCommand {

    /** 774 clientbound sound_effect 包 ID（native play_state.h 实测冻结）。 */
    private static final int PACKET_SOUND_EFFECT = 0x73;

    /** 已由 native 常量化验证的 sound 名 → 774 注册表数值 id（见 play_state.h:435-445）。 */
    private static final Map<String, Integer> SOUND_IDS = new LinkedHashMap<>();
    /** vanilla {@code playsound} source 字面量 → SoundSource ordinal（play_state.h:419-431）。 */
    private static final Map<String, Integer> SOURCE_IDS = new LinkedHashMap<>();

    static {
        SOUND_IDS.put("block.grass.break", Integer.valueOf(722));
        SOUND_IDS.put("block.chest.open", Integer.valueOf(329));
        SOUND_IDS.put("block.chest.close", Integer.valueOf(327));
        SOUND_IDS.put("block.stone.break", Integer.valueOf(1535));
        SOUND_IDS.put("block.stone.place", Integer.valueOf(1540));
        SOUND_IDS.put("entity.player.attack.strong", Integer.valueOf(1244));
        SOUND_IDS.put("entity.player.hurt", Integer.valueOf(1251));
        SOUND_IDS.put("entity.zombie.hurt", Integer.valueOf(1807));
        SOUND_IDS.put("entity.zombie.death", Integer.valueOf(1800));
        SOUND_IDS.put("entity.skeleton.hurt", Integer.valueOf(1429));

        SOURCE_IDS.put("master", Integer.valueOf(0));
        SOURCE_IDS.put("music", Integer.valueOf(1));
        SOURCE_IDS.put("record", Integer.valueOf(2));
        SOURCE_IDS.put("records", Integer.valueOf(2));
        SOURCE_IDS.put("weather", Integer.valueOf(3));
        SOURCE_IDS.put("block", Integer.valueOf(4));
        SOURCE_IDS.put("blocks", Integer.valueOf(4));
        SOURCE_IDS.put("hostile", Integer.valueOf(5));
        SOURCE_IDS.put("neutral", Integer.valueOf(6));
        SOURCE_IDS.put("player", Integer.valueOf(7));
        SOURCE_IDS.put("players", Integer.valueOf(7));
        SOURCE_IDS.put("ambient", Integer.valueOf(8));
        SOURCE_IDS.put("voice", Integer.valueOf(9));
        SOURCE_IDS.put("ui", Integer.valueOf(10));
    }

    @Override
    public String name() {
        return "playsound";
    }

    @Override
    public String permission() {
        return "minecraft.command.playsound";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/playsound <sound> <source> <targets> [x y z] [volume] [pitch] [minVolume]";
    }

    @Override
    public String description() {
        return "向目标玩家发送真实 sound_effect(0x73) 音效包（10 个已验证 sound id）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 3 || args.length == 4 || args.length == 5
                || args.length > 9) {
            return CommandSupport.usage(sender, this);
        }
        final String soundToken = args[0];
        final String soundName = stripNamespace(soundToken);
        final Integer soundId = SOUND_IDS.get(soundName);
        if (soundId == null) {
            return CommandSupport.error(sender, "Unknown sound: " + soundToken
                    + " (this runtime has no full sound-name registry; " + SOUND_IDS.size()
                    + " verified sound ids are exposed: " + String.join(", ", SOUND_IDS.keySet())
                    + ")");
        }
        final String sourceName = CommandSupport.lower(args[1]);
        final Integer sourceId = SOURCE_IDS.get(sourceName);
        if (sourceId == null) {
            return CommandSupport.error(sender, "Unknown sound source: " + args[1]
                    + " (expected master|music|record|weather|block|hostile|neutral|player|"
                    + "ambient|voice|ui)");
        }
        boolean explicitPos = false;
        double px = 0.0d;
        double py = 0.0d;
        double pz = 0.0d;
        if (args.length >= 6) {
            final Player self = CommandSupport.senderPlayer(sender);
            final Location base = (self == null) ? null : self.getLocation();
            final Double x = parsePos(args[3], base == null ? 0.0d : base.getX(), base != null);
            final Double y = parsePos(args[4], base == null ? 0.0d : base.getY(), base != null);
            final Double z = parsePos(args[5], base == null ? 0.0d : base.getZ(), base != null);
            if (x == null || y == null || z == null) {
                final String bad = (x == null) ? args[3] : ((y == null) ? args[4] : args[5]);
                return CommandSupport.error(sender, "Invalid sound position: " + bad);
            }
            px = x.doubleValue();
            py = y.doubleValue();
            pz = z.doubleValue();
            explicitPos = true;
        }
        double volume = 1.0d;
        double pitch = 1.0d;
        double minVolume = 0.0d;
        if (args.length >= 7) {
            final Double v = CommandSupport.parseDouble(args[6]);
            if (v == null || v.doubleValue() < 0.0d || !Double.isFinite(v.doubleValue())) {
                return CommandSupport.error(sender, "Invalid volume: " + args[6]
                        + " (expected a number >= 0)");
            }
            volume = v.doubleValue();
        }
        if (args.length >= 8) {
            final Double p = CommandSupport.parseDouble(args[7]);
            if (p == null || p.doubleValue() <= 0.0d || !Double.isFinite(p.doubleValue())) {
                return CommandSupport.error(sender, "Invalid pitch: " + args[7]
                        + " (expected a number > 0)");
            }
            pitch = p.doubleValue();
        }
        if (args.length >= 9) {
            final Double m = CommandSupport.parseDouble(args[8]);
            if (m == null || m.doubleValue() < 0.0d || m.doubleValue() > 1.0d) {
                return CommandSupport.error(sender, "Invalid minVolume: " + args[8]
                        + " (expected 0..1)");
            }
            minVolume = m.doubleValue();
        }
        // 参数（音效/来源/位置/音量/音调）全部校验通过后再解析目标，避免非法参数被
        // "Player not found" 掩盖。
        final String targetToken = args[2];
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
        int delivered = 0;
        String lastError = null;
        for (final Player target : targets) {
            if (target == null) {
                continue;
            }
            final int entityId = (target instanceof McPlayer)
                    ? ((McPlayer) target).getNetworkEntityId() : 0;
            if (entityId <= 0) {
                continue; // 无真实连接：不伪造送达
            }
            final double sx;
            final double sy;
            final double sz;
            if (explicitPos) {
                sx = px;
                sy = py;
                sz = pz;
            } else {
                final Location loc = target.getLocation();
                if (loc == null) {
                    continue;
                }
                sx = loc.getX();
                sy = loc.getY();
                sz = loc.getZ();
            }
            final byte[] payload = encode(soundId.intValue(), sourceId.intValue(),
                    sx, sy, sz, volume, pitch);
            try {
                final int rc = NativeBridge.sendPlayPacket(entityId, PACKET_SOUND_EFFECT,
                        payload);
                if (rc > 0) {
                    delivered++;
                } else if (rc < 0) {
                    lastError = "NativeBridge.sendPlayPacket rejected sound payload (rc=" + rc
                            + ")";
                }
            } catch (LinkageError | RuntimeException ex) {
                lastError = "Sound packet channel unavailable: " + ex;
            }
        }
        if (delivered == 0) {
            return CommandSupport.error(sender, "No sound packet was delivered"
                    + (lastError == null ? " (targets have no active PLAY connection)"
                            : " (" + lastError + ")"));
        }
        CommandSupport.send(sender, "Played sound '" + soundName + "' (id=" + soundId
                + ", source=" + sourceName + ") for " + delivered + " player(s)"
                + (explicitPos ? "" : " at each target's position")
                + (minVolume > 0.0d ? " [minVolume validated; direct delivery]" : ""));
        return true;
    }

    /** 774 sound_effect payload：Holder(id+1)、source、i32×3 定点坐标(×8)、f32 volume/pitch、i64 seed。 */
    private static byte[] encode(final int soundId, final int source, final double x,
                                 final double y, final double z, final double volume,
                                 final double pitch) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        writeVarInt(out, soundId + 1);
        writeVarInt(out, source);
        writeInt(out, (int) (x * 8.0d));
        writeInt(out, (int) (y * 8.0d));
        writeInt(out, (int) (z * 8.0d));
        writeFloat(out, (float) volume);
        writeFloat(out, (float) pitch);
        writeLong(out, ThreadLocalRandom.current().nextLong());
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

    private static void writeLong(final ByteArrayOutputStream out, final long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xff));
        }
    }

    private static String stripNamespace(final String token) {
        final String lower = CommandSupport.lower(token);
        return lower.startsWith("minecraft:") ? lower.substring("minecraft:".length()) : lower;
    }

    private static Double parsePos(final String token, final double base, final boolean hasBase) {
        if (token == null || token.isEmpty()) {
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

    private static List<String> soundNames() {
        return new ArrayList<>(SOUND_IDS.keySet());
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return soundNames();
        }
        if (args.length == 2) {
            return List.of("master", "music", "record", "weather", "block", "hostile", "neutral",
                    "player", "ambient", "voice", "ui");
        }
        if (args.length == 3) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 6) {
            return List.of("~", "~0");
        }
        if (args.length == 7) {
            return List.of("1.0", "0.5");
        }
        if (args.length == 8) {
            return List.of("1.0", "1.2");
        }
        return List.of();
    }
}
