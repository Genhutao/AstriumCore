// ============================================================================
//  tools/codegen/lootgen/probe/ItemBlockAliasProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
//  「item → 放置得到的 block」别名表（权威来源 = BlockItem 注册，不手写猜测）。
//
//  为什么要这个表（真实 bug，铁律第四条）：
//    * 方块物品（BlockItem）的 item 注册名不一定等于它放置出的 block 注册名：
//        minecraft:redstone（红石粉）→ minecraft:redstone_wire
//        minecraft:string（线）      → minecraft:tripwire
//        minecraft:wheat_seeds       → minecraft:wheat
//        ...
//      Java 侧 BlockRegistry 的 Material.ordinal → blockIndex 表只能从 blocks.json
//      的 **block 名** 建，`Material.REDSTONE`（非 block material）查不到 → 放置
//      被拒（"REDSTONE x64 non-block(不可放置)"）。本表给出权威别名。
//
//  输出 TSV：
//    # version=1.21.11 aliases=<n>
//    itemRegistryName \t blockRegistryName \t blockStateCount
//  只输出 item 名 != block 名 的条目（同名条目不需要别名）。
//
//  用法：ItemBlockAliasProbe <out.tsv>
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ItemBlockAliasProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: ItemBlockAliasProbe <out.tsv>");
            System.exit(2);
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        final List<String[]> rows = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (!(item instanceof BlockItem blockItem)) {
                continue;
            }
            final Block block = blockItem.getBlock();
            final String itemName = BuiltInRegistries.ITEM.getKey(item).getPath();
            final Identifier blockId = BuiltInRegistries.BLOCK.getKey(block);
            final String blockName = blockId.getPath();
            if (itemName.equals(blockName)) {
                continue;
            }
            final var states = block.getStateDefinition().getPossibleStates();
            rows.add(new String[] {itemName, blockName, Integer.toString(states.size())});
        }
        rows.sort(Comparator.comparing(a -> a[0]));

        try (PrintWriter out = new PrintWriter(args[0], StandardCharsets.UTF_8)) {
            out.println("# version=1.21.11 aliases=" + rows.size());
            for (String[] r : rows) {
                out.println(r[0] + "\t" + r[1] + "\t" + r[2]);
            }
        }
        System.out.println("[alias-probe] aliases=" + rows.size());
    }
}
