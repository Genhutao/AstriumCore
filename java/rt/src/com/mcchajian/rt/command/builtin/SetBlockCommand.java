package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.bukkit.McBlock;

/**
 * {@code /setblock <x> <y> <z> <block>[state] [replace|destroy|keep]} —— 真实写方块。
 *
 * <p><b>写入路径</b>：{@link McBlock#setBlockState(int, boolean)}（与 {@code Block#setType}
 * 同一条真实路径：先派发 {@code BlockPlaceEvent}，被取消则不写；再经
 * {@code StoreView.setState} / {@code WorldView.setState} 写权威 store/覆盖层，状态确有
 * 变化时由 {@link McBlock} 登记 Block Update(0x08) 广播）。
 *
 * <p><b>方块与属性</b>：{@link BlockStates#resolve(String)} —— 方块来自真实注册表，
 * {@code [prop=val,...]} 来自真实 state 目录；未知方块/属性/取值明确报错，不落默认值。
 *
 * <p><b>模式</b>（vanilla 语义）：
 * <ul>
 *   <li>{@code replace}（默认）：直接替换；</li>
 *   <li>{@code keep}：仅当原方块是空气时才写，否则 {@code Could not set the block}；</li>
 *   <li>{@code destroy}：替换并把原方块作为真实掉落物实体生成（与玩家破块掉落同一材料
 *       语义；原方块是空气或无 item 映射时不生成）；掉落物表满/侧车不可用时如实报告，
 *       不静默丢物品。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.setblock}（默认 OP；vanilla 权限等级 2）。
 */
public final class SetBlockCommand implements BuiltinCommand {

    private static final List<String> MODES = List.of("replace", "destroy", "keep");

    @Override
    public String name() {
        return "setblock";
    }

    @Override
    public String permission() {
        return "minecraft.command.setblock";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/setblock <x> <y> <z> <block>[state] [replace|destroy|keep]";
    }

    @Override
    public String description() {
        return "在指定坐标写入真实方块（支持方块状态属性）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 4 || args.length > 5) {
            return CommandSupport.usage(sender, this);
        }
        final Integer x = CommandSupport.parseInt(args[0]);
        final Integer y = CommandSupport.parseInt(args[1]);
        final Integer z = CommandSupport.parseInt(args[2]);
        if (x == null || y == null || z == null) {
            return CommandSupport.error(sender, "Invalid coordinate: "
                    + (x == null ? args[0] : (y == null ? args[1] : args[2])));
        }
        final String mode = (args.length == 5) ? CommandSupport.lower(args[4]) : "replace";
        if (!MODES.contains(mode)) {
            return CommandSupport.error(sender, "Unknown setblock mode: " + args[4]
                    + " (expected replace|destroy|keep)");
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final BlockStates.Resolved resolved;
        try {
            resolved = BlockStates.resolve(args[3]);
        } catch (BlockStates.BlockStateException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        final String positionError = BlockStates.positionError(world, x, y, z);
        if (positionError != null) {
            return CommandSupport.error(sender, positionError);
        }
        final Block block = world.getBlockAt(x, y, z);
        if (!(block instanceof McBlock)) {
            return CommandSupport.error(sender,
                    "Could not set the block (world does not provide McBlock handles)");
        }
        final McBlock mcBlock = (McBlock) block;
        final int oldState = mcBlock.rawStateId();
        if ("keep".equals(mode) && !BlockStates.isAir(oldState)) {
            return CommandSupport.error(sender, "Could not set the block");
        }
        final boolean written;
        try {
            written = mcBlock.setBlockState(resolved.state, true);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not set the block (" + ex.getMessage() + ")");
        }
        if (!written) {
            // 事件取消 / 存储层拒绝（未装载/越界等）：世界未变，明确失败。
            return CommandSupport.error(sender, "Could not set the block");
        }
        if ("destroy".equals(mode) && !BlockStates.isAir(oldState)) {
            try {
                // 掉落查表按“被替换的旧方块”id（oldState 反查；模组方块走运行时 state→id 表）。
                BlockStates.dropBlock(world, x, y, z, oldState,
                        BlockStates.blockIdOfState(oldState));
            } catch (BlockStates.BlockStateException ex) {
                CommandSupport.send(sender, "Changed the block at " + x + ", " + y + ", " + z
                        + " (previous block was not dropped: " + ex.getMessage() + ")");
                return true;
            }
        }
        CommandSupport.send(sender, "Changed the block at " + x + ", " + y + ", " + z);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 4) {
            return BlockStates.blockNames();
        }
        if (args.length == 5) {
            return MODES;
        }
        return List.of();
    }
}
