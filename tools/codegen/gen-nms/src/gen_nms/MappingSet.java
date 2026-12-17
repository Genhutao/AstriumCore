package gen_nms;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Namespace-aware mapping model shared by the Tiny v2 and Mojang ProGuard parsers.
 *
 * <p>The model is deliberately namespace-agnostic: a mapping set carries 1..N namespaces
 * (official / intermediary / named / spigot / srg / custom).  Member ids ({@code methodId})
 * are derived from the <em>primary</em> (named) namespace, so the exact same method gets the
 * exact same compile-time constant in every generated namespace.</p>
 *
 * <p>Both {@link TinyV2Parser} and {@link MappingParser} feed this model, and
 * {@link #mergeFrom(MappingSet)} can join two mapping sets through a shared namespace
 * (e.g. official+intermediary) with another (intermediary+named) to obtain all three
 * Fabric/Forge/Mojang names in one model.</p>
 */
public final class MappingSet {

    public enum Role { OFFICIAL, INTERMEDIARY, NAMED, SPIGOT, SRG, CUSTOM }

    public static final class NamespaceInfo {
        public final String label;
        public Role role;

        public NamespaceInfo(String label, Role role) {
            this.label = label;
            this.role = role;
        }
    }

    public static final class ClassMapping {
        public final MappingSet owner;
        /** Slash form per namespace; null when the namespace has no name for this class. */
        public String[] names;
        /** Scratch names used while merging a second mapping set in. */
        public String[] names2;
        public final List<FieldMapping> fields = new ArrayList<FieldMapping>();
        public final List<MethodMapping> methods = new ArrayList<MethodMapping>();
        /** Canonical (primary namespace) slash name of the superclass, may be null. */
        public String superName;
        /** Canonical (primary namespace) slash names of implemented/extended interfaces. */
        public final List<String> interfaces = new ArrayList<String>();
        /** null = unknown (no class-file index / hint). */
        public Boolean isInterface;
        public Boolean isEnum;
        public boolean deprecated;
        /** JVM access flags when known (-1 otherwise). */
        public int access = -1;
        /** True when this class was found in the --classfile-index jar (i.e. it really exists there). */
        public boolean indexed;
        public String canonicalName;
        public String canonicalKey;
        /**
         * Enum constants in the server's DECLARATION order (== ordinal order).  Filled from the
         * class-file index when this class is an enum; the generator uses it to emit a real enum
         * shell whose ordinals match the server enum exactly.
         */
        public final List<FieldMapping> enumConstantOrder = new ArrayList<FieldMapping>();
        /** Class-level generic type parameter names from the class file Signature (e.g. [T]). */
        public final List<String> typeParameters = new ArrayList<String>();

        ClassMapping(MappingSet owner, String[] names) {
            this.owner = owner;
            this.names = names;
        }

        public String name(int ns) {
            return ns >= 0 && ns < names.length ? names[ns] : null;
        }

        public String primaryName() {
            return name(owner.primaryNs);
        }

        public boolean isInterface() {
            return Boolean.TRUE.equals(isInterface);
        }

        public boolean isEnum() {
            return Boolean.TRUE.equals(isEnum);
        }

        /** Canonical (primary ns) name of the top level class of a nested class. */
        public String topLevelPrimaryName() {
            String n = primaryName();
            if (n == null) {
                return null;
            }
            int i = n.indexOf('$');
            return i < 0 ? n : n.substring(0, i);
        }

        /** Namespace-local top level name. */
        public String topLevelName(int ns) {
            String n = name(ns);
            if (n == null) {
                return null;
            }
            int i = n.indexOf('$');
            return i < 0 ? n : n.substring(0, i);
        }

        @Override
        public String toString() {
            return canonicalName == null ? String.valueOf((Object) names[0]) : canonicalName;
        }
    }

    public static final class FieldMapping {
        public final MappingSet owner;
        public String[] names;
        public String[] names2;
        /** Tiny v2: JVM descriptor in namespace 0 (types are in namespace 0). May be empty for formats without field descriptors (Forge TSRG2). */
        public String desc0;
        /** Descriptor recovered from a real class file when the mapping file had none. */
        public String recoveredDesc;
        public boolean descFromClassFile;
        /** ProGuard: source style type text in the primary namespace (may contain generics). */
        public String namedTypeText;
        public boolean isStatic;
        public boolean deprecated;
        public int access = -1;
        public int id;
        public String constName;
        public String canonicalKey;
        public String canonicalDesc;
        public ClassMapping ownerClass;

        FieldMapping(MappingSet owner, String[] names) {
            this.owner = owner;
            this.names = names;
        }

        public String name(int ns) {
            return ns >= 0 && ns < names.length ? names[ns] : null;
        }

        public String primaryName() {
            return name(owner.primaryNs);
        }
    }

    public static final class MethodMapping {
        public final MappingSet owner;
        public String[] names;
        public String[] names2;
        /** Set while merging to avoid binding two overloads to one mapping entry. */
        public boolean consumedByMerge;
        /** Tiny v2: JVM descriptor in namespace 0. */
        public String desc0;
        /** ProGuard: method level type parameters e.g. {@code "<T>"}; null when none. */
        public String[] typeParams;
        /** ProGuard: source style return type text in the primary namespace. */
        public String namedReturnText;
        /** ProGuard: source style parameter type texts in the primary namespace. */
        public String[] namedParamTexts;
        public boolean proguardVarargs;
        public boolean isStatic;
        /** Compiler generated bridge/synthetic method (only known via --classfile-index). */
        public boolean synthetic;
        public boolean deprecated;
        public int access = -1;
        public int id;
        public String constName;
        public String canonicalKey;
        public String canonicalDesc;
        public ClassMapping ownerClass;

        MethodMapping(MappingSet owner, String[] names) {
            this.owner = owner;
            this.names = names;
        }

        public String name(int ns) {
            return ns >= 0 && ns < names.length ? names[ns] : null;
        }

        public String primaryName() {
            return name(owner.primaryNs);
        }

        /** Name + full descriptor (including return type) in the primary namespace. */
        public String fullDescKey() {
            if (desc0 != null && !desc0.isEmpty()) {
                return owner.remapDesc(desc0, 0, owner.primaryNs);
            }
            StringBuilder sb = new StringBuilder("(");
            if (namedParamTexts != null) {
                for (String p : namedParamTexts) {
                    sb.append(normalizeText(p)).append(';');
                }
            }
            sb.append(")").append(normalizeText(namedReturnText));
            return sb.toString();
        }

        /** Parameter part of the canonical descriptor, used to de-duplicate bridge methods. */
        public String paramKey() {
            if (desc0 != null) {
                int i = desc0.indexOf(')');
                return i < 0 ? desc0 : desc0.substring(0, i + 1);
            }
            StringBuilder sb = new StringBuilder("(");
            if (namedParamTexts != null) {
                for (String p : namedParamTexts) {
                    sb.append(normalizeText(p)).append(';');
                }
            }
            sb.append(')');
            return sb.toString();
        }
    }

    public final List<NamespaceInfo> namespaces = new ArrayList<NamespaceInfo>();
    public final List<ClassMapping> classes = new ArrayList<ClassMapping>();
    public final List<String> warnings = new ArrayList<String>();
    public String sourceName = "<memory>";
    public int primaryNs = 0;

    private final Map<Integer, Map<String, ClassMapping>> byName = new HashMap<Integer, Map<String, ClassMapping>>();
    private final Map<Integer, Map<String, String>> slashMapCache = new HashMap<Integer, Map<String, String>>();
    private final Map<Integer, Map<String, String>> dottedMapCache = new HashMap<Integer, Map<String, String>>();

    // ------------------------------------------------------------------ namespaces

    public int addNamespace(String label, Role role) {
        namespaces.add(new NamespaceInfo(label, role));
        return namespaces.size() - 1;
    }

    public int nsCount() {
        return namespaces.size();
    }

    public Role role(int ns) {
        return namespaces.get(ns).role;
    }

    public String label(int ns) {
        return namespaces.get(ns).label;
    }

    /** Resolve a namespace selector: either a 0-based index or a case-insensitive label / role name. */
    public int resolveNs(String selector) {
        if (selector == null || selector.isEmpty()) {
            throw new IllegalArgumentException("empty namespace selector");
        }
        try {
            int idx = Integer.parseInt(selector);
            if (idx < 0 || idx >= namespaces.size()) {
                throw new IllegalArgumentException("namespace index out of range: " + selector);
            }
            return idx;
        } catch (NumberFormatException ignored) {
            // fall through to label match
        }
        for (int i = 0; i < namespaces.size(); i++) {
            if (namespaces.get(i).label.equalsIgnoreCase(selector)) {
                return i;
            }
        }
        Role wanted = null;
        try {
            wanted = Role.valueOf(selector.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            // not a role name
        }
        if (wanted != null) {
            for (int i = 0; i < namespaces.size(); i++) {
                if (namespaces.get(i).role == wanted) {
                    return i;
                }
            }
        }
        throw new IllegalArgumentException("unknown namespace selector: " + selector
                + " (known labels: " + labels() + ")");
    }

    public String labels() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < namespaces.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(i).append('=').append(namespaces.get(i).label).append('/').append(namespaces.get(i).role);
        }
        return sb.toString();
    }

    /** Prefer the NAMED namespace as the canonical/id namespace. */
    public void resolvePrimary() {
        for (int i = 0; i < namespaces.size(); i++) {
            if (namespaces.get(i).role == Role.NAMED) {
                primaryNs = i;
                return;
            }
        }
        primaryNs = namespaces.size() - 1;
    }

    // ------------------------------------------------------------------ registration

    public ClassMapping addClass(String... names) {
        ClassMapping c = new ClassMapping(this, padNames(names));
        classes.add(c);
        return c;
    }

    public void addField(ClassMapping c, String... names) {
        FieldMapping f = new FieldMapping(this, padNames(names));
        f.ownerClass = c;
        c.fields.add(f);
    }

    public void addMethod(ClassMapping c, String... names) {
        MethodMapping m = new MethodMapping(this, padNames(names));
        m.ownerClass = c;
        c.methods.add(m);
    }

    private String[] padNames(String[] in) {
        String[] out = new String[namespaces.size()];
        for (int i = 0; i < out.length && i < in.length; i++) {
            out[i] = in[i];
        }
        return out;
    }

    // ------------------------------------------------------------------ lookup / remap

    public void reindex() {
        slashMapCache.clear();
        dottedMapCache.clear();
        byName.clear();
        for (ClassMapping c : classes) {
            for (int ns = 0; ns < c.names.length; ns++) {
                String n = c.names[ns];
                if (n != null) {
                    Map<String, ClassMapping> m = byName.get(ns);
                    if (m == null) {
                        m = new HashMap<String, ClassMapping>();
                        byName.put(ns, m);
                    }
                    m.put(n, c);
                }
            }
        }
    }

    public ClassMapping byName(int ns, String slashName) {
        if (ns < 0 || ns >= namespaces.size() || slashName == null) {
            return null;
        }
        Map<String, ClassMapping> m = byName.get(ns);
        return m == null ? null : m.get(slashName);
    }

    public ClassMapping byPrimaryName(String slashName) {
        return byName(primaryNs, slashName);
    }

    /** map from namespace {@code fromNs} class names (slash) to namespace {@code toNs} names. */
    public Map<String, String> slashMap(int fromNs, int toNs) {
        Integer key = fromNs * 64 + toNs;
        Map<String, String> cached = slashMapCache.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, String> m = new HashMap<String, String>();
        for (ClassMapping c : classes) {
            String from = c.name(fromNs);
            String to = c.name(toNs);
            if (from != null && to != null) {
                m.put(from, to);
            }
        }
        slashMapCache.put(key, m);
        return m;
    }

    /** map from primary (dotted) names to target namespace (dotted) names; nested classes use '.' too. */
    public Map<String, String> dottedMap(int toNs) {
        Map<String, String> cached = dottedMapCache.get(toNs);
        if (cached != null) {
            return cached;
        }
        Map<String, String> m = new HashMap<String, String>();
        for (ClassMapping c : classes) {
            String from = c.name(primaryNs);
            String to = c.name(toNs);
            if (from != null && to != null) {
                m.put(dotted(from), dotted(to));
            }
        }
        dottedMapCache.put(toNs, m);
        return m;
    }

    public static String dotted(String slashName) {
        if (slashName == null) {
            return null;
        }
        return slashName.replace('/', '.').replace('$', '.');
    }

    public static String slashed(String dottedName) {
        if (dottedName == null) {
            return null;
        }
        return dottedName.replace('.', '/');
    }

    // ------------------------------------------------------------------ java names

    private static final java.util.Set<String> JAVA_KEYWORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
            "null", "var", "record", "sealed", "permits", "yield"));

    /** Sanitize a Java identifier (method / field / parameter name). */
    public static String safeIdent(String name) {
        if (name == null || name.isEmpty()) {
            return "_";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (i == 0 ? Character.isJavaIdentifierStart(ch) : Character.isJavaIdentifierPart(ch)) {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString();
        if (JAVA_KEYWORDS.contains(out) || out.equals("_")) {
            out = out + "shadow_";
        }
        return out;
    }

    /**
     * Sanitize a <b>simple</b> class name.  Anonymous nested classes are mapped from "1"/"2"
     * to "_1"/"_2" and "_" (a Java 9 keyword) to "_shadow_" so that the generated source is
     * always valid; referenced type names are sanitized exactly the same way.
     */
    public static String safeSimpleName(String simple) {
        if (simple == null || simple.isEmpty()) {
            return "_";
        }
        if (Character.isJavaIdentifierStart(simple.charAt(0))) {
            return safeIdent(simple);
        }
        StringBuilder sb = new StringBuilder("_");
        for (int i = 0; i < simple.length(); i++) {
            char ch = simple.charAt(i);
            sb.append(Character.isJavaIdentifierPart(ch) ? ch : '_');
        }
        String out = sb.toString();
        if (JAVA_KEYWORDS.contains(out) || out.equals("_")) {
            out = out + "shadow_";
        }
        return out;
    }

    /**
     * Sanitized simple names of every segment of a binary class name's class part
     * (e.g. {@code class_3222$1$1} -> {@code [class_3222, _1, _1_1]}).
     *
     * <p>JLS&nbsp;8.1 forbids a member class from having the same simple name as any enclosing
     * class.  Real Fabric intermediary anonymous classes can chain like {@code $1$1}, whose
     * sanitized segments would both be {@code _1}; javac then rejects the file (and, worse,
     * stops entering the top-level classes listed after it).  Disambiguate deterministically
     * by appending {@code _1}, {@code _2}, ... to any segment that repeats an enclosing
     * segment.  Declarations and every type reference go through this same helper so the
     * emitted names always agree.
     */
    public static String[] safeClassNameChain(String clsPart) {
        String[] segments = clsPart.split("\\$");
        String[] out = new String[segments.length];
        for (int i = 0; i < segments.length; i++) {
            String base = safeSimpleName(segments[i]);
            String cand = base;
            int n = 1;
            while (containsName(out, i, cand)) {
                cand = base + "_" + n;
                n++;
            }
            out[i] = cand;
        }
        return out;
    }

    private static boolean containsName(String[] names, int count, String name) {
        for (int i = 0; i < count; i++) {
            if (names[i].equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Source style fully qualified name of a slash/binary class name, sanitizing nested
     * segment names consistently with the class declarations the generator emits.
     */
    public static String safeSourceName(String slashName) {
        if (slashName == null) {
            return "java.lang.Object";
        }
        int pkgEnd = slashName.lastIndexOf('/');
        String pkg = pkgEnd < 0 ? "" : slashName.substring(0, pkgEnd).replace('/', '.');
        String clsPart = pkgEnd < 0 ? slashName : slashName.substring(pkgEnd + 1);
        String[] chain = safeClassNameChain(clsPart);
        StringBuilder sb = new StringBuilder();
        if (!pkg.isEmpty()) {
            sb.append(pkg).append('.');
        }
        for (int i = 0; i < chain.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(chain[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ finalize (keys + ids)

    public void finalizeModel() {
        finalizeModel(false);
    }

    /**
     * @param preserveReturnOverloads keep methods that only differ in return type (bridges);
     *        needed before class-file enrichment can tell synthetic methods apart, so that the
     *        real method is not thrown away in favour of its compiler generated bridge.
     */
    public void finalizeModel(boolean preserveReturnOverloads) {
        reindex();
        List<ClassMapping> keep = new ArrayList<ClassMapping>();
        for (ClassMapping c : classes) {
            String cn = c.primaryName();
            if (cn == null || cn.isEmpty()) {
                warnings.add("class without primary name dropped: " + c);
                continue;
            }
            c.canonicalName = cn;
            c.canonicalKey = cn;
            // de-duplicate fields by primary name
            Map<String, FieldMapping> fields = new LinkedHashMap<String, FieldMapping>();
            for (FieldMapping f : c.fields) {
                String fn = f.primaryName();
                if (fn == null || fn.isEmpty()) {
                    continue;
                }
                if (fields.containsKey(fn)) {
                    continue;
                }
                fields.put(fn, f);
                f.canonicalKey = cn + "#" + fn + ":" + normalizedCanonicalFieldType(f);
                if (f.desc0 != null) {
                    f.canonicalDesc = remapDesc(f.desc0, 0, primaryNs);
                }
                f.ownerClass = c;
            }
            c.fields.clear();
            c.fields.addAll(fields.values());
            // de-duplicate methods by primary name + parameter descriptor
            Map<String, MethodMapping> methods = new LinkedHashMap<String, MethodMapping>();
            for (MethodMapping mm : c.methods) {
                String mn = mm.primaryName();
                if (mn == null || mn.isEmpty()) {
                    continue;
                }
                if (isConstructorOrSynthetic(mn)) {
                    continue;
                }
                String key = mn + "|" + (preserveReturnOverloads ? mm.fullDescKey() : mm.paramKey());
                if (methods.containsKey(key)) {
                    MethodMapping existing = methods.get(key);
                    // prefer the real (non-synthetic) method over its bridge
                    if (existing.synthetic && !mm.synthetic) {
                        methods.put(key, mm);
                    }
                    continue;
                }
                methods.put(key, mm);
                mm.ownerClass = c;
                if (mm.desc0 != null) {
                    mm.canonicalDesc = remapDesc(mm.desc0, 0, primaryNs);
                }
                mm.canonicalKey = cn + "#" + mn + ":" + canonicalMethodSig(mm);
            }
            c.methods.clear();
            c.methods.addAll(methods.values());
            keep.add(c);
        }
        classes.clear();
        classes.addAll(keep);

        Collections.sort(classes, new Comparator<ClassMapping>() {
            public int compare(ClassMapping a, ClassMapping b) {
                return a.canonicalName.compareTo(b.canonicalName);
            }
        });

        // assign stable compile-time ids; independent of namespace and of --limit/--filter
        Set<Integer> used = new HashSet<Integer>();
        for (ClassMapping c : classes) {
            Collections.sort(c.methods, new Comparator<MethodMapping>() {
                public int compare(MethodMapping a, MethodMapping b) {
                    return a.canonicalKey.compareTo(b.canonicalKey);
                }
            });
            Collections.sort(c.fields, new Comparator<FieldMapping>() {
                public int compare(FieldMapping a, FieldMapping b) {
                    return a.canonicalKey.compareTo(b.canonicalKey);
                }
            });
            for (MethodMapping mm : c.methods) {
                mm.id = uniqueId("M:" + mm.canonicalKey, used);
                mm.constName = String.format("M_%08X", mm.id);
            }
            for (FieldMapping f : c.fields) {
                f.id = uniqueId("F:" + f.canonicalKey, used);
                f.constName = String.format("F_%08X", f.id);
            }
        }
        reindex();
    }

    /**
     * After class-file enrichment, drop compiler generated bridge/synthetic methods when the class
     * also declares the real method with the same name and parameters (only return type differs).
     */
    public void dropSyntheticDuplicates() {
        for (ClassMapping c : classes) {
            Map<String, MethodMapping> keep = new LinkedHashMap<String, MethodMapping>();
            for (MethodMapping m : c.methods) {
                String key = m.primaryName() + "|" + m.paramKey();
                MethodMapping existing = keep.get(key);
                if (existing == null) {
                    keep.put(key, m);
                } else if (existing.synthetic && !m.synthetic) {
                    keep.put(key, m);
                }
            }
            c.methods.clear();
            c.methods.addAll(keep.values());
        }
        reindex();
    }

    public List<Object[]> constants() {
        List<Object[]> out = new ArrayList<Object[]>();
        for (ClassMapping c : classes) {
            for (MethodMapping m : c.methods) {
                out.add(new Object[] { m.constName, m.id });
            }
            for (FieldMapping f : c.fields) {
                out.add(new Object[] { f.constName, f.id });
            }
        }
        Collections.sort(out, new Comparator<Object[]>() {
            public int compare(Object[] a, Object[] b) {
                return ((String) a[0]).compareTo((String) b[0]);
            }
        });
        return out;
    }

    private static boolean isConstructorOrSynthetic(String name) {
        return name.equals("<init>") || name.equals("<clinit>") || name.startsWith("lambda$")
                || name.startsWith("access$") || name.startsWith("<");
    }

    private String canonicalMethodSig(MethodMapping mm) {
        if (mm.desc0 != null) {
            return mm.canonicalDesc == null ? mm.desc0 : mm.canonicalDesc;
        }
        StringBuilder sb = new StringBuilder();
        if (mm.namedReturnText != null) {
            sb.append(normalizeText(mm.namedReturnText));
        } else {
            sb.append('?');
        }
        sb.append(' ');
        if (mm.namedParamTexts != null) {
            for (int i = 0; i < mm.namedParamTexts.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(normalizeText(mm.namedParamTexts[i]));
            }
        }
        return sb.toString();
    }

    private String normalizedCanonicalFieldType(FieldMapping f) {
        if (f.desc0 != null) {
            return remapDesc(f.desc0, 0, primaryNs);
        }
        return normalizeText(f.namedTypeText);
    }

    public static String normalizeText(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("\\s+", "");
    }

    private static int uniqueId(String key, Set<Integer> used) {
        int id = hash32(key);
        while (used.contains(id)) {
            id = (id + 1) & 0x7fffffff;
        }
        used.add(id);
        return id;
    }

    private static int hash32(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= (h >>> 32);
        return (int) (h & 0x7fffffff);
    }

    // ------------------------------------------------------------------ descriptor helpers

    /** Remap a JVM type descriptor from namespace {@code fromNs} class names to {@code toNs}. */
    public String remapDesc(String desc, int fromNs, int toNs) {
        if (desc == null || fromNs == toNs) {
            return desc;
        }
        Map<String, String> map = slashMap(fromNs, toNs);
        StringBuilder out = new StringBuilder(desc.length());
        int i = 0;
        while (i < desc.length()) {
            char ch = desc.charAt(i);
            if (ch == 'L') {
                int end = desc.indexOf(';', i);
                if (end < 0) {
                    out.append(desc, i, desc.length());
                    break;
                }
                String cls = desc.substring(i + 1, end);
                String remapped = map.get(cls);
                out.append('L').append(remapped == null ? cls : remapped).append(';');
                i = end + 1;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    /** Split a method descriptor into [returnDesc, paramDesc...]. */
    public static String[] splitMethodDesc(String desc) {
        List<String> parts = new ArrayList<String>();
        if (desc == null || desc.isEmpty()) {
            return new String[] { "L", "" };
        }
        int i = desc.indexOf('(');
        int end = desc.indexOf(')');
        if (i < 0 || end < i) {
            // not a method descriptor: treat whole text as the return type without params
            return new String[] { desc };
        }
        String params = desc.substring(i + 1, end);
        String ret = desc.substring(end + 1);
        int p = 0;
        while (p < params.length()) {
            int start = p;
            while (params.charAt(p) == '[') {
                p++;
            }
            char c = params.charAt(p);
            if (c == 'L') {
                p = params.indexOf(';', p) + 1;
            } else {
                p++;
            }
            parts.add(params.substring(start, p));
        }
        String[] out = new String[parts.size() + 1];
        out[0] = ret;
        for (int k = 0; k < parts.size(); k++) {
            out[k + 1] = parts.get(k);
        }
        return out;
    }

    /** Java source spelling of a single type descriptor (class names must already be remapped). */
    public static String descToSource(String desc) {
        if (desc == null) {
            return "java.lang.Object";
        }
        if (desc.isEmpty()) {
            // 某些映射格式（如 Forge TSRG2 的 joined.tsrg）不提供字段描述符；
            // 用它生成的 Tiny v2 字段行会带空 desc。此时退化为 Object，
            // 由 --classfile-index 从真实 jar 恢复精确类型（若无索引则仅为占位，不崩）。
            return "java.lang.Object";
        }
        StringBuilder arrays = new StringBuilder();
        int i = 0;
        while (i < desc.length() && desc.charAt(i) == '[') {
            arrays.append("[]");
            i++;
        }
        String tail = desc.substring(i);
        if (tail.isEmpty()) {
            // malformed descriptor such as "[" or "L": placeholder instead of IndexOutOfBounds
            return "java.lang.Object" + arrays;
        }
        char c = tail.charAt(0);
        String base;
        switch (c) {
            case 'B': base = "byte"; break;
            case 'C': base = "char"; break;
            case 'D': base = "double"; break;
            case 'F': base = "float"; break;
            case 'I': base = "int"; break;
            case 'J': base = "long"; break;
            case 'S': base = "short"; break;
            case 'Z': base = "boolean"; break;
            case 'V': base = "void"; break;
            case 'L': {
                int semi = tail.indexOf(';');
                String name = semi < 0 ? tail.substring(1) : tail.substring(1, semi);
                base = name.isEmpty() ? "java.lang.Object" : safeSourceName(name);
                break;
            }
            default:
                base = tail;
        }
        return base + arrays;
    }

    /** Field type text in the requested namespace output. */
    public String fieldTypeText(FieldMapping f, int ns) {
        if (f.desc0 != null && !f.desc0.isEmpty()) {
            return descToSource(remapDesc(f.desc0, 0, ns));
        }
        String text = remapTypeText(f.namedTypeText, ns);
        // A mapping file may legitimately carry no field type (Forge TSRG2 joined.tsrg).
        // Without --classfile-index recovery the only safe placeholder is Object; the
        // generator reports how many fields fell back so this is visible, not silent.
        return (text == null || text.isEmpty()) ? "java.lang.Object" : text;
    }

    public String methodReturnText(MethodMapping m, int ns) {
        if (m.desc0 != null && !m.desc0.isEmpty()) {
            String[] parts = splitMethodDesc(remapDesc(m.desc0, 0, ns));
            if (parts.length > 0) {
                return descToSource(parts[0]);
            }
        }
        String text = remapTypeText(m.namedReturnText, ns);
        return (text == null || text.isEmpty()) ? "java.lang.Object" : text;
    }

    public List<String> methodParamTexts(MethodMapping m, int ns) {
        List<String> out = new ArrayList<String>();
        if (m.desc0 != null && !m.desc0.isEmpty()) {
            String[] parts = splitMethodDesc(remapDesc(m.desc0, 0, ns));
            for (int i = 1; i < parts.length; i++) {
                String p = descToSource(parts[i]);
                out.add(p == null || p.isEmpty() ? "java.lang.Object" : p);
            }
            return out;
        }
        if (m.namedParamTexts != null) {
            for (String p : m.namedParamTexts) {
                String text = remapTypeText(p, ns);
                out.add(text == null || text.isEmpty() ? "java.lang.Object" : text);
            }
        }
        return out;
    }

    public boolean methodVarargs(MethodMapping m) {
        if (m.proguardVarargs) {
            return true;
        }
        if (m.namedParamTexts != null && m.namedParamTexts.length > 0) {
            return m.namedParamTexts[m.namedParamTexts.length - 1].endsWith("...");
        }
        return false;
    }

    /** Remap class names inside a source style type text (primary ns -> target ns). */
    public String remapTypeText(String text, int ns) {
        if (text == null) {
            return null;
        }
        if (ns == primaryNs) {
            return text;
        }
        Map<String, String> map = dottedMap(ns);
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (Character.isJavaIdentifierStart(ch)) {
                int j = i;
                while (j < text.length()) {
                    while (j < text.length() && Character.isJavaIdentifierPart(text.charAt(j))) {
                        j++;
                    }
                    if (j + 1 < text.length() && text.charAt(j) == '.'
                            && Character.isJavaIdentifierStart(text.charAt(j + 1))) {
                        j++;
                    } else {
                        break;
                    }
                }
                String chain = text.substring(i, j);
                String replaced = map.get(chain);
                out.append(replaced == null ? chain : replaced);
                i = j;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    /** Target namespace source FQN (with dots, nested classes with dots) for a class mapping. */
    public String classSourceName(ClassMapping c, int ns) {
        String n = c.name(ns);
        return n == null ? null : n.replace('/', '.').replace('$', '.');
    }

    // ------------------------------------------------------------------ merge

    /**
     * Merge another mapping set into this one through a shared namespace.
     *
     * <p>This is how the three ecosystems are assembled: e.g. a Tiny pair that supplies
     * {@code official+intermediary} can be merged with a pair that supplies
     * {@code intermediary+named} to obtain all three names at once.  Matching is done by
     * namespace label first, then by role (NAMED/INTERMEDIARY/...).</p>
     */
    public void mergeFrom(MappingSet extra) {
        reindex();
        int sharedBase = -1;
        int sharedExtra = -1;
        outer:
        for (int b = 0; b < namespaces.size(); b++) {
            for (int e = 0; e < extra.namespaces.size(); e++) {
                if (namespaces.get(b).label.equalsIgnoreCase(extra.namespaces.get(e).label)) {
                    sharedBase = b;
                    sharedExtra = e;
                    break outer;
                }
            }
        }
        if (sharedBase < 0) {
            outer:
            for (int b = 0; b < namespaces.size(); b++) {
                if (namespaces.get(b).role == Role.CUSTOM) {
                    continue;
                }
                for (int e = 0; e < extra.namespaces.size(); e++) {
                    if (extra.namespaces.get(e).role != Role.CUSTOM
                            && extra.namespaces.get(e).role == namespaces.get(b).role) {
                        sharedBase = b;
                        sharedExtra = e;
                        break outer;
                    }
                }
            }
        }
        if (sharedBase < 0) {
            throw new IllegalArgumentException("cannot merge mapping '" + extra.sourceName
                    + "': no shared namespace label/role with '" + sourceName + "'");
        }
        int extraCount = extra.namespaces.size();
        int[] extraToBase = new int[extraCount];
        for (int e = 0; e < extraCount; e++) {
            if (e == sharedExtra) {
                extraToBase[e] = sharedBase;
                continue;
            }
            String label = extra.namespaces.get(e).label;
            int existing = -1;
            for (int b = 0; b < namespaces.size(); b++) {
                if (namespaces.get(b).label.equalsIgnoreCase(label)) {
                    existing = b;
                    break;
                }
            }
            if (existing < 0) {
                namespaces.add(new NamespaceInfo(label, extra.namespaces.get(e).role));
                existing = namespaces.size() - 1;
            }
            extraToBase[e] = existing;
        }
        int newNsCount = namespaces.size();
        // grow base name arrays + member name arrays (copy existing values through)
        for (ClassMapping c : classes) {
            c.names2 = grow(c.names, newNsCount);
            for (FieldMapping f : c.fields) {
                f.names2 = grow(f.names, newNsCount);
            }
            for (MethodMapping m : c.methods) {
                m.names2 = grow(m.names, newNsCount);
            }
        }
        for (ClassMapping ec : extra.classes) {
            String sharedName = ec.name(sharedExtra);
            if (sharedName == null) {
                continue;
            }
            ClassMapping bc = byName(sharedBase, sharedName);
            if (bc == null) {
                String[] names = new String[newNsCount];
                for (int e = 0; e < extraCount; e++) {
                    names[extraToBase[e]] = ec.name(e);
                }
                bc = addClass(names);
                for (FieldMapping ef : ec.fields) {
                    String[] fnames = new String[newNsCount];
                    for (int e = 0; e < extraCount; e++) {
                        fnames[extraToBase[e]] = ef.name(e);
                    }
                    FieldMapping nf = new FieldMapping(this, fnames);
                    nf.ownerClass = bc;
                    bc.fields.add(nf);
                }
                for (MethodMapping em : ec.methods) {
                    String[] mnames = new String[newNsCount];
                    for (int e = 0; e < extraCount; e++) {
                        mnames[extraToBase[e]] = em.name(e);
                    }
                    MethodMapping nm = new MethodMapping(this, mnames);
                    nm.ownerClass = bc;
                    bc.methods.add(nm);
                }
                continue;
            }
            for (int e = 0; e < extraCount; e++) {
                if (ec.name(e) != null && bc.names2[extraToBase[e]] == null) {
                    bc.names2[extraToBase[e]] = ec.name(e);
                }
            }
            mergeFields(bc, ec, sharedBase, sharedExtra, extraToBase, extraCount);
            mergeMethods(bc, ec, sharedBase, sharedExtra, extraToBase, extraCount);
        }
        commitNames();
        resolvePrimary();
        warnings.addAll(extra.warnings);
    }

    private void mergeFields(ClassMapping bc, ClassMapping ec, int sharedBase, int sharedExtra,
            int[] extraToBase, int extraCount) {
        for (FieldMapping ef : ec.fields) {
            String en = ef.name(sharedExtra);
            if (en == null) {
                continue;
            }
            FieldMapping target = null;
            for (FieldMapping bf : bc.fields) {
                if (en.equals(bf.name(sharedBase))) {
                    target = bf;
                    break;
                }
            }
            if (target == null) {
                String[] names = new String[namespaces.size()];
                for (int e = 0; e < extraCount; e++) {
                    names[extraToBase[e]] = ef.name(e);
                }
                FieldMapping nf = new FieldMapping(this, names);
                nf.ownerClass = bc;
                bc.fields.add(nf);
            } else {
                for (int e = 0; e < extraCount; e++) {
                    if (target.names2[extraToBase[e]] == null && ef.name(e) != null) {
                        target.names2[extraToBase[e]] = ef.name(e);
                    }
                }
            }
        }
    }

    private void mergeMethods(ClassMapping bc, ClassMapping ec, int sharedBase, int sharedExtra,
            int[] extraToBase, int extraCount) {
        for (MethodMapping em : ec.methods) {
            String en = em.name(sharedExtra);
            if (en == null) {
                continue;
            }
            int paramCount = paramCount(em);
            MethodMapping target = null;
            for (MethodMapping bm : bc.methods) {
                if (bm.names2[sharedBase] != null && bm.names2[sharedBase].equals(en)
                        && paramCount(bm) == paramCount
                        && !bm.consumedByMerge) {
                    target = bm;
                    break;
                }
            }
            if (target == null) {
                String[] names = new String[namespaces.size()];
                for (int e = 0; e < extraCount; e++) {
                    names[extraToBase[e]] = em.name(e);
                }
                MethodMapping nm = new MethodMapping(this, names);
                nm.ownerClass = bc;
                nm.consumedByMerge = true;
                bc.methods.add(nm);
            } else {
                for (int e = 0; e < extraCount; e++) {
                    if (target.names2[extraToBase[e]] == null && em.name(e) != null) {
                        target.names2[extraToBase[e]] = em.name(e);
                    }
                }
                target.consumedByMerge = true;
            }
        }
    }

    private static int paramCount(MethodMapping m) {
        if (m.desc0 != null) {
            String[] parts = splitMethodDesc(m.desc0);
            return parts.length - 1;
        }
        return m.namedParamTexts == null ? 0 : m.namedParamTexts.length;
    }

    private static String[] grow(String[] in, int size) {
        String[] out = new String[size];
        if (in != null) {
            System.arraycopy(in, 0, out, 0, Math.min(in.length, size));
        }
        return out;
    }

    private void commitNames() {
        for (ClassMapping c : classes) {
            if (c.names2 != null) {
                c.names = c.names2;
                c.names2 = null;
            }
            for (FieldMapping f : c.fields) {
                if (f.names2 != null) {
                    f.names = f.names2;
                    f.names2 = null;
                }
            }
            for (MethodMapping m : c.methods) {
                if (m.names2 != null) {
                    m.names = m.names2;
                    m.names2 = null;
                }
            }
        }
    }
}
