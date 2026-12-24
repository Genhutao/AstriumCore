// ============================================================================
//  tools/codegen/lootgen/probe/BlockItemProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
//  「block → BlockItem」全量映射（权威来源 = BlockItem 注册，不手写猜测）。
//
//  与 ItemBlockAliasProbe 的关系：
//    * ItemBlockAliasProbe 只导出 item != block 的 14 条别名（放置回退用）；
//    * BlockItemProbe 遍历 BuiltInRegistries.BLOCK 全部方块（1166 个），对每个方块
//      取真实 BlockItem.getBlock() 反向映射；没有 BlockItem 的方块（墙火把/墙告示牌/
//      盆栽/技术方块等）输出 item = "air"——与真实 Block.asItem()=Item.byBlock(block)
//      回落 Items.AIR 一致。
//
//  输出 TSV：
//    # version=1.21.11 blocks=<n> blockitems=<n> air=<n>
//    blockRegistryPath \t itemRegistryPath
//
//  用法：BlockItemProbe <out.tsv>
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class BlockItemProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: BlockItemProbe <out.tsv>");
            System.exit(2);
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        final Map<Block, Item> byBlock = new IdentityHashMap<>();
        int blockItems = 0;
        for (Item item : BuiltInRegistries.ITEM) {
            if (item instanceof BlockItem blockItem) {
                byBlock.put(blockItem.getBlock(), item);
                blockItems++;
            }
        }

        final List<String[]> rows = new ArrayList<>();
        int air = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            final String blockName = BuiltInRegistries.BLOCK.getKey(block).getPath();
            final Item item = byBlock.get(block);
            final String itemName = item == null
                    ? "air" : BuiltInRegistries.ITEM.getKey(item).getPath();
            if ("air".equals(itemName)) {
                air++;
            }
            rows.add(new String[] {blockName, itemName});
        }
        rows.sort(Comparator.comparing(a -> a[0]));

        try (PrintWriter out = new PrintWriter(args[0], StandardCharsets.UTF_8)) {
            out.println("# version=1.21.11 blocks=" + rows.size() + " blockitems=" + blockItems
                    + " air=" + air);
            for (String[] r : rows) {
                out.println(r[0] + "\t" + r[1]);
            }
        }
        System.out.println("[block-item-probe] blocks=" + rows.size() + " blockitems=" + blockItems
                + " air=" + air);
    }
}
