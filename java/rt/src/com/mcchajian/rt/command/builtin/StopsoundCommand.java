package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;

/**
 * {@code /stopsound <targets> [<source>] [<sound>]} / {@code /stopsound <targets> * <sound>} ——
 * 通过真实 {@code stop_sound(0x75)} 包停止目标玩家的音效。
 *
 * <p><b>真源（非猜测）</b>：
 * <ul>
 *   <li><b>包 ID 0x75</b>：774 协议 clientbound 注册表实测表
 *       {@code J:/MC-chajian/build/tmp/play_keepalive/ids_result.txt:120}
 *       （{@code 0x75 clientbound/minecraft:stop_sound}，由 {@code DumpIds} 对 Paper
 *       1.21.11 的 {@code GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets(...)}
 *       原样导出；相邻 {@code 0x73 sound}、{@code 0x74 start_configuration}、
 *       {@code 0x76 store_cookie} 同表）。反编译真源：
 *       {@code net/minecraft/network/protocol/game/GamePacketTypes.java:120}
 *       {@code CLIENTBOUND_STOP_SOUND = createClientbound("stop_sound")}，
 *       {@code GameProtocols.java:249} 将其注册进 clientbound 表。</li>
 *   <li><b>payload 布局</b>：Paper 1.21.11 反编译
 *       {@code ClientboundStopSoundPacket#write}（{@code .../game/ClientboundStopSoundPacket.java}）：
 *       {@code u8 flags}（{@code HAS_SOURCE=1}, {@code HAS_SOUND=2}）；
 *       {@code flags&1} → {@code VarInt(SoundSource ordinal)}；
 *       {@code flags&2} → {@code Identifier}（{@code writeIdentifier → writeUtf}：
 *       {@code VarInt(字节长度) + UTF-8}，如 {@code minecraft:block.chest.open}）。
 *       三态：{@code 0}=全部停止；{@code 1}=按 source；{@code 2}=按 sound（无 source）；
 *       {@code 3}=source + sound。{@code writeEnum} 即 {@code writeVarInt(ordinal)}；
 *       {@code SoundSource} ordinal 与 {@link PlaysoundCommand#SOURCE_LITERALS} 一致
 *       （master=0 … ui=10，反编译 {@code sounds/SoundSource.java}）。</li>
 *   <li><b>命令语法/权限</b>：反编译 {@code server/commands/StopSoundCommand.java}：
 *       {@code <targets>}（不带后两个参数 = 全部停止）、
 *       {@code <targets> * <sound>}（无 source 的 sound）、
 *       {@code <targets> <source> [<sound>]}；权限 {@code LEVEL_GAMEMASTERS}
 *       → {@code minecraft.command.stopsound}。<sound> 是 {@code IdentifierArgument.id()}：
 *       按 {@code Identifier.parse} 规则校验（默认命名空间 {@code minecraft}；
 *       namespace {@code [a-z0-9_.-]}、path {@code [a-z0-9/._-]}），不要求注册表存在
 *       （与 vanilla 一致：包内携带 Identifier，由客户端决定是否匹配）。</li>
 * </ul>
 *
 * <p>发送走 {@link NativeBridge#sendPlayPacket(int, int, byte[])} 定向到每个目标连接
 * （{@code target_entity_id>0} → native {@code play_send_encoded_packet} 按 entity id
 * 查 PLAY 槽直发并加 774 帧），不在本地伪造"已停止"状态。
 *
 * <p>权限：{@code minecraft.command.stopsound}（默认 OP）。
 */
public final class StopsoundCommand implements BuiltinCommand {

    /** 774 clientbound stop_sound 包 ID（ids_result.txt:120 + GameProtocols 注册表）。 */
    private static final int PACKET_STOP_SOUND = 0x75;
    private static final int HAS_SOURCE = 1;
    private static final int HAS_SOUND = 2;

    @Override
    public String name() {
        return "stopsound";
    }

    @Override
    public String permission() {
        return "minecraft.command.stopsound";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/stopsound <targets> [<source>] [<sound>] | /stopsound <targets> * <sound>";
    }

    @Override
    public String description() {
        return "向目标玩家发送真实 stop_sound(0x75) 包（全部/按 source/按 sound）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 1 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final String targetToken = args[0];
        Integer sourceId = null;
        String sourceName = null;
        String soundKey = null;
        if (args.length == 2 || args.length == 3) {
            final String sourceToken = CommandSupport.lower(args[1]);
            if ("*".equals(sourceToken)) {
                // vanilla: <targets> * <sound> —— '*' 后必须跟 sound，不能单独使用。
                if (args.length != 3) {
                    return CommandSupport.error(sender,
                            "Missing sound after '*': usage /stopsound <targets> * <sound>");
                }
            } else if (PlaysoundCommand.SOURCE_LITERALS.contains(sourceToken)) {
                sourceId = PlaysoundCommand.sourceId(sourceToken);
                sourceName = sourceToken;
            } else {
                return CommandSupport.error(sender, "Unknown sound source: " + args[1]
                        + " (expected *|" + String.join("|", PlaysoundCommand.SOURCE_LITERALS)
                        + ")");
            }
        }
        if (args.length == 3) {
            final String soundToken = args[2];
            soundKey = parseIdentifier(soundToken);
            if (soundKey == null) {
                return CommandSupport.error(sender, "Invalid sound identifier: " + soundToken
                        + " (expected <namespace>:<path>, e.g. minecraft:block.chest.open;"
                        + " namespace [a-z0-9_.-], path [a-z0-9/._-])");
            }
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
        final byte[] payload = encode(sourceId, soundKey);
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
            try {
                final int rc = NativeBridge.sendPlayPacket(entityId, PACKET_STOP_SOUND, payload);
                if (rc > 0) {
                    delivered++;
                } else if (rc < 0) {
                    lastError = "NativeBridge.sendPlayPacket rejected stop-sound payload (rc="
                            + rc + ")";
                }
            } catch (LinkageError | RuntimeException ex) {
                lastError = "Stop-sound packet channel unavailable: " + ex;
            }
        }
        if (delivered == 0) {
            return CommandSupport.error(sender, "No stop-sound packet was delivered"
                    + (lastError == null ? " (targets have no active PLAY connection)"
                            : " (" + lastError + ")"));
        }
        // 回执措辞对齐 vanilla en_us（commands.stopsound.success.*），追加真实送达数。
        final String suffix = " for " + delivered + " player(s)";
        if (sourceName != null && soundKey != null) {
            CommandSupport.send(sender, "Stopped sound '" + soundKey + "' on source '"
                    + sourceName + "'" + suffix);
        } else if (sourceName != null) {
            CommandSupport.send(sender, "Stopped all '" + sourceName + "' sounds" + suffix);
        } else if (soundKey != null) {
            CommandSupport.send(sender, "Stopped sound '" + soundKey + "'" + suffix);
        } else {
            CommandSupport.send(sender, "Stopped all sounds" + suffix);
        }
        return true;
    }

    /**
     * 按 {@code Identifier.parse}（Paper 1.21.11 反编译 {@code resources/Identifier.java}）
     * 解析 sound 标识符：无冒号/以冒号开头 → 默认命名空间 {@code minecraft}；
     * 校验 namespace（{@code [a-z0-9_.-]}）与 path（{@code [a-z0-9/._-]}，非空），
     * 返回规范形式 {@code namespace:path}；非法返回 null。不查注册表（vanilla 同语义）。
     */
    static String parseIdentifier(final String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 32767) {
            return null;
        }
        String namespace;
        String path;
        final int colon = raw.indexOf(':');
        if (colon < 0) {
            namespace = "minecraft";
            path = raw;
        } else if (colon == 0) {
            namespace = "minecraft";
            path = raw.substring(1);
        } else {
            namespace = raw.substring(0, colon);
            path = raw.substring(colon + 1);
        }
        if (namespace.isEmpty() || path.isEmpty() || !isValidNamespace(namespace)
                || !isValidPath(path)) {
            return null;
        }
        return namespace + ":" + path;
    }

    private static boolean isValidNamespace(final String value) {
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '.')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidPath(final String value) {
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '.' || ch == '/')) {
                return false;
            }
        }
        return true;
    }

    /** ClientboundStopSoundPacket#write：u8 flags + 可选 VarInt(source) + 可选 Identifier。 */
    private static byte[] encode(final Integer sourceId, final String soundKey) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        int flags = 0;
        if (sourceId != null) {
            flags |= HAS_SOURCE;
        }
        if (soundKey != null) {
            flags |= HAS_SOUND;
        }
        out.write(flags);
        if (sourceId != null) {
            writeVarInt(out, sourceId.intValue());
        }
        if (soundKey != null) {
            final byte[] bytes = soundKey.getBytes(StandardCharsets.UTF_8);
            writeVarInt(out, bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        return out.toByteArray();
    }

    private static void writeVarInt(final ByteArrayOutputStream out, int value) {
        while ((value & ~0x7f) != 0) {
            out.write((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        out.write(value);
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
            final List<String> candidates = new ArrayList<>();
            candidates.add("*");
            candidates.addAll(PlaysoundCommand.SOURCE_LITERALS);
            return candidates;
        }
        if (args.length == 3) {
            return SoundRegistryIds.namesStartingWith(args[2], 100);
        }
        return List.of();
    }
}
