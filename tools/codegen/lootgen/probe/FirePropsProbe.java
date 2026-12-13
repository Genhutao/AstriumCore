// ============================================================================
//  tools/codegen/lootgen/probe/FirePropsProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 导出**燃烧/点燃真值**：
//
//    ignited     BlockState.ignitedByLava()        ← Paper BlockType#isFlammable 的真源
//                （反汇编 CraftBlockType#isFlammable = defaultBlockState().ignitedByLava()）
//    igniteOdds  FireBlock.igniteOdds.get(block)   ← Paper BlockType#isBurnable 的真源
//                （反汇编 CraftBlockType#isBurnable = Blocks.FIRE.igniteOdds.getOrDefault>0）
//    burnOdds    FireBlock.burnOdds.get(block)
//
//  为什么必须跑 NMS：这三个都是 BlockBehaviour/FireBlock 的代码字段，客户端 jar 与
//  blocks.json 都没有；且 1.21.11 上 isBurnable(igniteOdds) 与 isFlammable(ignitedByLava)
//  **不是同一张表**（实测 139 个方块只在 ignited、33 个只在 igniteOdds —— 见输出）。
//
//  输出 TSV（每行一方块，顺序 = BuiltInRegistries.BLOCK 注册序 = blocks.json 下行号）：
//    # version=1.21.11 blocks=<n>
//    name \t ignited(0/1) \t igniteOdds(i32)
//  （burnOdds 在 FireBlock 里是 private 字段，且 Paper API 不暴露；不导出、不猜。）
//
//  用法：FirePropsProbe <out.tsv>（写文件，避免 Paper log4j 前缀污染 stdout）
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FireBlock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FirePropsProbe {

    public static void main(final String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("用法：FirePropsProbe <out.tsv>");
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final FireBlock fire = (FireBlock) BuiltInRegistries.BLOCK.getValue(
                net.minecraft.resources.Identifier.parse("minecraft:fire"));
        if (fire == null) {
            throw new IllegalStateException("BuiltInRegistries.BLOCK 里没有 minecraft:fire");
        }
        final StringBuilder out = new StringBuilder(1 << 16);
        out.append("# version=").append(SharedConstants.getCurrentVersion().name())
           .append(" blocks=").append(BuiltInRegistries.BLOCK.size()).append('\n');
        int odd = 0;
        for (final Block block : BuiltInRegistries.BLOCK) {
            if (BuiltInRegistries.BLOCK.getId(block) != odd) {
                throw new IllegalStateException(
                        "block id 与注册序不一致 @" + odd);
            }
            odd++;
            final boolean ignited = block.defaultBlockState().ignitedByLava();
            final int igniteOdds = fire.igniteOdds.getOrDefault(block, 0);
            out.append(BuiltInRegistries.BLOCK.getKey(block).getPath()).append('\t')
               .append(ignited ? 1 : 0).append('\t')
               .append(igniteOdds).append('\n');
        }
        if (odd != BuiltInRegistries.BLOCK.size()) {
            throw new IllegalStateException("block 游标未走完：" + odd);
        }
        Files.writeString(Path.of(args[0]), out, StandardCharsets.UTF_8);
    }
}
