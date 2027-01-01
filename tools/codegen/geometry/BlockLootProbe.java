package probe;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.TreeMap;

/** Resolve each release block's loot key, independent of Block.asItem(). */
public final class BlockLootProbe {
    public static void main(String[] args) throws Exception {
        Class.forName("w").getMethod("a").invoke(null);
        Class.forName("amv").getMethod("a").invoke(null);
        var block = Class.forName("dzq");
        var state = Class.forName("eoh");
        var registry = block.getField("k").get(null);
        int count = (int) registry.getClass().getMethod("d").invoke(registry);
        var byId = block.getMethod("a", int.class);
        var owner = state.getMethod("b");
        var loot = block.getMethod("y");
        var identifier = Class.forName("amt").getMethod("a");
        var keys = new TreeMap<String, String>();
        for (int i = 0; i < count; ++i) {
            var s = byId.invoke(null, i);
            String name = s.toString();
            if (!name.startsWith("Block{minecraft:")) throw new AssertionError(name);
            name = name.substring("Block{".length(), name.indexOf('}'));
            var key = (Optional<?>) loot.invoke(owner.invoke(s));
            String value = key.isPresent() ? identifier.invoke(key.get()).toString() : "-";
            var old = keys.put(name, value);
            if (old != null && !old.equals(value)) throw new AssertionError(name);
        }
        if (count != 29671) throw new AssertionError(count);
        try (var out = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.US_ASCII)) {
            for (var e : keys.entrySet()) out.write(e.getKey() + "\t" + e.getValue() + "\n");
        }
        System.out.println("BlockLootProbe states=" + count + " blocks=" + keys.size());
    }
}
