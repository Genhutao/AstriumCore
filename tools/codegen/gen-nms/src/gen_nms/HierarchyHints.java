package gen_nms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import gen_nms.MappingSet.ClassMapping;

/**
 * Optional side-car file that supplies the information a mapping file does not contain:
 * class kind ({@code class}/{@code interface}/{@code enum}), inheritance and
 * {@code @Deprecated}.
 *
 * <p>All names are written in the <b>primary</b> (named) namespace.  Lines:</p>
 * <pre>
 * # comment
 * interface net.minecraft.world.level.LevelReader
 * enum net.minecraft.world.level.block.Block
 * deprecated net.minecraft.server.MinecraftServer
 * class net.minecraft.world.level.Level extends net.minecraft.world.level.LevelReader implements net.minecraft.world.level.LevelAccessor
 * </pre>
 *
 * <p>When a real server jar is available prefer {@code --classfile-index}, which recovers the
 * same facts (plus static/abstract flags) directly from bytecode.</p>
 */
public final class HierarchyHints {

    private HierarchyHints() {
    }

    public static void apply(Path file, MappingSet set) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int li = 0; li < lines.size(); li++) {
            String raw = lines.get(li);
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            String[] tok = t.split("\\s+");
            String kind = tok[0].toLowerCase();
            if (tok.length < 2) {
                continue;
            }
            String className = normalizeName(tok[1]);
            if (kind.equals("interface")) {
                ClassMapping c = require(set, className, li);
                if (c != null) {
                    c.isInterface = Boolean.TRUE;
                }
                continue;
            }
            if (kind.equals("enum")) {
                ClassMapping c = require(set, className, li);
                if (c != null) {
                    c.isEnum = Boolean.TRUE;
                }
                continue;
            }
            if (kind.equals("deprecated")) {
                ClassMapping c = require(set, className, li);
                if (c != null) {
                    c.deprecated = true;
                }
                continue;
            }
            // "class <name> [extends X] [implements A, B]"
            ClassMapping c = require(set, className, li);
            if (c == null) {
                continue;
            }
            boolean inImplements = false;
            String extendsName = null;
            List<String> interfaces = new ArrayList<String>();
            for (int i = 2; i < tok.length; i++) {
                String w = tok[i];
                if (w.equalsIgnoreCase("extends")) {
                    inImplements = false;
                    if (i + 1 < tok.length) {
                        extendsName = normalizeName(tok[++i]);
                    }
                } else if (w.equalsIgnoreCase("implements")) {
                    inImplements = true;
                } else if (inImplements) {
                    interfaces.add(normalizeName(w.replace(",", "")));
                }
            }
            if (c.isInterface()) {
                // interface extends -> super-interface list
                if (extendsName != null) {
                    interfaces.add(0, extendsName);
                }
                c.superName = null;
            } else if (extendsName != null) {
                c.superName = extendsName;
            }
            if (!interfaces.isEmpty()) {
                c.interfaces.clear();
                c.interfaces.addAll(interfaces);
            }
        }
        set.reindex();
    }

    private static ClassMapping require(MappingSet set, String name, int line) {
        String slash = name.replace('.', '/');
        ClassMapping c = set.byPrimaryName(slash);
        if (c == null) {
            set.warnings.add("hierarchy hint line " + (line + 1) + ": unknown class " + name);
        }
        return c;
    }

    private static String normalizeName(String s) {
        String n = s.replace(',', ' ').trim();
        // dotted source name -> slash canonical name; nested '.' already flattened by callers
        return MappingSet.slashed(n);
    }
}
