package gen_nms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import gen_nms.MappingSet.ClassMapping;
import gen_nms.MappingSet.FieldMapping;
import gen_nms.MappingSet.MethodMapping;

/**
 * Parser for the Mojang ProGuard mapping format (the {@code server.txt} / {@code client.txt}
 * files shipped by Mojang, also used by MCPConfig and retrace):
 *
 * <pre>
 * net.minecraft.server.MinecraftServer -&gt; a:
 *     java.lang.String name -&gt; a
 *     void tick() -&gt; b
 *     net.minecraft.world.level.Level level -&gt; c
 * </pre>
 *
 * <p>Left hand side is the readable/named name, right hand side is the obfuscated (official)
 * name.  The parser therefore builds a mapping set with namespaces
 * {@code [0]=named, [1]=official}.  Optional modifiers ({@code public static ...}) and
 * method level type parameters ({@code <T>}) are tolerated; generic type arguments and
 * varargs are preserved as source text so generated Java keeps them.</p>
 */
public final class MappingParser {

    private static final Set<String> MODIFIERS = new HashSet<String>(Arrays.asList(
            "public", "protected", "private", "static", "final", "abstract", "native",
            "synchronized", "strictfp", "default", "transient", "volatile"));

    private MappingParser() {
    }

    public static MappingSet parse(Path file) throws IOException {
        MappingSet set = new MappingSet();
        set.sourceName = file.toString();
        int nsNamed = set.addNamespace("named", MappingSet.Role.NAMED);
        int nsOfficial = set.addNamespace("official", MappingSet.Role.OFFICIAL);
        set.primaryNs = nsNamed;
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        ClassMapping current = null;
        for (int li = 0; li < lines.size(); li++) {
            String raw = lines.get(li);
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            boolean indented = raw.length() > 0 && (raw.charAt(0) == ' ' || raw.charAt(0) == '\t');
            if (!indented) {
                // class line:  named -> obf:
                String noColon = trimmed.endsWith(":") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
                int arrow = noColon.lastIndexOf(" -> ");
                if (arrow < 0) {
                    set.warnings.add("unparsed class line " + (li + 1) + ": " + trimmed);
                    continue;
                }
                String left = noColon.substring(0, arrow).trim();
                String right = noColon.substring(arrow + 4).trim();
                // tolerate modifiers / generics on the class line
                left = stripLeadingModifiers(left);
                String[] names = new String[set.nsCount()];
                names[nsNamed] = left.replace('.', '/');
                names[nsOfficial] = right.replace('.', '/');
                current = set.addClass(names);
                continue;
            }
            if (current == null) {
                continue;
            }
            int arrow = trimmed.lastIndexOf(" -> ");
            if (arrow < 0) {
                set.warnings.add("unparsed member line " + (li + 1) + ": " + trimmed);
                continue;
            }
            String lhs = trimmed.substring(0, arrow).trim();
            String obf = trimmed.substring(arrow + 4).trim();
            if (obf.isEmpty()) {
                continue;
            }
            boolean deprecated = false;
            // consume annotations / modifiers
            while (true) {
                String t = lhs.trim();
                if (t.startsWith("@")) {
                    int sp = t.indexOf(' ');
                    String ann = sp < 0 ? t : t.substring(0, sp);
                    if (ann.contains("Deprecated")) {
                        deprecated = true;
                    }
                    lhs = sp < 0 ? "" : t.substring(sp + 1);
                    continue;
                }
                String first = firstToken(t);
                if (first != null && MODIFIERS.contains(first)) {
                    lhs = t.substring(first.length()).trim();
                    continue;
                }
                break;
            }
            lhs = lhs.trim();
            if (lhs.isEmpty()) {
                continue;
            }
            int paren = lhs.indexOf('(');
            if (paren >= 0) {
                // method
                String before = lhs.substring(0, paren).trim();
                int close = lhs.lastIndexOf(')');
                String paramText = close > paren ? lhs.substring(paren + 1, close) : "";
                String after = close >= 0 ? lhs.substring(close + 1).trim() : "";
                List<String> typeParams = new ArrayList<String>();
                while (before.startsWith("<")) {
                    int end = findMatchingAngle(before, 0);
                    if (end < 0) {
                        break;
                    }
                    typeParams.add(before.substring(0, end + 1));
                    before = before.substring(end + 1).trim();
                }
                if (!after.isEmpty()) {
                    // throws clause etc: drop
                    int kw = before.toLowerCase().indexOf(" throws ");
                    if (kw >= 0) {
                        before = before.substring(0, kw).trim();
                    }
                }
                int sp = lastTopLevelSpace(before);
                String ret;
                String name;
                if (sp < 0) {
                    ret = "void";
                    name = before;
                } else {
                    ret = before.substring(0, sp).trim();
                    name = before.substring(sp + 1).trim();
                }
                if (name.equals("<init>") || obf.equals("<init>")) {
                    continue; // constructors carry no usable name mapping for shadow stubs
                }
                List<String> params = splitParams(paramText);
                boolean varargs = false;
                if (!params.isEmpty() && params.get(params.size() - 1).endsWith("...")) {
                    varargs = true;
                }
                String[] names = new String[set.nsCount()];
                names[nsNamed] = name;
                names[nsOfficial] = obf;
                set.addMethod(current, names);
                MethodMapping mm = current.methods.get(current.methods.size() - 1);
                mm.namedReturnText = ret;
                mm.namedParamTexts = params.toArray(new String[0]);
                mm.proguardVarargs = varargs;
                mm.typeParams = typeParams.isEmpty() ? null : typeParams.toArray(new String[0]);
                mm.deprecated = deprecated;
            } else {
                int sp = lastTopLevelSpace(lhs);
                if (sp < 0) {
                    continue;
                }
                String type = lhs.substring(0, sp).trim();
                String name = lhs.substring(sp + 1).trim();
                String[] names = new String[set.nsCount()];
                names[nsNamed] = name;
                names[nsOfficial] = obf;
                set.addField(current, names);
                FieldMapping f = current.fields.get(current.fields.size() - 1);
                f.namedTypeText = type;
                f.deprecated = deprecated;
            }
        }
        set.resolvePrimary();
        return set;
    }

    private static String stripLeadingModifiers(String s) {
        String t = s;
        while (true) {
            String first = firstToken(t);
            if (first != null && MODIFIERS.contains(first)) {
                t = t.substring(first.length()).trim();
            } else {
                return t;
            }
        }
    }

    private static String firstToken(String s) {
        if (s.isEmpty()) {
            return null;
        }
        int i = 0;
        while (i < s.length() && !Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i == 0 ? null : s.substring(0, i);
    }

    private static int lastTopLevelSpace(String s) {
        int depth = 0;
        int result = -1;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (Character.isWhitespace(ch) && depth == 0) {
                result = i;
            }
        }
        return result;
    }

    private static int findMatchingAngle(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Split a Java parameter list on top level commas, keeping generics/arrays intact. */
    static List<String> splitParams(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                out.add(text.substring(start, i).trim());
                start = i + 1;
            }
        }
        out.add(text.substring(start).trim());
        return out;
    }
}
