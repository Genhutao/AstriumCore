package probe;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Query the release registry without linking game classes into the host. */
public final class SpawnProbe {
    public static void main(String[] args) throws Exception {
        Class.forName("w").getMethod("a").invoke(null);
        Class.forName("amv").getMethod("a").invoke(null);
        var block = Class.forName("dzq");
        var state = Class.forName("eoh");
        var entity = Class.forName("cgu");
        var fluid = Class.forName("flb");
        var view = Class.forName("dvt");
        var pos = Class.forName("is");
        var level = Class.forName("dwf").getField("a").get(null);
        var zero = pos.getField("c").get(null);
        var registry = block.getField("k").get(null);
        int count = (int) registry.getClass().getMethod("d").invoke(registry);
        if (count != 29671 || args.length < 2 || args.length > 65) throw new AssertionError(count);
        var byId = block.getMethod("a", int.class);
        var stateId = block.getMethod("j", state);
        var currentFluid = state.getMethod("y");
        var lookup = entity.getMethod("a", String.class);
        var surface = state.getMethod("a", view, pos, entity);
        var empty = Class.forName("dwz").getMethod("a", view, pos, state, fluid, entity);
        var types = new Object[args.length - 1];
        for (int i = 0; i < types.length; i++) types[i] = ((Optional<?>) lookup.invoke(null, args[i+1])).orElseThrow();
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))) {
            out.writeInt(count);
            out.writeInt(types.length);
            for (int id = 0; id < count; ++id) {
                var s = byId.invoke(null, id);
                if ((int) stateId.invoke(null, s) != id) throw new AssertionError(id);
                var f = currentFluid.invoke(s);
                long supports = 0, clear = 0;
                for (int i = 0; i < types.length; ++i) {
                    if ((boolean) surface.invoke(s, level, zero, types[i])) supports |= 1L << i;
                    if ((boolean) empty.invoke(null, level, zero, s, f, types[i])) clear |= 1L << i;
                }
                String key = s.toString();
                if (!key.startsWith("Block{minecraft:")) throw new AssertionError(key);
                out.writeUTF(key.substring("Block{minecraft:".length(), key.indexOf('}')));
                out.writeLong(supports);
                out.writeLong(clear);
            }
        }
        System.out.println("SpawnProbe 1.21.11 states=" + count + " entities=" + types.length);
    }
}
