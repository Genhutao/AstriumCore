// ============================================================================
//  tools/codegen/lootgen/probe/CopperItemsProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 NMS 真实对象导出
//  WeatheringCopperItems（Items.COPPER_BARS/COPPER_CHAIN/COPPER_LANTERN）的
//  8 个 record 组件顺序与对应物品注册名（权威来源，不手写猜测）。
//
//  1.21.11 中 24 个铜类物品不是 Items 的 Item 字段，而是 3 个
//  WeatheringCopperItems 记录（每记录 8 个 Item 组件：未氧化/斑驳/风化/氧化 +
//  对应打蜡变体）；Items.COPPER_BARS 等字段类型是该记录而非 Item。影子树里
//  Items 字段种子只是无参空壳 → 需按本探针导出的顺序构造 8 个 Item 并按记录顺序
//  传入 WeatheringCopperItems 构造器，才能让 Items.COPPER_BARS 的访问器/映射
//  返回真实物品对象。
//
//  输出 TSV：
//    # version=1.21.11 holders=3 items=24
//    holderField \t index \t componentName \t itemRegistryPath
//
//  用法：CopperItemsProbe <out.tsv>
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.WeatheringCopperItems;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class CopperItemsProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: CopperItemsProbe <out.tsv>");
            System.exit(2);
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        final List<String[]> rows = new ArrayList<>();
        final RecordComponent[] comps = WeatheringCopperItems.class.getRecordComponents();
        if (comps == null || comps.length != 8) {
            throw new IllegalStateException("unexpected WeatheringCopperItems components: "
                    + (comps == null ? "null" : comps.length));
        }
        for (Field f : Items.class.getDeclaredFields()) {
            if (f.getType() != WeatheringCopperItems.class) {
                continue;
            }
            f.setAccessible(true);
            final WeatheringCopperItems holder = (WeatheringCopperItems) f.get(null);
            for (int i = 0; i < comps.length; i++) {
                final Object v = comps[i].getAccessor().invoke(holder);
                final String name = v == null ? "null"
                        : BuiltInRegistries.ITEM.getKey((Item) v).getPath();
                rows.add(new String[] {f.getName(), Integer.toString(i),
                        comps[i].getName(), name});
            }
        }
        rows.sort(Comparator.comparing(a -> a[0] + "#" + a[1]));

        try (PrintWriter out = new PrintWriter(args[0], StandardCharsets.UTF_8)) {
            out.println("# version=1.21.11 holders=" + (rows.size() / comps.length)
                    + " items=" + rows.size());
            for (String[] r : rows) {
                out.println(String.join("\t", r));
            }
        }
        System.out.println("[copper-probe] holders=" + (rows.size() / comps.length)
                + " items=" + rows.size());
        for (String[] r : rows) {
            System.out.println("  " + r[0] + "[" + r[1] + "] " + r[2] + " -> " + r[3]);
        }
    }
}
