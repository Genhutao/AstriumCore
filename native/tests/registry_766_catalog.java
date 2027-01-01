// Appended to the translated 1.20.5/6 stock registry driver by
// generate_native773.py. This release does not emit reports/packets.json.
final class Registry766Catalog {
    private static <T> void disabled(Path output, String registry, jv<T> values) throws Exception {
        var keys = new java.util.TreeSet<String>();
        for (T entry : values) {
            if (entry instanceof cpk target && !target.a(dcu.c.b())) {
                keys.add(values.b(entry).toString());
            }
        }
        Files.write(output.resolve("disabled-" + registry + ".txt"), keys);
    }

    private static void packets(Path output, String phase, String side, wx<?> protocol) throws Exception {
        // The stock IdDispatchCodec owns the inverse map used by encode().
        // Export the complete map in numerical order, never infer an ID from
        // the packet ordinal of another release.
        var field = zm.class.getDeclaredField("d");
        field.setAccessible(true);
        Map<?, ?> ids = (Map<?, ?>) field.get(protocol.c());
        var ordered = new TreeMap<Integer, String>();
        for (var entry : ids.entrySet()) {
            var type = (zy<?>) entry.getKey();
            String name = type.b().toString();
            if (ordered.putIfAbsent((Integer) entry.getValue(), name) != null) {
                throw new AssertionError("duplicate packet id " + name);
            }
        }
        for (int i = 0; i < ordered.size(); ++i) {
            if (!ordered.containsKey(i)) throw new AssertionError("hole in packet ids");
        }
        Files.writeString(output.resolve(phase + "-" + side + ".txt"), String.join("\n", ordered.values()) + "\n");
    }

    static void write(Path output, jp<alo> layers) throws Exception {
        packets(output, "configuration", "clientbound", abx.b);
        packets(output, "configuration", "serverbound", abx.a);
        packets(output, "play", "clientbound", agv.b.bind(xa.a(layers.a())));
        packets(output, "play", "serverbound", agv.a.bind(xa.a(layers.a())));
        disabled(output, "item", lp.h);
        disabled(output, "block", lp.e);
        disabled(output, "entity_type", lp.g);
        disabled(output, "enchantment", lp.f);
    }
}
