import io.netty.buffer.Unpooled;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

// The 1.20.3 and 1.20.4 stock ConnectionProtocol binds packet classes, not
// resource keys. Its configuration includes one complete registry NBT packet.
final class Registry765Mojang {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void dispatch(Path output) throws Exception {
        var symbols = new ArrayList<String>();
        for (uh phase : uh.values()) {
            if (!phase.name().equals("PLAY") && !phase.name().equals("CONFIGURATION")) continue;
            for (xg side : xg.values()) {
                var map = phase.a(side);
                check(map != null && !map.isEmpty(), "empty stock dispatch table");
                for (int id = 0; id < map.size(); id++) {
                    var type = map.get(id);
                    check(type != null, "hole in dispatch table");
                    symbols.add(phase.name() + " " + side.name() + " " + id + " " + type.getName());
                }
            }
        }
        Files.writeString(output.resolve("classes.txt"), String.join("\n", symbols) + "\n");
    }

    private static <T> void disabled(Path output, String name, it<T> registry) throws Exception {
        var keys = new TreeSet<String>();
        for (T value : registry) {
            if (value instanceof chp target && !target.a(cuj.c.b())) keys.add(registry.b(value).toString());
        }
        Files.write(output.resolve("disabled-" + name + ".txt"), keys);
    }

    private static <T> void describe(List<String> rows, it<T> registry) {
        var ordered = new TreeMap<Integer, String>();
        for (T value : registry) {
            check(ordered.putIfAbsent(registry.a(value), registry.b(value).toString()) == null, "duplicate id");
        }
        for (int i = 0; i < ordered.size(); i++) {
            check(ordered.containsKey(i), "sparse registry");
            rows.add(registry.c().a() + " " + i + " " + ordered.get(i));
        }
    }

    // A pristine tool is sent with Damage:0. Plain materials have no tag.
    // The old ItemStack decoder reinstates the former even on a null tag.
    private static void defaults(Path output) throws Exception {
        var values = new TreeSet<Integer>();
        for (var item : kd.h) {
            var tag = new cmy(item, 1).v();
            if (tag == null) continue;
            check(tag.toString().equals("{Damage:0}"), "unrecognized default NBT");
            values.add(kd.h.a(item));
        }
        check(values.size() == 66 && values.contains(831), "unexpected damageable items");
        Files.write(output.resolve("damage.txt"), values.stream().map(String::valueOf).toList());
    }

    // Compound fields can be serialized in different orders by separate JVMs.
    // Preserve list order, exact NBT values and all primitive types.
    private static tk ordered(tk tag) throws Exception {
        if (tag instanceof sn compound) {
            Map<String, tk> fields = new TreeMap<>();
            for (String key : compound.e()) fields.put(key, ordered(compound.c(key)));
            var ctor = sn.class.getDeclaredConstructor(Map.class);
            ctor.setAccessible(true);
            return ctor.newInstance(fields);
        }
        if (tag instanceof st list) {
            var result = new st();
            for (tk value : list) result.add(ordered(value));
            return result;
        }
        return tag;
    }

    private static xf<?> capture(Path output, String filename, String phaseName, xf<?> packet, int expected)
            throws Exception {
        var phase = uh.valueOf(phaseName);
        var bound = phase.b(xg.valueOf("CLIENTBOUND"));
        int id = bound.a(packet);
        check(id == expected && id < 128, "unexpected stock packet id");
        var buffer = new ui(Unpooled.buffer());
        try {
            packet.a(buffer);
            if (packet instanceof yv) {
                var registry = ordered(buffer.q());
                check(!buffer.isReadable(), "trailing registry data");
                buffer.clear();
                buffer.a(registry);
            }
            byte[] wire = new byte[buffer.readableBytes() + 1];
            wire[0] = (byte) id;
            buffer.getBytes(0, wire, 1, buffer.readableBytes());
            var decoded = bound.a(id, buffer);
            check(!buffer.isReadable() && decoded.getClass() == packet.getClass(), "wrong packet boundary");
            Files.write(output.resolve(filename + ".bin"), wire);
            return decoded;
        } finally {
            buffer.release();
        }
    }

    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]);
        aa.a();
        check(aa.c() == 765 && aa.b().c().equals(args[1]), "unexpected server build");
        ahi.a();
        dispatch(output);
        defaults(output);
        disabled(output, "item", kd.h);
        disabled(output, "block", kd.e);
        disabled(output, "entity_type", kd.g);
        disabled(output, "enchantment", kd.f);
        var pack = new aib.d(apw.c(), cuj.c, false, false);
        try (var resources = pack.a().getSecond()) {
            var layers = ahp.a();
            var gen = ahb.a(resources, layers.a(ahp.a), ahb.a);
            layers = layers.a(ahp.b, gen);
            var dimensions = ahb.a(resources, layers.a(ahp.c), ahb.b);
            layers = layers.a(ahp.c, dimensions);
            var game = ahq.a(resources, layers.a(), cuj.c.b(), dt.a.class.getEnumConstants()[2], 2,
                             Runnable::run, Runnable::run).join();
            game.a(layers.a());
            var decoded = (yv) capture(output, "full", "CONFIGURATION", new yv(layers.c(ahp.b)), 5);
            var registries = decoded.a().c().toList();
            var dynamic = new ArrayList<String>();
            for (var entry : registries) describe(dynamic, entry.b());
            check(registries.size() == 6 && dynamic.size() == 145, "wrong registry size");
            Files.write(output.resolve("dynamic.txt"), dynamic);
            var tags = (xp) capture(output, "tags", "CONFIGURATION", new xp(asz.a(layers)), 9);
            check(tags.a().size() == 12, "wrong number of tag tables");
            var entries = game.c().b().stream().sorted(Comparator.comparing(r -> r.a().toString())).toList();
            var keys = entries.stream().map(r -> r.a().toString()).toList();
            var recipes = (adf) capture(output, "recipes", "PLAY", new adf(entries), 0x73);
            check(keys.size() == 1174 && recipes.a().stream().map(r -> r.a().toString()).toList().equals(keys),
                  "inconsistent named recipes");
            Files.writeString(output.resolve("recipes.txt"), String.join("\n", keys) + "\n");
            System.out.printf("Mojang network load accepted %d registries, %d entries, %d recipes%n",
                              registries.size(), dynamic.size(), keys.size());
        }
    }
}
