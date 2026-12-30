package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.WorldEffects;
import com.mcchajian.rt.command.CommandResults;

/**
 * {@code /playsound <sound> [<source> [<targets> [pos] [volume] [pitch] [minVolume]]]} ——
 * 通过真实 {@code sound_effect(0x73)} 包播放音效。
 *
 * <p><b>真实路径</b>：按 774 实测布局在 Java 侧编码 payload（Holder id+1 / SoundSource
 * ordinal / 1/8 格定点坐标 / volume / pitch / seed），经
 * {@link WorldEffects} 定向发给目标玩家连接（不在本地
 * 伪造播放状态）。包布局与 SoundSource ordinal 的真源见
 * {@code native/src/net/play_state.h} 的 {@code sound_effect(0x73)} 注释。
 *
 * <p><b>声音注册表（第五轮补齐）</b>：{@link SoundRegistryIds} 收录 1.21.11（774）
 * {@code BuiltInRegistries.SOUND_EVENT} 全量 1838 条 name→numeric id（数据源：
 * {@code J:/MC-chajian/build/tmp/sound_dump/sound_ids.tsv}，由 {@code DumpSounds} 对
 * Paper 1.21.11 服务端实际注册序导出；与 native {@code play_state.h} 已固化的 10 个常量
 * 逐条核对一致）。已注册声音使用数值 Holder，资源包声音使用完整标识符。
 * 省略来源时使用 master，省略目标时仅发送给玩家执行者。
 *
 * <p>位置来自执行源，支持相对与局部坐标。按实际执行维度与音量计算听众，
 * 超距时仅在指定正 {@code minVolume} 后为该听众单独重算播放位置与音量。
 *
 * <p>权限：{@code minecraft.command.playsound}（默认 OP）。
 */
public final class PlaysoundCommand implements BuiltinCommand {

    /** vanilla {@code playsound}/{@code stopsound} source 字面量（命令补全序）。 */
    static final List<String> SOURCE_LITERALS = List.of(
            "master", "music", "record", "weather", "block", "hostile", "neutral", "player",
            "ambient", "voice", "ui");

    static Integer sourceId(final String raw) {
        return WorldEffects.sourceId(raw);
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
        return "/playsound <sound> [<source> [<targets> [x y z] [volume] [pitch] [minVolume]]]";
    }

    @Override
    public String description() {
        return "向目标玩家发送真实 sound_effect(0x73) 音效包（1.21.11 sound 注册表 1838 条）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0 || args.length == 4 || args.length == 5
                || args.length > 9) {
            return CommandSupport.usage(sender, this);
        }
        final String soundKey = WorldEffects.identifier(args[0]);
        if (soundKey == null) {
            return CommandSupport.error(sender, "Invalid sound identifier: " + args[0]);
        }
        final Integer soundId = SoundRegistryIds.id(soundKey);
        final String soundName = soundId == null ? soundKey : SoundRegistryIds.normalize(soundKey);
        final String sourceName = args.length >= 2 ? CommandSupport.lower(args[1]) : "master";
        final Integer sourceId = sourceId(sourceName);
        if (sourceId == null) {
            return CommandSupport.error(sender, "Unknown sound source: " + args[1]
                    + " (expected master|music|record|weather|block|hostile|neutral|player|"
                    + "ambient|voice|ui)");
        }
        final Location origin = ExecuteCommand.commandOrigin(sender);
        final Location position;
        try {
            position = args.length >= 6 ? ExecuteCommand.commandPosition(
                    CommandSupport.senderPlayer(sender), origin, args, 3) : origin;
        } catch (IllegalArgumentException invalid) {
            return CommandSupport.error(sender, "Invalid sound position: " + invalid.getMessage());
        }
        double volume = 1.0d;
        double pitch = 1.0d;
        double minVolume = 0.0d;
        if (args.length >= 7) {
            final Double v = CommandSupport.parseDouble(args[6]);
            if (v == null || v.doubleValue() < 0.0d || !Float.isFinite(v.floatValue())) {
                return CommandSupport.error(sender, "Invalid volume: " + args[6]
                        + " (expected a number >= 0)");
            }
            volume = v.doubleValue();
        }
        if (args.length >= 8) {
            final Double p = CommandSupport.parseDouble(args[7]);
            if (p == null || p.doubleValue() < 0.0d || p.doubleValue() > 2.0d) {
                return CommandSupport.error(sender, "Invalid pitch: " + args[7]
                        + " (expected 0..2)");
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
        final List<Player> targets;
        if (args.length < 3) {
            Player self = CommandSupport.senderPlayer(sender);
            if (self == null) return CommandSupport.error(sender, "An implicit sound target requires a player");
            targets = List.of(self);
        } else {
            final String targetToken = args[2];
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
        }
        if (position == null) {
            return CommandSupport.error(sender, "You must specify a position when running /playsound from the console.");
        }
        final int delivered;
        try {
            delivered = WorldEffects.sound(ExecuteCommand.commandDimension(sender), targets, position,
                    soundName, sourceId, (float) volume, (float) pitch, (float) minVolume);
        } catch (IllegalArgumentException | IllegalStateException | LinkageError unavailable) {
            return CommandSupport.error(sender, "Sound delivery failed: " + unavailable.getMessage());
        }
        CommandResults.report(delivered);
        if (delivered == 0) {
            return CommandSupport.error(sender, "No sound packet was delivered (no listener in range in this dimension)");
        }
        final String holder = soundId == null ? "inline" : "id=" + soundId;
        CommandSupport.send(sender, "Played sound '" + soundName + "' (" + holder
                + ", source=" + sourceName + ") for " + delivered + " player(s)");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return SoundRegistryIds.namesStartingWith(args[0], 1000);
        }
        if (args.length == 2) {
            return SOURCE_LITERALS;
        }
        if (args.length == 3) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length >= 4 && args.length <= 6) {
            return List.of("~", "~0", "^");
        }
        if (args.length == 7) {
            return List.of("1.0", "0.5");
        }
        if (args.length == 8) {
            return List.of("1.0", "1.2");
        }
        if (args.length == 9) return List.of("0", "0.5", "1");
        return List.of();
    }
}
