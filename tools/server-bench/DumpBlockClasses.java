import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * One-off generator: real 1.21.11 block class -> state property schema (from Paper server jar).
 *
 * Build/run (JDK 21; classpath = paper-1.21.11.jar + _testserver/libraries/**\/*.jar):
 *   javac -cp <cp> -d build/tmp DumpBlockClasses.java
 *   java -cp build/tmp;<cp> DumpBlockClasses build/tmp/block_classes.json
 * Then: python tools/server-bench/gen_shadow_block_schemas.py
 */
public final class DumpBlockClasses {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final String out = args.length > 0 ? args[0] : "block_classes.json";
        try (PrintWriter w = new PrintWriter(new FileWriter(out))) {
            w.print("{");
            boolean firstBlock = true;
            for (final Block block : BuiltInRegistries.BLOCK) {
                final String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                final BlockState def = block.defaultBlockState();
                if (!firstBlock) w.print(",");
                firstBlock = false;
                w.print("\"" + name + "\":{\"cls\":\"" + block.getClass().getName() + "\",\"props\":[");
                boolean firstProp = true;
                for (final Property p : block.getStateDefinition().getProperties()) {
                    if (!firstProp) w.print(",");
                    firstProp = false;
                    final Object dv = def.getValue(p);
                    final String dser = (String) p.getName((Comparable) dv);
                    w.print("{\"name\":\"" + p.getName() + "\",\"default\":\"" + dser + "\"");
                    if (p instanceof BooleanProperty) {
                        w.print(",\"kind\":\"bool\"");
                    } else if (p instanceof IntegerProperty) {
                        w.print(",\"kind\":\"int\",\"min\":" + p.getPossibleValues().get(0)
                                + ",\"max\":" + p.getPossibleValues().get(p.getPossibleValues().size() - 1));
                    } else if (p instanceof EnumProperty) {
                        final Object firstVal = p.getPossibleValues().get(0);
                        final Class<?> ec = firstVal.getClass();
                        w.print(",\"kind\":\"enum\",\"enum\":\"" + ec.getName() + "\",\"values\":[");
                        boolean firstV = true;
                        for (final Object v : p.getPossibleValues()) {
                            if (!firstV) w.print(",");
                            firstV = false;
                            w.print("{\"serialized\":\"" + (String) p.getName((Comparable) v) + "\",\"const\":\""
                                    + ((Enum<?>) v).name() + "\"}");
                        }
                        w.print("]");
                    } else {
                        w.print(",\"kind\":\"" + p.getClass().getSimpleName() + "\"");
                        w.print(",\"values\":[");
                        boolean firstV = true;
                        for (final Object v : p.getPossibleValues()) {
                            if (!firstV) w.print(",");
                            firstV = false;
                            w.print("\"" + (String) p.getName((Comparable) v) + "\"");
                        }
                        w.print("]");
                    }
                    w.print("}");
                }
                w.print("]}");
            }
            w.println("}");
        }
        System.out.println("dumped " + BuiltInRegistries.BLOCK.size() + " blocks -> " + out);
    }
}
