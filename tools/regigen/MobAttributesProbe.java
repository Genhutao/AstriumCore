package probe;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Read numeric defaults from an installed, unmodified 1.21.11 release server. */
public final class MobAttributesProbe {
    public static void main(String[] args) throws Exception {
        Class.forName("w").getMethod("a").invoke(null);
        Class.forName("amv").getMethod("a").invoke(null);
        Object registry = Class.forName("mi").getField("g").get(null);
        var entityType = Class.forName("cgu");
        var allowed = entityType.getMethod("s");
        var fireImmune = entityType.getMethod("d");
        var id = Class.forName("jq").getMethod("a", Object.class);
        var key = Class.forName("jq").getMethod("b", Object.class);
        var defaults = Class.forName("cit").getMethod("a", entityType);
        var holder = Class.forName("jd");
        var has = Class.forName("cir").getMethod("c", holder);
        var get = Class.forName("cir").getMethod("b", holder);
        var type = Class.forName("cis");
        String[] names = {"u", "d", "b", "c", "r", "o", "x"};
        try (BufferedWriter out = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.UTF_8)) {
            out.write("id,name,peaceful,fire_immune,health,attack,armor,toughness,knockback,range,movement\n");
            for (var entry : (Iterable<?>) registry) {
                out.write(id.invoke(registry, entry) + "," + key.invoke(registry, entry) + "," + allowed.invoke(entry)
                        + "," + fireImmune.invoke(entry));
                var values = defaults.invoke(null, entry);
                for (String field : names) {
                    var attribute = type.getField(field).get(null);
                    out.write(",");
                    if (values != null && (boolean) has.invoke(values, attribute))
                        out.write(get.invoke(values, attribute).toString());
                }
                out.write("\n");
            }
        }
    }
}
