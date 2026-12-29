package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.bukkit.McBlock;
import com.mcchajian.rt.bukkit.McWorld;

/**
 * {@code /clone <x1> <y1> <z1> <x2> <y2> <z2> <dx> <dy> <dz> [replace|masked]} ——
 * 真实方块区域复制。
 *
 * <p><b>真实路径</b>：读取源区域每格 {@link McBlock#rawStateId()}（store 权威 state id），
 * 写入目标区域 {@link McBlock#setBlockState(int, boolean)}（与 /setblock、/fill 同一条
 * BlockUpdate 写入路径）。先完整读取再写入，源/目标重叠也安全。
 *
 * <p><b>模式</b>：{@code replace}（默认，覆盖全部目标格）；{@code masked} 只复制
 * 源区域中非空气的方块（空气格跳过、目标保持原样）。体积上限沿用
 * gamerule {@code max_block_modifications}（默认 32768）；源/目标角必须已装载。
 *
 * <p>权限：{@code minecraft.command.clone}（默认 OP）。
 */
public final class CloneCommand implements BuiltinCommand {

    private static final List<String> MODES = List.of("replace", "masked");

    @Override
    public String name() {
        return "clone";
    }

    @Override
    public String permission() {
        return "minecraft.command.clone";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/clone <x1> <y1> <z1> <x2> <y2> <z2> <dx> <dy> <dz> [replace|masked]";
    }

    @Override
    public String description() {
        return "真实复制区域方块到目标位置";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 9 || args.length > 10) {
            return CommandSupport.usage(sender, this);
        }
        final int[] c = new int[9];
        for (int i = 0; i < 9; i++) {
            final Integer parsed = CommandSupport.parseInt(args[i]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid coordinate: " + args[i]);
            }
            c[i] = parsed.intValue();
        }
        boolean masked = false;
        if (args.length == 10) {
            final String mode = CommandSupport.lower(args[9]);
            if ("masked".equals(mode)) {
                masked = true;
            } else if (!"replace".equals(mode)) {
                return CommandSupport.error(sender, "Unknown clone mode: " + args[9]
                        + " (expected replace|masked)");
            }
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final int minX = Math.min(c[0], c[3]);
        final int minY = Math.min(c[1], c[4]);
        final int minZ = Math.min(c[2], c[5]);
        final int maxX = Math.max(c[0], c[3]);
        final int maxY = Math.max(c[1], c[4]);
        final int maxZ = Math.max(c[2], c[5]);
        final int sizeX = maxX - minX + 1;
        final int sizeY = maxY - minY + 1;
        final int sizeZ = maxZ - minZ + 1;
        final long volume = (long) sizeX * (long) sizeY * (long) sizeZ;
        final int limit = blockLimit(world);
        if (volume > limit) {
            return CommandSupport.error(sender, "Too many blocks in the specified area (maximum "
                    + limit + ", but specified " + volume + ")");
        }
        final int destMinX = c[6];
        final int destMinY = c[7];
        final int destMinZ = c[8];
        final int destMaxX = destMinX + sizeX - 1;
        final int destMaxY = destMinY + sizeY - 1;
        final int destMaxZ = destMinZ + sizeZ - 1;
        final String srcErr = BlockStates.positionError(world, c[0], c[1], c[2]);
        if (srcErr != null) {
            return CommandSupport.error(sender, srcErr);
        }
        final String srcErr2 = BlockStates.positionError(world, c[3], c[4], c[5]);
        if (srcErr2 != null) {
            return CommandSupport.error(sender, srcErr2);
        }
        final String dstErr = BlockStates.positionError(world, destMinX, destMinY, destMinZ);
        if (dstErr != null) {
            return CommandSupport.error(sender, dstErr);
        }
        final String dstErr2 = BlockStates.positionError(world, destMaxX, destMaxY, destMaxZ);
        if (dstErr2 != null) {
            return CommandSupport.error(sender, dstErr2);
        }
        if (!(world.getBlockAt(minX, minY, minZ) instanceof McBlock)
                || !(world.getBlockAt(destMinX, destMinY, destMinZ) instanceof McBlock)) {
            return CommandSupport.error(sender,
                    "Clone failed: world does not provide McBlock handles");
        }
        // 先完整读取源区域（重叠克隆安全）。
        final int[] states = new int[(int) volume];
        int idx = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    final Block block = world.getBlockAt(x, y, z);
                    states[idx++] = (block instanceof McBlock)
                            ? ((McBlock) block).rawStateId() : 0;
                }
            }
        }
        int cloned = 0;
        int skippedAir = 0;
        int failures = 0;
        idx = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    final int state = states[idx++];
                    final int tx = destMinX + (x - minX);
                    final int ty = destMinY + (y - minY);
                    final int tz = destMinZ + (z - minZ);
                    if (masked && BlockStates.isAir(state)) {
                        skippedAir++;
                        continue;
                    }
                    final Block target = world.getBlockAt(tx, ty, tz);
                    if (!(target instanceof McBlock)) {
                        failures++;
                        continue;
                    }
                    try {
                        if (((McBlock) target).setBlockState(state, true)) {
                            cloned++;
                        } else {
                            failures++;
                        }
                    } catch (RuntimeException ex) {
                        failures++;
                    }
                }
            }
        }
        if (cloned == 0 && failures == 0) {
            return CommandSupport.error(sender, "No blocks were cloned");
        }
        final StringBuilder message = new StringBuilder("Successfully cloned ")
                .append(cloned).append(" block(s)");
        if (masked) {
            message.append(" (masked; ").append(skippedAir).append(" air block(s) skipped)");
        }
        if (failures > 0) {
            message.append(" (").append(failures).append(" write failure(s))");
        }
        CommandSupport.send(sender, message.toString());
        if (cloned > 0) {
            com.mcchajian.rt.command.CommandResults.report(cloned);
        }
        return cloned > 0;
    }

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
        if (args != null && args.length == 10) {
            return MODES;
        }
        return List.of();
    }
}
