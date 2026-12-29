package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.bukkit.McBlock;
import com.mcchajian.rt.bukkit.McWorld;

/**
 * {@code /fill <x1> <y1> <z1> <x2> <y2> <z2> <block>[state] [mode] [filter]} —— 真实区域填充。
 *
 * <p><b>写入路径</b>：逐格走 {@link McBlock#setBlockState(int, boolean)}（
 * BlockPlaceEvent → StoreView/WorldView 权威写入 → Block Update(0x08)），与
 * {@code /setblock} 同源；方块与属性解析走 {@link BlockStates}（真实注册表）。
 *
 * <p><b>模式</b>（对齐 vanilla {@code FillCommand}）：
 * <ul>
 *   <li>{@code replace}（默认）：替换全部（或仅匹配 {@code replace <filter>} 的方块）；</li>
 *   <li>{@code keep}：只填空格（air / cave_air / void_air）；</li>
 *   <li>{@code hollow}：外壳写目标方块、内部写空气；</li>
 *   <li>{@code outline}：只写外壳，内部保持不动；</li>
 *   <li>{@code destroy}：写入目标方块，并把被替换的原方块作为真实掉落物实体生成
 *       （与玩家破块掉落同一材料语义；无 item 映射的原方块不掉落）。</li>
 * </ul>
 *
 * <p><b>上限</b>：体积不得超过 gamerule {@code max_block_modifications}
 * （{@link McWorld#maxBlockModifications()}；默认 32768），超限报 vanilla
 * {@code Too many blocks in the specified area}。该规则可用
 * {@code /gamerule max_block_modifications <n>} 真实调整（/fill 立即生效）。
 *
 * <p><b>过滤谓词</b>：支持 {@code <block>[props]}（属性为子集匹配：只比较显式写出的属性）；
 * 标签 {@code #tag} 与 NBT 谓词没有数据源，明确拒绝（不静默忽略过滤条件）。
 *
 * <p>权限：{@code minecraft.command.fill}（默认 OP；vanilla 权限等级 2）。
 */
public final class FillCommand implements BuiltinCommand {

    private static final List<String> MODES = List.of("replace", "destroy", "keep", "hollow", "outline");

    private enum Mode {
        REPLACE, DESTROY, KEEP, HOLLOW, OUTLINE
    }

    @Override
    public String name() {
        return "fill";
    }

    @Override
    public String permission() {
        return "minecraft.command.fill";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/fill <x1> <y1> <z1> <x2> <y2> <z2> <block>[state] "
                + "[replace|destroy|keep|hollow|outline]";
    }

    @Override
    public String description() {
        return "真实填充区域方块（支持属性、模式与 replace 过滤）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 7 || args.length > 9) {
            return CommandSupport.usage(sender, this);
        }
        final int[] coords = new int[6];
        for (int i = 0; i < 6; i++) {
            final Integer parsed = CommandSupport.parseInt(args[i]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid coordinate: " + args[i]);
            }
            coords[i] = parsed.intValue();
        }
        // 先做纯语法/模式校验（不依赖世界），再解析世界与方块注册表。
        Mode mode = Mode.REPLACE;
        String filterToken = null;
        if (args.length >= 8) {
            final String modeToken = CommandSupport.lower(args[7]);
            if ("replace".equals(modeToken)) {
                if (args.length == 9) {
                    filterToken = args[8];
                }
            } else if (MODES.contains(modeToken)) {
                if (args.length == 9) {
                    return CommandSupport.error(sender, "Filter is only supported with replace mode: "
                            + "unexpected argument '" + args[8] + "'");
                }
                switch (modeToken) {
                    case "destroy":
                        mode = Mode.DESTROY;
                        break;
                    case "keep":
                        mode = Mode.KEEP;
                        break;
                    case "hollow":
                        mode = Mode.HOLLOW;
                        break;
                    case "outline":
                        mode = Mode.OUTLINE;
                        break;
                    default:
                        mode = Mode.REPLACE;
                        break;
                }
            } else {
                return CommandSupport.error(sender, "Unknown fill mode: " + args[7]
                        + " (expected replace|destroy|keep|hollow|outline)");
            }
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final BlockStates.Resolved resolved;
        final BlockStates.Resolved filter;
        try {
            resolved = BlockStates.resolve(args[6]);
            filter = (filterToken == null) ? null : BlockStates.resolveFilter(filterToken);
        } catch (BlockStates.BlockStateException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }

        final int minX = Math.min(coords[0], coords[3]);
        final int minY = Math.min(coords[1], coords[4]);
        final int minZ = Math.min(coords[2], coords[5]);
        final int maxX = Math.max(coords[0], coords[3]);
        final int maxY = Math.max(coords[1], coords[4]);
        final int maxZ = Math.max(coords[2], coords[5]);

        final long volume = (long) (maxX - minX + 1) * (long) (maxY - minY + 1)
                * (long) (maxZ - minZ + 1);
        final int limit = blockLimit(world);
        if (volume > limit) {
            return CommandSupport.error(sender, "Too many blocks in the specified area (maximum "
                    + limit + ", but specified " + volume + ")");
        }
        // vanilla 对 from / to 两个角做已装载校验（装载区按 chunk 对齐，角在内则整盒在内）。
        final String fromError = BlockStates.positionError(world, coords[0], coords[1], coords[2]);
        if (fromError != null) {
            return CommandSupport.error(sender, fromError);
        }
        final String toError = BlockStates.positionError(world, coords[3], coords[4], coords[5]);
        if (toError != null) {
            return CommandSupport.error(sender, toError);
        }
        if (!(world.getBlockAt(minX, minY, minZ) instanceof McBlock)) {
            return CommandSupport.error(sender,
                    "No blocks were filled (world does not provide McBlock handles)");
        }

        final int airState = BlockStates.airState();
        int filled = 0;
        int writeFailures = 0;
        int drops = 0;
        String dropError = null;
        boolean dropsStopped = false;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    final Block block = world.getBlockAt(x, y, z);
                    final McBlock mcBlock = (McBlock) block;
                    final int oldState = mcBlock.rawStateId();
                    if (filter != null && !BlockStates.matches(filter, oldState)) {
                        continue;
                    }
                    final boolean interior = x != minX && x != maxX
                            && y != minY && y != maxY
                            && z != minZ && z != maxZ;
                    final int targetState;
                    switch (mode) {
                        case KEEP:
                            if (!BlockStates.isAir(oldState)) {
                                continue;
                            }
                            targetState = resolved.state;
                            break;
                        case OUTLINE:
                            if (interior) {
                                continue;
                            }
                            targetState = resolved.state;
                            break;
                        case HOLLOW:
                            targetState = interior ? airState : resolved.state;
                            break;
                        case DESTROY:
                        case REPLACE:
                        default:
                            targetState = resolved.state;
                            break;
                    }
                    final boolean written;
                    try {
                        written = mcBlock.setBlockState(targetState, true);
                    } catch (RuntimeException ex) {
                        writeFailures++;
                        continue;
                    }
                    if (!written) {
                        writeFailures++;
                        continue;
                    }
                    filled++;
                    if (mode == Mode.DESTROY && !dropsStopped && !BlockStates.isAir(oldState)) {
                        try {
                            if (BlockStates.dropBlock(world, x, y, z, oldState,
                                    BlockStates.blockIdOfState(oldState))) {
                                drops++;
                            }
                        } catch (BlockStates.BlockStateException ex) {
                            dropError = ex.getMessage();
                            dropsStopped = true;
                        }
                    }
                }
            }
        }
        if (filled == 0) {
            return CommandSupport.error(sender, "No blocks were filled");
        }
        final StringBuilder message = new StringBuilder("Successfully filled ")
                .append(filled).append(" block(s)");
        if (dropError != null) {
            message.append(" (").append(drops).append(" block drop(s) spawned; further drops stopped: ")
                    .append(dropError).append(")");
        }
        CommandSupport.send(sender, message.toString());
        com.mcchajian.rt.command.CommandResults.report(filled);
        return true;
    }

    /** 当前生效的 fill 体积上限（gamerule max_block_modifications；默认 32768）。 */
    private static int blockLimit(final World world) {
        if (world instanceof McWorld) {
            try {
                return ((McWorld) world).maxBlockModifications();
            } catch (RuntimeException ignored) {
                // 回退到通用读取
            }
        }
        try {
            final String raw = world.getGameRuleValue("max_block_modifications");
            if (raw != null) {
                return Math.max(1, Integer.parseInt(raw.trim()));
            }
        } catch (RuntimeException ignored) {
            // 无 level.dat / 无 gamerule 数据源：vanilla 默认
        }
        return 32768;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 7) {
            return BlockStates.blockNames();
        }
        if (args.length == 8) {
            return MODES;
        }
        if (args.length == 9) {
            final String modeToken = (args[7] == null) ? "" : args[7].toLowerCase(Locale.ENGLISH);
            if ("replace".equals(modeToken)) {
                return BlockStates.blockNames();
            }
        }
        return List.of();
    }
}
