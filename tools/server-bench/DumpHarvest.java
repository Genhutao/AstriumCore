import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.level.block.Block;

/**
 * Dump real 1.21.11 harvest data for correct-tool drop gating & mining speed:
 *  - per block: requiresCorrectToolForDrops + destroySpeed (hardness);
 *  - per vanilla tool item (TOOL component): default speed, damage per block and ordered rules
 *    (tag id or expanded direct block ids, speed, correctForDrops).
 *
 * Build/run (JDK 21; classpath = paper-1.21.11.jar + _testserver/libraries/**\/*.jar):
 *   javac -cp <cp> -d build/tmp DumpHarvest.java
 *   java -cp build/tmp;<cp> DumpHarvest build/tmp/harvest.json
 * Then: python tools/server-bench/gen_block_harvest_data.py
 */
public final class DumpHarvest {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final String out = args.length > 0 ? args[0] : "harvest.json";
        final int blockCount = BuiltInRegistries.BLOCK.size();
        try (PrintWriter w = new PrintWriter(new FileWriter(out))) {
            w.print("{\"blocks\":{");
            boolean first = true;
            for (final Block block : BuiltInRegistries.BLOCK) {
                final String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                if (!first) w.print(",");
                first = false;
                final var state = block.defaultBlockState();
                w.print("\"" + name + "\":{\"requiresTool\":" + state.requiresCorrectToolForDrops()
                        + ",\"hardness\":" + state.getDestroySpeed(null, null) + "}");
            }
            w.print("},\"tools\":{");
            first = true;
            for (final Item item : BuiltInRegistries.ITEM) {
                final ItemStack stack = new ItemStack(item);
                final Tool tool = stack.get(DataComponents.TOOL);
                if (tool == null) {
                    continue;
                }
                final String name = BuiltInRegistries.ITEM.getKey(item).getPath();
                if (!first) w.print(",");
                first = false;
                w.print("\"" + name + "\":{\"defaultSpeed\":" + tool.defaultMiningSpeed()
                        + ",\"damagePerBlock\":" + tool.damagePerBlock()
                        + ",\"rules\":[");
                boolean firstRule = true;
                for (final Tool.Rule rule : tool.rules()) {
                    if (!firstRule) w.print(",");
                    firstRule = false;
                    w.print("{");
                    final var unwrapped = rule.blocks().unwrap();
                    if (unwrapped.left().isPresent()) {
                        final TagKey<Block> tag = unwrapped.left().get();
                        w.print("\"tag\":\"" + tag.location() + "\"");
                    } else {
                        final List<Holder<Block>> holders = unwrapped.right().get();
                        w.print("\"blocks\":[");
                        boolean firstB = true;
                        for (final Holder<Block> h : holders) {
                            final var key = h.unwrapKey();
                            if (key.isEmpty()) continue;
                            if (!firstB) w.print(",");
                            firstB = false;
                            w.print("\"" + key.get().identifier().getPath() + "\"");
                        }
                        w.print("]");
                    }
                    rule.speed().ifPresent(s -> {
                        try {
                            w.print(",\"speed\":" + s);
                        } catch (final RuntimeException ignored) {
                        }
                    });
                    if (rule.speed().isEmpty()) {
                        // PrintWriter cannot throw checked; explicit marker for absent speed.
                        w.print(",\"speed\":null");
                    }
                    rule.correctForDrops().ifPresentOrElse(c -> w.print(",\"correct\":" + c),
                            () -> w.print(",\"correct\":null"));
                    w.print("}");
                }
                w.print("]}");
            }
            w.println("}}");
        }
        System.out.println("dumped harvest: blocks=" + blockCount + " -> " + out);
    }
}
