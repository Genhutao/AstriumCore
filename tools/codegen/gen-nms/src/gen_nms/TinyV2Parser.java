package gen_nms;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import gen_nms.MappingSet.ClassMapping;
import gen_nms.MappingSet.FieldMapping;
import gen_nms.MappingSet.MethodMapping;

/**
 * Parser for the Tiny v2 mapping format (used by Fabric / Paper remappers).
 *
 * <p>Header: {@code tiny<TAB>2<TAB>0<TAB>official<TAB>intermediary<TAB>named}.
 * Class lines hold one name per namespace, field/method descriptors are expressed in the
 * <b>first</b> namespace and member lines hold one name per namespace.</p>
 *
 * <p>Example (real Paper remapped namespace pair, header labels are generic
 * {@code left/right}):</p>
 * <pre>
 * tiny	2	0	left	right
 * c	net/minecraft/world/level/World	net/minecraft/world/level/Level
 * 	f	Lnet/minecraft/util/RandomSource;	B	threadSafeRandom
 * 	m	()V	D	B	... (method line, one name per namespace)
 * </pre>
 */
public final class TinyV2Parser {

    private TinyV2Parser() {
    }

    public static MappingSet parse(Path file) throws IOException {
        MappingSet set = new MappingSet();
        set.sourceName = file.toString();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.isEmpty()) {
            throw new IOException("empty mapping file: " + file);
        }
        String[] header = lines.get(0).split("\t", -1);
        if (header.length < 4 || !header[0].equals("tiny") || !header[1].equals("2")) {
            throw new IOException("not a Tiny v2 mapping: " + file + " header=" + lines.get(0));
        }
        for (int i = 3; i < header.length; i++) {
            set.addNamespace(header[i], roleOf(header[i]));
        }
        int nsCount = set.nsCount();
        ClassMapping current = null;
        for (int li = 1; li < lines.size(); li++) {
            String line = lines.get(li);
            if (line.isEmpty()) {
                continue;
            }
            String[] p = line.split("\t", -1);
            if (p[0].equals("c")) {
                if (p.length < 1 + nsCount) {
                    // tolerate ragged namespace rows
                    String[] names = new String[nsCount];
                    for (int k = 0; k < nsCount && k + 1 < p.length; k++) {
                        names[k] = normalize(p[k + 1]);
                    }
                    current = set.addClass(names);
                } else {
                    String[] names = new String[nsCount];
                    for (int k = 0; k < nsCount; k++) {
                        names[k] = normalize(p[k + 1]);
                    }
                    current = set.addClass(names);
                }
            } else if (p[0].isEmpty() && p.length >= 2) {
                if (current == null) {
                    continue;
                }
                String kind = p[1];
                if (kind.equals("f") && p.length >= 3 + nsCount) {
                    String desc = p[2];
                    String[] names = new String[nsCount];
                    for (int k = 0; k < nsCount; k++) {
                        names[k] = emptyToNull(p[3 + k]);
                    }
                    set.addField(current, names);
                    FieldMapping f = current.fields.get(current.fields.size() - 1);
                    f.desc0 = desc;
                } else if (kind.equals("m") && p.length >= 3 + nsCount) {
                    String desc = p[2];
                    String[] names = new String[nsCount];
                    for (int k = 0; k < nsCount; k++) {
                        names[k] = emptyToNull(p[3 + k]);
                    }
                    set.addMethod(current, names);
                    MethodMapping m = current.methods.get(current.methods.size() - 1);
                    m.desc0 = desc;
                }
                // "p" parameter / comment lines are intentionally ignored
            }
        }
        set.resolvePrimary();
        return set;
    }

    private static String normalize(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        return s;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    public static MappingSet.Role roleOf(String label) {
        String l = label.toLowerCase();
        if (l.equals("official") || l.equals("obf") || l.equals("obfuscated")) {
            return MappingSet.Role.OFFICIAL;
        }
        if (l.equals("intermediary")) {
            return MappingSet.Role.INTERMEDIARY;
        }
        if (l.equals("named") || l.equals("mojang") || l.equals("srg-named")) {
            return MappingSet.Role.NAMED;
        }
        if (l.equals("spigot") || l.equals("bukkit") || l.equals("paper")) {
            return MappingSet.Role.SPIGOT;
        }
        if (l.equals("srg")) {
            return MappingSet.Role.SRG;
        }
        return MappingSet.Role.CUSTOM;
    }

    /** Detect the format of a mapping file from its first line. */
    public static String detectFormat(Path file) throws IOException {
        BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8);
        try {
            String first = r.readLine();
            if (first == null) {
                return "empty";
            }
            if (first.startsWith("tiny\t2")) {
                return "tiny-v2";
            }
            if (first.contains(" -> ") || first.matches("^\\S+\\s*->\\s*\\S+:?$")) {
                return "proguard";
            }
            // ProGuard files can also start with a member line; check a few more lines.
            for (int i = 0; i < 20; i++) {
                String l = r.readLine();
                if (l == null) {
                    break;
                }
                if (l.trim().matches("^\\S+\\s*->\\s*\\S+:?$")) {
                    return "proguard";
                }
            }
            return "unknown";
        } finally {
            r.close();
        }
    }

    static List<String> readLines(Path file) throws IOException {
        return new ArrayList<String>(Files.readAllLines(file, StandardCharsets.UTF_8));
    }
}
