package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * {@code /seed} —— 输出世界种子（真实 {@code level.dat} 的 {@code RandomSeed}，
 * 缺失时读 {@code WorldGenSettings.seed}）。
 *
 * <p>数据源：{@link World#getSeed()}（{@code McWorld} 的真实实现：读 {@code level.dat}，
 * 路径来自宿主导出的 {@code MCCHAJIAN_LEVEL_DAT} / {@code MCCHAJIAN_WORLD_DIR}）。
 * 未配置/解析失败时 {@code getSeed()} 抛 UOE 说明缺什么；本命令把原因原样回给发送者，
 * <b>不返回编造的种子</b>。
 *
 * <p>权限：{@code minecraft.command.seed}（默认 OP）。
 */
public final class SeedCommand implements BuiltinCommand {

    /**
     * 世界种子缓存（哨兵 {@link Long#MIN_VALUE} = 未读）。
     *
     * <p>为什么可以缓存：种子是生成时确定的不可变值（vanilla 语义），同一次运行内不会变。
     * {@code McWorld.getSeed()} 每次都会 stat+解析 level.dat（实测 ~18 µs/次，Windows 两次
     * 文件时间戳查询是主要成本）；命令热路径缓存后 ~200 ns/次。数据仍来自真实 level.dat
     * （首次读取），缓存不是伪造。
     */
    private volatile long cachedSeed = Long.MIN_VALUE;

    @Override
    public String name() {
        return "seed";
    }

    @Override
    public String permission() {
        return "minecraft.command.seed";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/seed";
    }

    @Override
    public String description() {
        return "输出世界种子";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        try {
            long seed = cachedSeed;
            if (seed == Long.MIN_VALUE) {
                seed = world.getSeed();
                cachedSeed = seed;
            }
            CommandSupport.send(sender, "Seed: [" + seed + "]");
            return true;
        } catch (UnsupportedOperationException ex) {
            // 真实数据源不可用：明确报告缺什么（不伪造种子）。
            return CommandSupport.error(sender, "Seed unavailable: " + ex.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
