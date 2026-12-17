package gen_nms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import gen_nms.MappingSet.ClassMapping;
import gen_nms.MappingSet.FieldMapping;
import gen_nms.MappingSet.MethodMapping;

/**
 * NMS shadow class generator — M-A brick of the mod-side shadow layer.
 *
 * <p>Takes a namespace-aware mapping set (Tiny v2 and/or Mojang ProGuard format) and emits
 * plain Java stubs for {@code net.minecraft.*} (or any mapping namespace), one thin dispatch
 * stub per method:</p>
 *
 * <pre>
 *   public int getTicks() {
 *       return gen_nms.shadow.ShadowMemory.readI32(this, gen_nms.shadow.ShadowIds0.M_0F3A11C2);
 *   }
 * </pre>
 *
 * <p>Design constraints (from the shared-memory architecture review):</p>
 * <ul>
 *   <li>methods are never {@code final}/{@code abstract} (Mixin must be able to inject/overwrite);</li>
 *   <li>stubs are <b>thin</b>: one forwarding statement, primitive parameters, no boxing, no
 *       {@code Object...} varargs dispatch (that costs 5-20 ns/call and would destroy the 4.98 ns
 *       block-read path);</li>
 *   <li>the method id is a compile-time constant ({@code static final int}) so the JIT can fold
 *       the branch completely;</li>
 *   <li>all namespaces are generated from the <b>same</b> mapping model, so a method keeps the
 *       same id in every namespace (one dispatch table, not three implementations);</li>
 *   <li>category A read-only getters use the direct shared-memory read skeleton
 *       ({@code ShadowMemory}, Unsafe-ready) — no JNI on the hot read path.</li>
 * </ul>
 *
 * <p>CLI: {@code java -cp <build> gen_nms.ShadowGenerator <mappings> <outDir> <limit> [options]}</p>
 */
public final class ShadowGenerator {

    private static final int ID_CHUNK_SIZE = 8000;
    private static final int SLOT_CHUNK_SIZE = 8000;
    private static final String SHADOW_PKG = "gen_nms.shadow";
    private static final String SHADOW_PKG_DIR = "gen_nms/shadow";

    /**
     * Enum-bridged classes (canonical slash names) resolved for this run: their generated Java
     * form is a real {@code enum} shell whose ordinals are the server enum's declaration order,
     * and the dispatch ABI carries their constants as {@code int} ordinals.
     */
    private static final Set<String> ENUM_BRIDGED = new HashSet<String>();

    /**
     * Extra value slots per generated class ({@code canonical class -> member names}) added by
     * {@code --carrier-slot}.  A state-carrier class (e.g. BlockState.stateId) gets an extra int
     * slot plus {@code shadow<Member>()} accessors; a curated C++ handler fills the slot after
     * allocating the returned shadow object.
     */
    private static final Map<String, List<String>> CARRIER_SLOTS =
            new LinkedHashMap<String, List<String>>();


    // ------------------------------------------------------------------ configuration

    private static final class Config {
        final List<String> mappingFiles = new ArrayList<String>();
        Path outDir;
        int limit = 50;
        final List<String> nsSelectors = new ArrayList<String>();
        final List<String> roleOverrides = new ArrayList<String>();
        String primarySelector;
        Path hintsFile;
        Path classfileIndexJar;
        /** namespace selector used to match the class-file index (default: primary). */
        String classfileIndexNs;
        /** optional TSV report: field type recovered from bytecode vs generated type. */
        Path fieldReport;
        String filter;
        boolean split;
        boolean noRuntime;
        boolean noHierarchy;
        /** only emit classes that were found in the --classfile-index jar (server-side classes). */
        boolean onlyIndexed;
        /** top level classes forced into the selection (--include, canonical slash name). */
        final List<String> includeTops = new ArrayList<String>();
        /** output directory of the generated C++ dispatch table (null = do not emit it). */
        Path dispatchOut;
        /** curated dispatch spec: canonicalKey <TAB> C++ handler symbol (implements the method). */
        Path dispatchSpec;
        /**
         * optional TSV dump of the dispatch plan (id, class, name, descriptor, category,
         * generated-body kind, dispatchable, cannot-reason, handler).  Evidence / survey output;
         * never read back by the generator.
         */
        Path dispatchReport;
        /** real parameterized constructor plan TSV (see tools/codegen/gen-nms/ctor_plan.py). */
        Path ctorPlan;
        /**
         * enum-bridged classes (canonical slash name, repeatable): the Java tree emits a real
         * {@code enum} constant set with ordinals identical to the server enum, and the dispatch
         * ABI carries those constants as {@code int} ordinals in both directions (no C++ enum
         * instance, no fake object).
         */
        final List<String> enumBridges = new ArrayList<String>();
        boolean enumBridgeAll = false;
        /**
         * extra value slots for carrier classes: {@code <canonicalClass>:<member>} (repeatable).
         * Used for state-carrier classes (e.g. BlockState.stateId) whose state is written by a
         * curated C++ handler after allocating the object.
         */
        final List<String> carrierSlots = new ArrayList<String>();
    }

    public static void main(String[] args) {
        try {
            Config cfg = parseArgs(args);
            run(cfg);
        } catch (UsageException u) {
            System.err.println("error: " + u.getMessage());
            System.err.println();
            System.err.println(usage());
            System.exit(2);
        } catch (Exception e) {
            System.err.println("error: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageException(String m) {
            super(m);
        }
    }

    private static String usage() {
        return String.join("\n",
                "usage: java gen_nms.ShadowGenerator <mappings> <outDir> <limit> [options]",
                "",
                "  <mappings>              mapping file (Tiny v2 or Mojang ProGuard format)",
                "  <outDir>                output root directory",
                "  <limit>                 max number of top level classes (0 = all)",
                "",
                "options:",
                "  --mappings <file>       additional mapping file, merged through a shared namespace",
                "  --namespace <sel>       namespace to emit (label, role or 0-based index); repeatable",
                "  --primary <sel>         canonical/id namespace (default: role NAMED)",
                "  --role <sel>=<role>     override namespace role (OFFICIAL|INTERMEDIARY|NAMED|SPIGOT|SRG|CUSTOM)",
                "  --hints <file>          hierarchy/interface/enum/deprecated side-car file",
                "  --classfile-index <jar> recover access flags + inheritance + field descriptors from a server jar",
                "  --classfile-index-ns <sel> namespace whose names match the jar classes (default: primary)",
                "  --filter <substr>       only classes whose canonical name contains <substr>",
                "  --report-fields <file>  write TSV: classfile field type vs generated field type",
                "  --split                 write each namespace into <outDir>/<label>/ with its own runtime",
                "  --no-runtime            do not emit gen_nms.shadow.ShadowMemory / ShadowIds*",
                "  --no-hierarchy          do not emit extends/implements (compile-safety fallback)",
                "  --only-classfile-indexed only emit classes that exist in the --classfile-index jar (server-only tree)",
                "  --include <class>       additionally emit this top level class (canonical slash name; repeatable)",
                "  --dispatch-spec <file>  curated dispatch spec: '<canonicalKey>\\t<handlerSymbol>' or",
                "                          '<canonicalKey>\\tjava_native\\t<rule>' per line (rule: expr:<java",
                "                          expression>, stmts:<java statements>, singleton:<class>)",
                "  --dispatch-out <dir>    emit the C++ dispatch table (shadow_dispatch_table.h/.cpp) into <dir>",
                "  --dispatch-report <file> write the dispatch plan as TSV (id/class/name/desc/kind/handler)",
                "  --enum-bridge-all       emit every real server enum (class-file ACC_ENUM with enum",
                "                          constants) as a real Java enum shell; implies --enum-bridge",
                "                          for each of them (constants, values(), valueOf(), ordinal()",
                "                          and enum-constant bodies all become real)",
                "  --enum-bridge <class>   emit <class> as a real enum shell and carry its constants as",
                "                          ordinals across the dispatch ABI (canonical slash name; repeatable;",
                "                          requires --classfile-index; the class must also be --include'd)",
                "  --carrier-slot <c>:<m>  add an extra int shadow slot <m> to generated class <c> and emit",
                "                          shadow<Member>()/shadow<Member>(int) accessors (repeatable)",
                "  --ctor-plan <file>      real parameterized constructor plan TSV from ctor_plan.py",
                "                          (<intermediary slash class>\\t<param Java types>\\t<field=argN;...>)");
    }

    private static Config parseArgs(String[] args) {
        Config cfg = new Config();
        List<String> positional = new ArrayList<String>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--mappings")) {
                cfg.mappingFiles.add(need(args, ++i, a));
            } else if (a.equals("--namespace") || a.equals("--ns")) {
                cfg.nsSelectors.add(need(args, ++i, a));
            } else if (a.equals("--primary")) {
                cfg.primarySelector = need(args, ++i, a);
            } else if (a.equals("--role")) {
                cfg.roleOverrides.add(need(args, ++i, a));
            } else if (a.equals("--hints")) {
                cfg.hintsFile = Paths.get(need(args, ++i, a));
            } else if (a.equals("--classfile-index")) {
                cfg.classfileIndexJar = Paths.get(need(args, ++i, a));
            } else if (a.equals("--classfile-index-ns")) {
                cfg.classfileIndexNs = need(args, ++i, a);
            } else if (a.equals("--report-fields")) {
                cfg.fieldReport = Paths.get(need(args, ++i, a));
            } else if (a.equals("--out")) {
                cfg.outDir = Paths.get(need(args, ++i, a));
            } else if (a.equals("--filter")) {
                cfg.filter = need(args, ++i, a);
            } else if (a.equals("--limit")) {
                cfg.limit = Integer.parseInt(need(args, ++i, a));
            } else if (a.equals("--split")) {
                cfg.split = true;
            } else if (a.equals("--no-runtime")) {
                cfg.noRuntime = true;
            } else if (a.equals("--no-hierarchy")) {
                cfg.noHierarchy = true;
            } else if (a.equals("--only-classfile-indexed")) {
                cfg.onlyIndexed = true;
            } else if (a.equals("--include")) {
                cfg.includeTops.add(need(args, ++i, a));
            } else if (a.equals("--dispatch-spec")) {
                cfg.dispatchSpec = Paths.get(need(args, ++i, a));
            } else if (a.equals("--dispatch-report")) {
                cfg.dispatchReport = Paths.get(need(args, ++i, a));
            } else if (a.equals("--dispatch-out")) {
                cfg.dispatchOut = Paths.get(need(args, ++i, a));
            } else if (a.equals("--enum-bridge-all")) {
                cfg.enumBridgeAll = true;
            } else if (a.equals("--enum-bridge")) {
                cfg.enumBridges.add(need(args, ++i, a));
            } else if (a.equals("--carrier-slot")) {
                cfg.carrierSlots.add(need(args, ++i, a));
            } else if (a.equals("--ctor-plan")) {
                cfg.ctorPlan = Paths.get(need(args, ++i, a));
            } else if (a.equals("--help") || a.equals("-h")) {
                throw new UsageException("help requested");
            } else if (a.startsWith("--")) {
                throw new UsageException("unknown option: " + a);
            } else {
                positional.add(a);
            }
        }
        if (!positional.isEmpty()) {
            cfg.mappingFiles.add(positional.get(0));
        }
        if (positional.size() >= 2) {
            cfg.outDir = Paths.get(positional.get(1));
        }
        if (positional.size() >= 3) {
            cfg.limit = Integer.parseInt(positional.get(2));
        }
        if (cfg.mappingFiles.isEmpty()) {
            throw new UsageException("no mapping file given");
        }
        if (cfg.outDir == null) {
            throw new UsageException("no output directory given");
        }
        if (cfg.dispatchOut != null && cfg.dispatchSpec != null && !Files.isReadable(cfg.dispatchSpec)) {
            throw new UsageException("--dispatch-spec not readable: " + cfg.dispatchSpec);
        }
        return cfg;
    }

    private static String need(String[] args, int i, String opt) {
        if (i >= args.length) {
            throw new UsageException("missing value for " + opt);
        }
        return args[i];
    }

    // ------------------------------------------------------------------ C++ dispatch plan

    /** Curated dispatch spec: canonical method key -> C++ handler symbol that implements it. */
    private static final class DispatchPlan {
        /** canonicalKey -> handler symbol (force thin dispatch body + non-null fn pointer). */
        final Map<String, String> handlers = new TreeMap<String, String>();
        /**
         * canonicalKey -> Java-native rule (dispatch ABI is not crossed at all: the generated
         * body is ordinary Java that replicates the real bytecode).  Rules:
         * {@code expr:<expression>} (body = {@code return <expression>;}),
         * {@code stmts:<statements>} (body verbatim), {@code singleton:<class>} (body returns the
         * process-wide single host-world instance of {@code <class>}).
         */
        final Map<String, String> javaRules = new TreeMap<String, String>();
        /** canonical keys from the spec that were not found in the selected class set. */
        final List<String> unresolved = new ArrayList<String>();
    }

    /** canonical classes that must expose a process-wide {@code shadowSingleton()} accessor. */
    private static final Set<String> SINGLETON_TARGETS = new TreeSet<String>();

    /**
     * Sentinel handler symbol of the generated dispatch table's java_native category: the method
     * is implemented in Java (0 JNI) and the table entry records that fact instead of
     * {@code fn == nullptr}.  The sentinel handler exists in native/src/bridge/shadowdispatch.cpp
     * only so the table is self-describing; no generated Java body ever calls it.
     */
    private static final String JAVA_NATIVE_HANDLER = "mc_shadow_h_java_native_entry";

    /** Per-method dispatch decision, computed once from the primary namespace and reused for
     *  every emitted namespace (method ids are namespace independent). */
    private static final class MethodDispatch {
        /** true = the generated body may route through ShadowDispatch (carryable shapes). */
        boolean dispatchable;
        /** ShadowDispatch.<helper> suffix: i32/i64/f32/f64/z/i8/i16/c/v/ref. */
        String helper;
        /** FNV-1a 32 hash of the canonical JVM descriptor (exchanged with the C++ table). */
        int sigHash;
        /** "cls#name:desc" diagnostic key. */
        String key;
        /** why a curated/ C method cannot be dispatched (null when dispatchable). */
        String cannotReason;
        /** curated C++ handler symbol; null = no C++ handler for this method. */
        String handlerSymbol;
        /**
         * non-null = java_native category: the generated body is this ordinary Java code (the
         * dispatch ABI is not crossed; 0 JNI).  The table entry is marked with the java_native
         * sentinel so diagnostics can report it as implemented-in-Java rather than absent.
         */
        String javaBody;
        /** true = the table entry is a java_native entry (implemented in Java, no C++ handler). */
        boolean javaNative;
        /** Java source type of every parameter (primary namespace), in declaration order. */
        List<String> paramTypes = new ArrayList<String>();
        /** true = the parameter is a shadow-object reference (carried as its nativePtr). */
        boolean[] refParam = new boolean[0];
        /** non-null = reference result: Java source name of the returned shadow class. */
        String refReturnSourceType;
        /** true = a handler may return the receiver; the generated body then returns `this`. */
        boolean selfReturnSafe;
        /** Number of declared parameters (0..8): the Java body calls the arity-suffixed entry. */
        int arity;
        /** true = the parameter is a bridged enum constant, carried as its ordinal. */
        boolean[] enumParam = new boolean[0];
        /** non-null = enum-bridged return: Java source name restored from the returned ordinal. */
        String enumReturnSourceType;
        /** true = the receiver is a bridged enum constant, carried as its ordinal. */
        boolean enumReceiver;
    }

    /**
     * Remove methods whose JVM descriptor references a nested type that is missing from the
     * mapping while its top level class IS generated.  Such a type would have to be written as a
     * source-level {@code Outer.Inner} reference, but the generated {@code Outer} shadows the
     * server-jar class of the same binary name, so javac cannot resolve it from the classpath.
     */
    private static int dropUnresolvableMethods(MappingSet set, Set<String> generated,
            List<ClassMapping> generatedClasses) {
        Set<String> tops = new HashSet<String>();
        for (String name : generated) {
            int dollar = name.indexOf('$');
            tops.add(dollar < 0 ? name : name.substring(0, dollar));
        }
        int dropped = 0;
        for (ClassMapping c : generatedClasses) {
            Iterator<MethodMapping> it = c.methods.iterator();
            while (it.hasNext()) {
                MethodMapping m = it.next();
                String desc = m.canonicalDesc != null ? m.canonicalDesc : m.desc0;
                if (desc == null) {
                    continue;
                }
                if (firstUnresolvableNestedType(desc, generated, tops) != null) {
                    it.remove();
                    dropped++;
                }
            }
        }
        return dropped;
    }

    private static String firstUnresolvableNestedType(String desc, Set<String> generated,
            Set<String> generatedTops) {
        int i = 0;
        while (i < desc.length()) {
            if (desc.charAt(i) == 'L') {
                int end = desc.indexOf(';', i);
                if (end < 0) {
                    return null;
                }
                String type = desc.substring(i + 1, end);
                int dollar = type.indexOf('$');
                if (dollar >= 0) {
                    String top = type.substring(0, dollar);
                    if (generatedTops.contains(top) && !generated.contains(type)) {
                        return type;
                    }
                }
                i = end + 1;
            } else {
                i++;
            }
        }
        return null;
    }

    private static DispatchPlan loadDispatchPlan(Path spec) throws IOException {
        DispatchPlan plan = new DispatchPlan();
        if (spec == null) {
            return plan;
        }
        if (!Files.isReadable(spec)) {
            throw new IOException("dispatch spec not readable: " + spec.toAbsolutePath());
        }
        for (String raw : Files.readAllLines(spec, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\t");
            if (parts.length != 2 && parts.length != 3) {
                throw new IOException("dispatch spec line must be '<canonicalKey>\\t<handlerSymbol>'"
                        + " or '<canonicalKey>\\tjava_native\\t<rule>': " + line);
            }
            String key = parts[0].trim();
            String symbol = parts[1].trim();
            if (key.isEmpty()) {
                throw new IOException("dispatch spec line has an empty key: " + line);
            }
            if (parts.length == 3) {
                if (!"java_native".equals(symbol)) {
                    throw new IOException("dispatch spec 3-column line must name the java_native"
                            + " category: " + line);
                }
                String rule = parts[2].trim();
                if (!(rule.startsWith("expr:") || rule.startsWith("stmts:")
                        || rule.startsWith("singleton:") || rule.startsWith("algo:"))) {
                    throw new IOException("java_native rule must be expr:/stmts:/singleton:: "
                            + line);
                }
                if (rule.length() <= rule.indexOf(':') + 1) {
                    throw new IOException("java_native rule is empty: " + line);
                }
                String prev = plan.javaRules.put(key, rule);
                if (prev != null || plan.handlers.containsKey(key)) {
                    throw new IOException("dispatch spec lists the same method twice: " + key);
                }
                continue;
            }
            if (!symbol.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IOException("dispatch spec line has an invalid key/symbol: " + line);
            }
            String prev = plan.handlers.put(key, symbol);
            if (prev != null || plan.javaRules.containsKey(key)) {
                throw new IOException("dispatch spec lists the same method twice: " + key);
            }
        }
        return plan;
    }

    /** Normalize a CLI class argument ("net.minecraft.core.Direction", "L...;", "a/b") to a
     *  canonical slash name ("L...;" descriptor form and dot form are accepted too). */
    private static String normalizeClassArg(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("L") && s.endsWith(";")) {
            s = s.substring(1, s.length() - 1);
        }
        s = s.replace('.', '/');
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        if (s.isEmpty() || !isValidSlashName(s)) {
            throw new UsageException("invalid class name: " + raw);
        }
        return s;
    }

    private static boolean isPrimitiveSourceType(String type) {        if (type == null) {
            return false;
        }
        switch (type) {
            case "byte":
            case "short":
            case "int":
            case "long":
            case "float":
            case "double":
            case "boolean":
            case "char":
                return true;
            default:
                return false;
        }
    }

    /** ShadowDispatch helper suffix for a Java source return type (null = not dispatchable). */
    private static String dispatchHelper(String ret) {
        if (ret == null) {
            return null;
        }
        switch (ret) {
            case "void":
                return "v";
            case "byte":
                return "i8";
            case "short":
                return "i16";
            case "int":
                return "i32";
            case "long":
                return "i64";
            case "float":
                return "f32";
            case "double":
                return "f64";
            case "boolean":
                return "z";
            case "char":
                return "c";
            default:
                return null;
        }
    }

    /** Java expression widening one primitive argument into the long slot handed to dispatch. */
    private static String dispatchArgExpr(String type, String arg) {
        if ("float".equals(type)) {
            return "(long) java.lang.Float.floatToRawIntBits(" + arg + ")";
        }
        if ("double".equals(type)) {
            return "java.lang.Double.doubleToRawLongBits(" + arg + ")";
        }
        if ("boolean".equals(type)) {
            return "(" + arg + " ? 1L : 0L)";
        }
        return "(long) " + arg;
    }

    /** FNV-1a 32 of the canonical descriptor; embedded in both Java call sites and the C++ table. */
    private static int fnv32(String s) {
        int h = 0x811C9DC5;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x01000193;
        }
        return h;
    }

    private static String javaIntLiteral(int value) {
        if (value < 0) {
            return "(int) 0x" + String.format("%08X", value) + "L";
        }
        return "0x" + String.format("%08X", value);
    }

    /** Describe exactly what the dispatch ABI cannot carry, for the explicit refusal message. */
    private static String dispatchCannotReason(String ret, List<String> params, boolean varargs,
            String desc, Set<String> concreteClasses, boolean[] enumParam, boolean curated,
            Set<String> generatedInterfaces) {
        if (varargs) {
            return "varargs parameter";
        }
        if (desc == null || !desc.startsWith("(")) {
            return "mapping has no JVM method descriptor";
        }
        if (params.size() > 8) {
            return "more than 8 parameters (" + params.size() + "), dispatch ABI carries at most 8";
        }
        List<String> paramDesc = descriptorParamTypes(desc);
        if (paramDesc.size() != params.size()) {
            return "mapping parameter list (" + params.size() + ") and JVM descriptor ("
                    + paramDesc.size() + " parameters) disagree";
        }
        for (int i = 0; i < params.size(); i++) {
            String p = params.get(i);
            if (isPrimitiveSourceType(p)) {
                continue;
            }
            if (enumParam != null && i < enumParam.length && enumParam[i]) {
                continue; // bridged enum constant: carried as its ordinal (checked by the handler)
            }
            String canonical = classOfDescriptor(paramDesc.get(i));
            if (canonical == null) {
                return "array parameter type " + p + " (arrays are not shadow objects)";
            }
            if (!concreteClasses.contains(canonical)) {
                // A curated method may declare a generated INTERFACE parameter when its handler
                // deliberately does not read the payload (e.g. Level.addParticle's real body is
                // empty on the dedicated server): the Java call site still passes a live shadow
                // object through ShadowDispatch.refArg, so no foreign pointer can cross.  The
                // refusal below stays for every uncurated method and for every foreign type.
                if (curated && generatedInterfaces.contains(canonical)) {
                    continue;
                }
                return "reference parameter type " + p + " is not a concrete generated shadow class "
                        + "(only shadow objects with shadow storage can cross the reference ABI; "
                        + "generated interfaces and foreign types are refused; enum types must be "
                        + "registered with --enum-bridge)";
            }
        }
        if (!"void".equals(ret) && !isPrimitiveSourceType(ret)) {
            String canonical = descriptorReturnClass(desc);
            if (canonical == null) {
                return "array return type " + ret + " (arrays are not shadow objects)";
            }
            if (enumParam != null && isEnumBridged(canonical)) {
                return null; // enum return: carried as its ordinal, restored by a generated lookup
            }
            if (!concreteClasses.contains(canonical)) {
                return "reference return type " + ret + " is not a concrete generated shadow class "
                        + "(it has no shadow storage to allocate/wrap; enum return types must be "
                        + "registered with --enum-bridge)";
            }
        }
        return null;
    }

    /** true when {@code canonical} was registered as an enum bridge for this run. */
    private static boolean isEnumBridged(String canonical) {
        return canonical != null && ENUM_BRIDGED.contains(canonical);
    }

    /** Enum constant fields of a class in the server's declaration (== ordinal) order. */
    private static List<FieldMapping> enumConstantFields(ClassMapping c) {
        if (!c.enumConstantOrder.isEmpty()) {
            return new ArrayList<FieldMapping>(c.enumConstantOrder);
        }
        List<FieldMapping> out = new ArrayList<FieldMapping>();
        for (FieldMapping f : c.fields) {
            if (f.access < 0) {
                continue;
            }
            if ((f.access & ClassFileIndex.ACC_ENUM) != 0) {
                out.add(f);
            }
        }
        return out;
    }

    /** Parameter type descriptors of a JVM method descriptor ("(ILjava/lang/String;)V"). */
    private static List<String> descriptorParamTypes(String desc) {
        List<String> out = new ArrayList<String>();
        if (desc == null) {
            return out;
        }
        int i = desc.indexOf('(');
        if (i < 0) {
            return out;
        }
        i++;
        while (i < desc.length() && desc.charAt(i) != ')') {
            int start = i;
            while (i < desc.length() && desc.charAt(i) == '[') {
                i++;
            }
            if (i >= desc.length()) {
                break;
            }
            if (desc.charAt(i) == 'L') {
                int end = desc.indexOf(';', i);
                if (end < 0) {
                    break;
                }
                i = end + 1;
            } else {
                i++;
            }
            out.add(desc.substring(start, Math.min(i, desc.length())));
        }
        return out;
    }

    /** Canonical (slash) class name of a field/method type descriptor; null for primitives/arrays. */
    private static String classOfDescriptor(String typeDesc) {
        if (typeDesc == null || !typeDesc.startsWith("L") || !typeDesc.endsWith(";")) {
            return null;
        }
        return typeDesc.substring(1, typeDesc.length() - 1);
    }

    /** Return type descriptor of a JVM method descriptor ("()Lx/Y;" -> "Lx/Y;"). */
    private static String descriptorReturnType(String desc) {
        if (desc == null) {
            return null;
        }
        int close = desc.indexOf(')');
        return (close < 0 || close + 1 >= desc.length()) ? null : desc.substring(close + 1);
    }

    /** Canonical class name of a method descriptor's reference return type; null otherwise. */
    private static String descriptorReturnClass(String desc) {
        return classOfDescriptor(descriptorReturnType(desc));
    }

    /** true when {@code target} is {@code c} itself, an ancestor class or an implemented interface. */
    private static boolean isSameOrSuperType(MappingSet set, ClassMapping c, String target) {
        if (target == null) {
            return false;
        }
        Set<String> visited = new HashSet<String>();
        List<String> work = new ArrayList<String>();
        work.add(c.canonicalName);
        while (!work.isEmpty()) {
            String name = work.remove(work.size() - 1);
            if (!visited.add(name)) {
                continue;
            }
            if (name.equals(target)) {
                return true;
            }
            ClassMapping cur = set.byPrimaryName(name);
            if (cur == null) {
                continue;
            }
            if (cur.superName != null) {
                work.add(cur.superName);
            }
            for (String itf : cur.interfaces) {
                work.add(itf);
            }
        }
        return false;
    }

    /**
     * Compute the dispatch decision for every method of every selected class.  Only C-category
     * methods (and curated spec entries, which override A/B field stubs) participate; A/B keep
     * their 0-JNI Unsafe field path.
     */
    private static Map<String, MethodDispatch> planDispatch(MappingSet set,
            List<ClassMapping> generatedClasses, DispatchPlan plan, LayoutModel layout) {
        return planDispatch(set, generatedClasses, plan, layout, set.primaryNs);
    }

    /**
     * Namespace-specific variant: {@code sourceNs} is the namespace the tree is emitted in, so
     * every source name referenced by a generated method body (reference return wraps, enum
     * bridges, java_native rules) is the emitted namespace's name, never the primary one.
     * A single invocation may emit several namespaces (Tiny v2 merge, {@code --split}); each one
     * needs its own plan or the generated tree mixes namespaces and cannot compile itself.
     */
    private static Map<String, MethodDispatch> planDispatch(MappingSet set,
            List<ClassMapping> generatedClasses, DispatchPlan plan, LayoutModel layout, int sourceNs) {
        Map<String, MethodDispatch> out = new HashMap<String, MethodDispatch>();
        Set<String> seenCurated = new HashSet<String>();
        Map<String, String> sourceNameOf = new HashMap<String, String>();
        for (ClassMapping c : generatedClasses) {
            String src = set.classSourceName(c, sourceNs);
            if (src != null) {
                sourceNameOf.put(c.canonicalName, src);
            }
        }
        // Classes with concrete shadow storage: only those can be allocated/wrapped by a
        // reference return and read as a reference argument.  Generated interfaces have a layout
        // cell table but no instance storage inside implementing objects, so they are excluded.
        Set<String> concreteClasses = new HashSet<String>(layout.instance.keySet());
        // Generated interfaces have no instance storage; a curated handler may still accept one
        // as a reference argument when that handler deliberately ignores the payload.
        Set<String> generatedInterfaces = new HashSet<String>();
        for (ClassMapping c : generatedClasses) {
            if (c.isInterface()) {
                concreteClasses.remove(c.canonicalName);
                generatedInterfaces.add(c.canonicalName);
            }
            // A bridged enum is a real Java enum shell (no ShadowBase, no native allocation):
            // it is NOT a concrete shadow class.  Its constants cross the ABI as ordinals.
            if (isEnumBridged(c.canonicalName)) {
                concreteClasses.remove(c.canonicalName);
            }
        }
        for (ClassMapping c : generatedClasses) {
            boolean enumClass = isEnumBridged(c.canonicalName);
            for (MethodMapping m : c.methods) {
                if (m.synthetic || m.constName == null) {
                    continue;
                }
                String ret = set.methodReturnText(m, set.primaryNs);
                List<String> params = set.methodParamTexts(m, set.primaryNs);
                boolean varargs = set.methodVarargs(m);
                String category = classify(m, params, ret, varargs);
                String handler = plan.handlers.get(m.canonicalKey);
                String javaRule = plan.javaRules.get(m.canonicalKey);
                if (javaRule == null) {
                    // StringRepresentable enum shells: getSerializedName() returns the lowercase
                    // constant name (vanilla passes "none"/"beard_thin"/... to the enum ctor).
                    // The generated body would otherwise be a dispatch stub whose String return
                    // cannot cross the ABI (big-globe: TerrainAdjustment#getSerializedName).
                    javaRule = enumSerializedNameRule(c, m, params, ret, set, sourceNs);
                }
                boolean curated = handler != null;
                boolean javaNative = javaRule != null;
                if (!"C".equals(category) && !curated && !javaNative && !enumClass) {
                    continue; // A/B field path stays untouched (0-JNI)
                }
                seenCurated.add(m.canonicalKey);
                String desc = m.canonicalDesc;
                if (desc == null || !desc.startsWith("(")) {
                    desc = m.desc0 != null ? m.desc0 : "";
                }
                MethodDispatch info = new MethodDispatch();
                info.key = c.canonicalName + "#" + m.primaryName() + ":" + desc;
                info.sigHash = fnv32(desc);
                info.handlerSymbol = handler;
                info.paramTypes = params;
                info.arity = params.size();
                info.enumReceiver = enumClass && !m.isStatic;
                List<String> paramDesc = descriptorParamTypes(desc);
                boolean[] enumParam = new boolean[params.size()];
                boolean[] refParam = new boolean[params.size()];
                for (int i = 0; i < params.size(); i++) {
                    if (isPrimitiveSourceType(params.get(i))) {
                        continue;
                    }
                    String canonical = i < paramDesc.size() ? classOfDescriptor(paramDesc.get(i)) : null;
                    if (isEnumBridged(canonical)) {
                        enumParam[i] = true;
                    } else {
                        refParam[i] = true;
                    }
                }
                info.enumParam = enumParam;
                info.refParam = refParam;
                boolean refReturn = !"void".equals(ret) && !isPrimitiveSourceType(ret);
                String canonicalRet = refReturn ? descriptorReturnClass(desc) : null;
                boolean enumReturn = refReturn && isEnumBridged(canonicalRet);
                if (refReturn) {
                    if (enumReturn) {
                        info.enumReturnSourceType = sourceNameOf.get(canonicalRet);
                    } else {
                        info.refReturnSourceType =
                                canonicalRet == null ? null : sourceNameOf.get(canonicalRet);
                        // A C++ handler may implement a fluent setter that returns the receiver; the
                        // generated body then returns `this` instead of wrapping the same pointer twice.
                        info.selfReturnSafe = !m.isStatic && !c.isInterface()
                                && isSameOrSuperType(set, c, canonicalRet);
                    }
                }
                if (javaNative) {
                    // java_native: the body is ordinary Java, so no dispatch ABI shape applies.
                    // The rule is resolved here (source names are namespace specific); the table
                    // entry keeps an explicit category so diagnostics do not report it as absent.
                    info.javaNative = true;
                    info.handlerSymbol = JAVA_NATIVE_HANDLER;
                    info.javaBody = resolveJavaNativeBody(javaRule, sourceNameOf, set, sourceNs, m, c);
                    if (info.javaBody == null) {
                        info.javaBody = "throw new UnsupportedOperationException("
                                + javaStringLiteral("shadow: java_native rule could not be resolved for "
                                        + info.key)
                                + ");";
                    }
                    info.helper = dispatchHelper(ret);
                    info.dispatchable = true;
                    info.cannotReason = null;
                    out.put(m.constName, info);
                    continue;
                }
                String reason = dispatchCannotReason(ret, params, varargs, desc, concreteClasses,
                        enumParam, curated, generatedInterfaces);
                String helper = enumReturn ? "e" : (refReturn ? "ref" : dispatchHelper(ret));
                if (reason == null && helper == null) {
                    reason = "return type " + ret + " has no dispatch helper";
                }
                if (reason == null && refReturn && !enumReturn && info.refReturnSourceType == null) {
                    reason = "reference return type " + ret + " has no generated source name";
                }
                if (reason == null && enumReturn && info.enumReturnSourceType == null) {
                    reason = "enum return type " + ret + " has no generated source name";
                }
                info.cannotReason = reason;
                info.dispatchable = reason == null;
                info.helper = helper;
                out.put(m.constName, info);
            }
        }
        for (String key : plan.handlers.keySet()) {
            if (!seenCurated.contains(key)) {
                plan.unresolved.add(key);
            }
        }
        for (String key : plan.javaRules.keySet()) {
            if (!seenCurated.contains(key)) {
                plan.unresolved.add(key);
            }
        }
        return out;
    }

    /**
     * Synthetic {@code stmts:} rule for StringRepresentable enum shells: {@code
     * getSerializedName()} returns the lowercase Mojang constant name (NONE -> "none").  Only
     * emitted for generated Java enum shells (enumConstantOrder known, class not bridged into an
     * ordinal shell) so the real enum identity and constant names are preserved.
     */
    private static String enumSerializedNameRule(ClassMapping c, MethodMapping m,
            List<String> params, String ret, MappingSet set, int ns) {
        if (c == null || !c.isEnum() || c.isInterface() || m.isStatic) {
            return null;
        }
        if (params == null || !params.isEmpty() || !"java.lang.String".equals(ret)) {
            return null;
        }
        if (!"getSerializedName".equals(m.primaryName()) || c.enumConstantOrder.isEmpty()) {
            return null;
        }
        StringBuilder body = new StringBuilder();
        // Dynamically appended enum constants (Fabric-ASM enum extensions) carry their serialized
        // name in the ctor-populated id/name field; real vanilla enums return that field too.
        final String nameField = enumNameFieldSource(c, set, ns);
        if (nameField != null) {
            body.append("if (this.").append(nameField).append(" != null) return this.")
                    .append(nameField).append("; ");
        }
        for (FieldMapping f : c.enumConstantOrder) {
            String named = f.primaryName();
            String src = f.name(ns);
            if (named == null || src == null || !isValidIdent(src)) {
                return null;
            }
            String serialized = named.toLowerCase(java.util.Locale.ROOT);
            body.append("if (this == ").append(sanitizeIdent(src)).append(") return ")
                    .append(javaStringLiteral(serialized)).append("; ");
        }
        body.append("return \"\";");
        return "stmts:" + body;
    }

    /** Source field name of an enum shell's String id/name field ({@code id}/{@code name}/{@code serializedName}), or null. */
    private static String enumNameFieldSource(ClassMapping c, MappingSet set, int ns) {
        if (c == null) {
            return null;
        }
        for (FieldMapping f : c.fields) {
            if (f.isStatic || (f.access >= 0 && (f.access & ClassFileIndex.ACC_ENUM) != 0)) {
                continue;
            }
            final String type = set.fieldTypeText(f, ns);
            final String primary = f.primaryName();
            if ("java.lang.String".equals(type)
                    && ("id".equals(primary) || "name".equals(primary) || "serializedName".equals(primary))) {
                final String src = f.name(ns);
                if (src != null && isValidIdent(src)) {
                    return sanitizeIdent(src);
                }
            }
        }
        return null;
    }

    private static boolean isSafeEnumParamType(String type) {
        return "java.lang.String".equals(type) || "int".equals(type) || "long".equals(type)
                || "float".equals(type) || "double".equals(type) || "boolean".equals(type)
                || "byte".equals(type) || "short".equals(type) || "char".equals(type);
    }

    private static String enumDefaultLiteral(String type) {
        return switch (type) {
            case "java.lang.String" -> "\"\"";
            case "int" -> "0";
            case "long" -> "0L";
            case "float" -> "0.0F";
            case "double" -> "0.0D";
            case "boolean" -> "false";
            case "byte" -> "(byte) 0";
            case "short" -> "(short) 0";
            case "char" -> "(char) 0";
            default -> "null";
        };
    }

    /** Constructor/constant-argument plan for a real enum shell (single safe constructor). */
    private static final class EnumShellPlan {
        final List<String> paramTypes;
        final String assignField;
        final int nameParam;

        EnumShellPlan(List<String> paramTypes, String assignField, int nameParam) {
            this.paramTypes = paramTypes;
            this.assignField = assignField;
            this.nameParam = nameParam;
        }

        String argumentsFor(String namedConstant) {
            if (paramTypes.isEmpty()) {
                return "";
            }
            final StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < paramTypes.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                if (i == nameParam) {
                    final String serialized = namedConstant == null ? ""
                            : namedConstant.toLowerCase(java.util.Locale.ROOT);
                    sb.append(javaStringLiteral(serialized));
                } else {
                    sb.append(enumDefaultLiteral(paramTypes.get(i)));
                }
            }
            return sb.append(')').toString();
        }

        String constructorSource(String simpleName) {
            final StringBuilder sb = new StringBuilder("private ").append(simpleName).append('(');
            for (int i = 0; i < paramTypes.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(paramTypes.get(i)).append(" a").append(i);
            }
            sb.append(") {");
            if (assignField != null && nameParam >= 0) {
                sb.append(" this.").append(assignField).append(" = a").append(nameParam).append(';');
            }
            return sb.append(" }").toString();
        }
    }

    private static EnumShellPlan enumShellCtorPlan(ClassMapping c, MappingSet set, int ns) {
        final List<String> all = ENUM_CTORS.get(c.canonicalName);
        final List<String> descs = new ArrayList<String>();
        if (all != null) {
            for (String d : all) {
                // Only the real enum constructors carry the javac-synthesized
                // (String name, int ordinal) prefix; enum shells may also carry a synthetic
                // no-arg / helper constructor in the class file, which is ignored here.
                if (d != null && d.startsWith("(Ljava/lang/String;I")) {
                    descs.add(d);
                }
            }
        }
        if (descs.size() != 1) {
            return null;
        }
        final String desc = descs.get(0);
        final String[] parts = MappingSet.splitMethodDesc(set.remapDesc(desc, 0, ns));
        // parts[0] is the return type; parts[1] = synthetic name, parts[2] = synthetic ordinal.
        if (parts.length < 3) {
            return null;
        }
        final List<String> jparams = new ArrayList<String>();
        for (int i = 3; i < parts.length; i++) {
            final String type = MappingSet.descToSource(parts[i]);
            if (type == null || !isSafeEnumParamType(type)) {
                return null;
            }
            jparams.add(type);
        }
        final String assignField = enumNameFieldSource(c, set, ns);
        int nameParam = -1;
        if (assignField != null) {
            int stringParams = 0;
            int index = -1;
            for (int i = 0; i < jparams.size(); i++) {
                if ("java.lang.String".equals(jparams.get(i))) {
                    stringParams++;
                    index = i;
                }
            }
            if (stringParams == 1) {
                nameParam = index;
            }
        }
        return new EnumShellPlan(jparams, assignField, nameParam);
    }

    /**
     * Resolve a {@code java_native} spec rule into the Java statements that become the method
     * body.  Source names of the generated tree are used, so the body compiles in every emitted
     * namespace.
     *
     * <ul>
     *   <li>{@code expr:&lt;expression&gt;} — {@code return <expression>;} (e.g. the 0-JNI
     *       {@code Mth.sin/cos/atan2} bodies: {@code expr:(float) java.lang.Math.sin(arg0)});</li>
     *   <li>{@code stmts:&lt;statements&gt;} — verbatim replication of a trivial real body
     *       (builder field stores, receiver return, empty hook);</li>
     *   <li>{@code singleton:&lt;class&gt;} — return the process-wide single host-world instance
     *       of {@code <class>} (the real {@code Entity.level()} returns its stored level field;
     *       the shadow layer has exactly one host world, so every entity sees the same instance).
     *       The referenced class gets a generated {@code shadowSingleton()} accessor.</li>
     * </ul>
     */
    private static String resolveJavaNativeBody(String rule, Map<String, String> sourceNameOf,
            MappingSet set, int ns, MethodMapping m, ClassMapping c) {
        int colon = rule.indexOf(':');
        String kind = rule.substring(0, colon);
        String rest = rule.substring(colon + 1).trim();
        if ("expr".equals(kind)) {
            // Bare getter call (`expr:getX()`) names the generated field accessor of this
            // shadow class in the *rule's* (named/primary) namespace.  Re-resolve it against
            // the emitted namespace: mapped methods are renamed (`method_*`) and field
            // accessors follow the target field name (`getField_*`), so the primary name would
            // not exist in the emitted tree.  Non-call expressions (`this`) stay verbatim.
            java.util.regex.Matcher gm = java.util.regex.Pattern
                    .compile("^([A-Za-z_$][A-Za-z0-9_$]*)\\(\\)$").matcher(rest);
            if (gm.matches()) {
                String target = resolveSelfCall(set, ns, c, m, gm.group(1), 0);
                if (target == null) {
                    return null;
                }
                return "return " + target + "();";
            }
            String rewritten = rewriteSelfCalls(set, ns, c, m, rest);
            return rewritten == null ? null : "return " + rewritten + ";";
        }
        if ("stmts".equals(kind) || "algo".equals(kind)) {
            // `algo:` is the same generated-body shape as `stmts:`; the prefix marks a
            // hand-verified algorithm replica (e.g. the real Mth.sin table lookup) whose parity
            // against the real server class is asserted by test/dispatch/mth-expected.tsv.
            // Both forms may call this class's field accessors / methods by their *primary*
            // names (e.g. `stmts:setDisplay(...)`); rewrite those calls into the emitted
            // namespace, dropping the rule (null) if a call cannot be resolved so the method
            // keeps its honest dispatch/UOE body instead of a body that cannot compile.
            return rewriteSelfCalls(set, ns, c, m, rest);
        }
        if ("singleton".equals(kind)) {
            String target = normalizeClassArg(rest);
            String source = sourceNameOf.get(target);
            if (source == null) {
                return null;
            }
            SINGLETON_TARGETS.add(target);
            return "return " + source + ".shadowSingleton();";
        }
        return null;
    }

    private static final Set<String> JAVA_CALL_KEYWORDS = new HashSet<String>(java.util.Arrays.asList(
            "if", "for", "while", "switch", "catch", "synchronized", "return", "new", "throw",
            "try", "do", "else", "super", "this", "assert", "instanceof"));

    /**
     * Rewrite calls in a copied {@code java_native} body that target <em>this</em> class
     * (bare {@code setX(...)} / {@code getX()}) into the emitted namespace.  Calls through a
     * receiver ({@code java.lang.Math.sin(...)}, {@code Optional.of(...)}) and keywords are
     * left untouched.  Returns null when a bare call cannot be resolved (the rule is skipped).
     */
    private static String rewriteSelfCalls(MappingSet set, int ns, ClassMapping c,
            MethodMapping self, String body) {
        StringBuilder out = new StringBuilder(body.length() + 16);
        int i = 0;
        int n = body.length();
        while (i < n) {
            char ch = body.charAt(i);
            if (ch == '"' || ch == '\'') {
                int j = i + 1;
                while (j < n) {
                    if (body.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (body.charAt(j) == ch) {
                        j++;
                        break;
                    }
                    j++;
                }
                out.append(body, i, Math.min(j, n));
                i = j;
                continue;
            }
            if (Character.isJavaIdentifierStart(ch)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(body.charAt(j))) {
                    j++;
                }
                String ident = body.substring(i, j);
                // previous non-space character: a receiver dot / method ref means "not self"
                int p = out.length() - 1;
                while (p >= 0 && Character.isWhitespace(out.charAt(p))) {
                    p--;
                }
                char prev = p >= 0 ? out.charAt(p) : '\0';
                boolean receiverCall = prev == '.' || prev == ':';
                int k = j;
                while (k < n && Character.isWhitespace(body.charAt(k))) {
                    k++;
                }
                boolean isCall = k < n && body.charAt(k) == '(' && !receiverCall
                        && !JAVA_CALL_KEYWORDS.contains(ident);
                if (isCall) {
                    // previous word being `new` (e.g. `new Foo(...)`) is a constructor, not self
                    int w = p;
                    while (w >= 0 && Character.isJavaIdentifierPart(out.charAt(w))) {
                        w--;
                    }
                    String prevWord = out.substring(w + 1, p + 1);
                    if ("new".equals(prevWord)) {
                        isCall = false;
                    }
                }
                if (!isCall) {
                    out.append(ident);
                    i = j;
                    continue;
                }
                int arity = countArgs(body, k);
                String target = resolveSelfCall(set, ns, c, self, ident, arity);
                if (target == null) {
                    return null;
                }
                out.append(target);
                i = j;
                continue;
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    /** Count top-level comma separated arguments of the call whose '(' is at {@code open}. */
    private static int countArgs(String body, int open) {
        int depth = 0;
        int args = 0;
        boolean any = false;
        for (int i = open; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '"' || ch == '\'') {
                int j = i + 1;
                while (j < body.length()) {
                    if (body.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (body.charAt(j) == ch) {
                        break;
                    }
                    j++;
                }
                any = true;
                i = j;
                continue;
            }
            if (ch == '(') {
                depth++;
                if (depth == 1) {
                    // nothing yet
                } else {
                    any = true;
                }
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return any ? args + 1 : 0;
                }
            } else if (ch == ',' && depth == 1) {
                args++;
                any = true;
            } else if (!Character.isWhitespace(ch) && depth >= 1) {
                any = true;
            }
        }
        return -1;
    }

    /**
     * Resolve a primary-namespace self call ({@code getX()} / {@code setX(...)}) on class
     * {@code c} to the emitted-namespace name.  Field accessors win: the curated
     * {@code java_native} field-store/field-read rules were derived from real bytecode that
     * reads/writes a field, and in the emitted namespace the accessor is named after the
     * <em>emitted</em> field name (e.g. {@code setDisplay} -> {@code setField_12345}) while
     * the mapped method has its own intermediary name.  Methods are the fallback (excluding
     * the method being generated, which would otherwise recurse into itself).
     */
    private static String resolveSelfCall(MappingSet set, int ns, ClassMapping c,
            MethodMapping self, String primaryName, int arity) {
        String accessor = resolveFieldAccessor(set, ns, c, primaryName);
        if (accessor != null) {
            return accessor;
        }
        Set<String> methods = new LinkedHashSet<String>();
        collectTargetMethods(set, ns, c, primaryName, arity, self, methods, new HashSet<String>());
        if (methods.size() == 1) {
            return methods.iterator().next();
        }
        return null;
    }

    private static String accessorName(String prefix, FieldMapping f, int ns) {
        String fn = f.name(ns);
        if (fn == null || fn.isEmpty()) {
            return null;
        }
        return prefix + capitalize(sanitizeIdent(fn));
    }

    private static String resolveFieldAccessor(MappingSet set, int ns, ClassMapping c,
            String primaryAccessor) {
        String prefix;
        if (primaryAccessor.startsWith("get") && primaryAccessor.length() > 3) {
            prefix = "get";
        } else if (primaryAccessor.startsWith("set") && primaryAccessor.length() > 3) {
            prefix = "set";
        } else {
            return null;
        }
        Set<String> names = new LinkedHashSet<String>();
        collectFieldAccessors(set, ns, c, prefix, primaryAccessor, names, new HashSet<String>());
        return names.size() == 1 ? names.iterator().next() : null;
    }

    private static void collectFieldAccessors(MappingSet set, int ns, ClassMapping c,
            String prefix, String primaryAccessor, Set<String> out, Set<String> visited) {
        if (c == null || !visited.add(c.canonicalName)) {
            return;
        }
        for (FieldMapping f : c.fields) {
            if (primaryAccessor.equals(accessorName(prefix, f, set.primaryNs))) {
                String target = accessorName(prefix, f, ns);
                if (target != null) {
                    out.add(target);
                }
            }
        }
        if (c.superName != null) {
            collectFieldAccessors(set, ns, set.byPrimaryName(c.superName), prefix, primaryAccessor,
                    out, visited);
        }
        for (String im : c.interfaces) {
            collectFieldAccessors(set, ns, set.byPrimaryName(im), prefix, primaryAccessor, out, visited);
        }
    }

    private static void collectTargetMethods(MappingSet set, int ns, ClassMapping c,
            String primaryName, int arity, MethodMapping self, Set<String> out, Set<String> visited) {
        if (c == null || !visited.add(c.canonicalName)) {
            return;
        }
        for (MethodMapping mm : c.methods) {
            if (mm == self || mm.synthetic) {
                continue;
            }
            if (!primaryName.equals(mm.primaryName()) || paramCount(set, mm) != arity) {
                continue;
            }
            String target = mm.name(ns);
            if (target != null && isValidIdent(target)) {
                out.add(sanitizeIdent(target));
            }
        }
        if (c.superName != null) {
            collectTargetMethods(set, ns, set.byPrimaryName(c.superName), primaryName, arity, self,
                    out, visited);
        }
        for (String im : c.interfaces) {
            collectTargetMethods(set, ns, set.byPrimaryName(im), primaryName, arity, self, out,
                    visited);
        }
    }

    /** Java entry-point suffix for a dispatch: helper + arity (+ enum receiver marker). */
    private static String dispatchEntryName(MethodDispatch info) {
        StringBuilder sb = new StringBuilder(8);
        sb.append(info.helper).append('_');
        if (info.enumReceiver) {
            sb.append('e');
        }
        sb.append(info.arity);
        return sb.toString();
    }

    /**
     * Formatting helper for the generated Java bodies: the receiver + one argument expression per
     * declared parameter (0..8).  The receiver is `this` for a shadow object, null for a static
     * method and `this.ordinal()` for a bridged enum constant (carried as an int ordinal).
     */
    private static String dispatchCallArgs(MethodDispatch info, boolean isStatic) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(javaIntLiteral(info.sigHash)).append(", ");
        if (isStatic) {
            sb.append("null");
        } else if (info.enumReceiver) {
            sb.append("this.ordinal()");
        } else {
            sb.append("this");
        }
        for (int i = 0; i < info.arity; i++) {
            sb.append(", ");
            if (info.enumParam[i]) {
                // Bridged enum constant: the ordinal crosses as a long; null/non-enum is refused
                // on the Java side with the exact missing piece (never smuggled as a fake pointer).
                sb.append(SHADOW_PKG).append(".ShadowDispatch.enumArg(arg").append(i).append(", ")
                        .append(javaStringLiteral(info.key)).append(')');
            } else if (info.refParam[i]) {
                // Reference argument: a shadow object's C++ pointer crosses as a raw long.
                // Anything else (String, arrays, foreign objects) is refused at runtime with
                // an explicit message instead of being smuggled through a fake pointer.
                sb.append(SHADOW_PKG).append(".ShadowDispatch.refArg(arg").append(i).append(", ")
                        .append(javaStringLiteral(info.key)).append(')');
            } else {
                sb.append(dispatchArgExpr(info.paramTypes.get(i), "arg" + i));
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ C++ dispatch table

    private static final class DispatchTableEntry {
        final int id;
        final int sigHash;
        final String cls;
        final String name;
        final String desc;
        final String handler;
        /**
         * Return descriptor character the dispatcher validates against the Java call site:
         * the descriptor's own character, except enum-bridged returns which are 'E' (the
         * native handler writes the ordinal, Java restores the constant).
         */
        final char retKind;

        DispatchTableEntry(int id, int sigHash, String cls, String name, String desc, String handler,
                char retKind) {
            this.id = id;
            this.sigHash = sigHash;
            this.cls = cls;
            this.name = name;
            this.desc = desc;
            this.handler = handler;
            this.retKind = retKind;
        }
    }

    private static List<DispatchTableEntry> collectDispatchEntries(MappingSet set,
            List<ClassMapping> generatedClasses, Map<String, MethodDispatch> plan) {
        List<DispatchTableEntry> entries = new ArrayList<DispatchTableEntry>();
        for (ClassMapping c : generatedClasses) {
            for (MethodMapping m : c.methods) {
                if (m.synthetic || m.constName == null) {
                    continue;
                }
                MethodDispatch info = plan.get(m.constName);
                if (info == null) {
                    continue;
                }
                String desc = m.canonicalDesc != null ? m.canonicalDesc : "";
                char retKind = info.enumReturnSourceType != null
                        ? 'E' : descriptorReturnKind(desc);
                entries.add(new DispatchTableEntry(m.id, info.sigHash, c.canonicalName,
                        m.primaryName(), desc, info.handlerSymbol, retKind));
            }
        }
        Collections.sort(entries, new Comparator<DispatchTableEntry>() {
            public int compare(DispatchTableEntry a, DispatchTableEntry b) {
                return Integer.compare(a.id, b.id);
            }
        });
        return entries;
    }

    /** 64-bit fingerprint over every id constant; Java and C++ compare it to detect drift. */
    private static long mappingFingerprint(List<Object[]> constants) {
        long h = 0xcbf29ce484222325L;
        for (Object[] e : constants) {
            String name = (String) e[0];
            int id = (Integer) e[1];
            for (int i = 0; i < name.length(); i++) {
                h ^= name.charAt(i);
                h *= 0x100000001b3L;
            }
            h ^= (id & 0xffffffffL);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static String cppString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20 || ch > 0x7e) {
                        sb.append(String.format("\\x%02X", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Java string literal (escapes backslash, quote and control characters). */
    private static String javaStringLiteral(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20 || ch > 0x7e) {
                        sb.append(String.format("\\u%04X", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Hash-index bit count: ~2 buckets per entry, clamped so the jump table stays cacheable. */
    private static int dispatchBucketBits(int count) {
        int bits = 4;
        while ((1L << bits) < (long) count * 2L) {
            bits++;
        }
        while (bits > 14) {
            bits--;
        }
        return bits;
    }

    /** Fibonacci hash over a uint32 methodId; the high bits are used (well mixed). */
    private static int dispatchBucket(int id, int bits) {
        long mixed = ((id & 0xffffffffL) * 0x9E3779B1L) & 0xffffffffL;
        return (int) (mixed >>> (32 - bits));
    }

    /** C++ char literal for one dispatch return descriptor character. */
    private static String cppCharLiteral(char ch) {
        if (ch == (char) 92) {
            return "'" + (char) 92 + (char) 92 + "'";
        }
        if (ch == '\'') {
            return "'" + (char) 92 + "'" + "'";
        }
        if (ch == (char) 10) {
            return "'" + (char) 92 + "n'";
        }
        if (ch == (char) 9) {
            return "'" + (char) 92 + "t'";
        }
        if (ch < 0x20 || ch > 0x7e) {
            return String.format("static_cast<char>(0x%02X)", (int) ch);
        }
        return "'" + ch + "'";
    }

    /** Return descriptor character of a JVM method descriptor ("()J" -> 'J', "(I)V" -> 'V'). */
    private static char descriptorReturnKind(String desc) {
        if (desc == null || desc.isEmpty()) {
            return (char) 0;
        }
        int close = desc.lastIndexOf(')');
        if (close < 0 || close + 1 >= desc.length()) {
            return (char) 0;
        }
        return desc.charAt(close + 1);
    }

    /**
     * Write the dispatch plan as TSV: one row per dispatch-table entry with the generated body
     * category, the carryability verdict and the handler.  This is survey/evidence output (the
     * expansion pipeline reads it to rank candidates); the generator never reads it back.
     */
    private static void writeDispatchReport(Path file, List<ClassMapping> generatedClasses,
            Map<String, MethodDispatch> plan) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder sb = new StringBuilder(1 << 20);
        sb.append("# gen-nms dispatch plan — generated by gen_nms.ShadowGenerator, DO NOT EDIT.\n");
        sb.append("# columns: methodId, class, name, desc, kind(cpp|java_native|unimplemented|refused),")
                .append(" arity, dispatchable, handler, cannotReason\n");
        List<String> rows = new ArrayList<String>();
        for (ClassMapping c : generatedClasses) {
            for (MethodMapping m : c.methods) {
                if (m.synthetic || m.constName == null) {
                    continue;
                }
                MethodDispatch info = plan.get(m.constName);
                if (info == null) {
                    continue;
                }
                String kind;
                if (info.javaNative) {
                    kind = "java_native";
                } else if (!info.dispatchable) {
                    kind = "refused";
                } else if (info.handlerSymbol != null) {
                    kind = "cpp";
                } else {
                    kind = "unimplemented";
                }
                rows.add(String.format("%08X", m.id) + "\t" + c.canonicalName + "\t"
                        + m.primaryName() + "\t" + info.key.substring(info.key.indexOf(':') + 1)
                        + "\t" + kind + "\t" + info.arity + "\t"
                        + (info.dispatchable ? "1" : "0") + "\t"
                        + (info.handlerSymbol == null ? "-" : info.handlerSymbol) + "\t"
                        + (info.cannotReason == null ? "-"
                                : info.cannotReason.replace('\t', ' ').replace('\n', ' ')));
            }
        }
        Collections.sort(rows);
        for (String row : rows) {
            sb.append(row).append('\n');
        }
        Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void writeDispatchTable(Path dir, List<DispatchTableEntry> entries,
            long fingerprint, String treeLabel, long layoutFingerprint) throws IOException {
        Files.createDirectories(dir);
        StringBuilder h = new StringBuilder(1024 * 256);
        h.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        h.append("//\n");
        h.append("// C++ dispatch table for the C-category shadow methods (M-A shadow layer).\n");
        h.append("//\n");
        h.append("// * methodId  = compile-time FNV id from gen_nms.shadow.ShadowIds* (one per method,\n");
        h.append("//               namespace independent);\n");
        h.append("// * fn != nullptr -> a curated C++ handler implements the method;\n");
        h.append("// * fn == nullptr -> deliberately unimplemented: the native dispatcher throws\n");
        h.append("//   UnsupportedOperationException naming class#member + descriptor + what is missing;\n");
        int bucketBits = dispatchBucketBits(entries.size());
        int bucketCount = 1 << bucketBits;
        java.util.Map<Integer, java.util.List<Integer>> bucketOrderMap =
                new java.util.HashMap<Integer, java.util.List<Integer>>();
        for (int i = 0; i < entries.size(); i++) {
            int bucket = dispatchBucket(entries.get(i).id, bucketBits);
            java.util.List<Integer> list = bucketOrderMap.get(bucket);
            if (list == null) {
                list = new java.util.ArrayList<Integer>();
                bucketOrderMap.put(bucket, list);
            }
            list.add(i);
        }
        int maxBucket = 0;
        for (java.util.List<Integer> list : bucketOrderMap.values()) {
            if (list.size() > maxBucket) {
                maxBucket = list.size();
            }
        }
        h.append("// * the table is sorted by methodId; mc_shadow_dispatch_find() (the exported\n");
        h.append("//   hot-path entry point) is a generated DENSE switch over a Fibonacci hash\n");
        h.append("//   bucket index.  A dense switch range compiles to a jump table even at /Od,\n");
        h.append("//   while the previous 2281-case sparse switch became a ~20-branch compare tree\n");
        h.append("//   there.  Each bucket body resolves its 1-2 candidates with immediate compares,\n");
        h.append("//   so a lookup is one call + one jump-table jump + one compare (no data loads,\n");
        h.append("//   no probe loop, and an unknown methodId still returns -1).\n");
        h.append("// * mc_shadow_table_ret[i] is entry i's return descriptor character, so the\n");
        h.append("//   dispatcher validates the call site's return kind without rescanning the\n");
        h.append("//   descriptor string on the hot path.\n");
        h.append("//\n");
        h.append("// shadow tree: ").append(treeLabel).append('\n');
        h.append("// entries: ").append(entries.size()).append('\n');
        h.append("// fingerprint: 0x").append(String.format("%016X", fingerprint)).append('\n');
        h.append("// layout-fingerprint: 0x").append(String.format("%016X", layoutFingerprint))
                .append(" (changing the layout also rewrites this header, so an incremental native\n");
        h.append("//   build recompiles the bridge instead of keeping a stale layout table)\n");
        h.append("#ifndef MC_SHADOW_DISPATCH_TABLE_GEN_H\n");
        h.append("#define MC_SHADOW_DISPATCH_TABLE_GEN_H\n\n");
        h.append("#include <cstdint>\n");
        h.append("// Slot/class layout of every generated shadow class (reference arguments/returns and\n");
        h.append("// 'allocate a returned shadow object' both need it).  Generated next to this file.\n");
        h.append("#include \"shadow_layout.h\"\n\n");
        h.append("// Layout fingerprint, mirrored here so a layout-only change still changes this header\n");
        h.append("// (incremental native builds track this header, not the layout header on first use).\n");
        h.append("static constexpr unsigned long long MC_SHADOW_TABLE_LAYOUT_FINGERPRINT = 0x")
                .append(String.format("%016X", layoutFingerprint)).append("ULL;\n\n");
        h.append("struct mc_shadow_call;\n");
        h.append("typedef int (*mc_shadow_fn)(mc_shadow_call* call);\n\n");
        h.append("struct mc_shadow_method_entry {\n");
        h.append("    std::uint32_t id;\n");
        h.append("    std::uint32_t sig_hash;\n");
        h.append("    const char* cls;\n");
        h.append("    const char* name;\n");
        h.append("    const char* desc;\n");
        h.append("    mc_shadow_fn fn;  // nullptr = explicitly unimplemented (throws with details)\n");
        h.append("};\n\n");
        h.append("static constexpr unsigned long long MC_SHADOW_TABLE_FINGERPRINT = 0x")
                .append(String.format("%016X", fingerprint)).append("ULL;\n");
        h.append("static constexpr unsigned MC_SHADOW_TABLE_COUNT = ").append(entries.size()).append("u;\n\n");
        // curated handler declarations (implemented in native/src/bridge/shadowdispatch.cpp)
        Set<String> declared = new HashSet<String>();
        for (DispatchTableEntry e : entries) {
            if (e.handler != null && declared.add(e.handler)) {
                h.append("int ").append(e.handler).append("(mc_shadow_call* call);\n");
            }
        }
        if (!declared.isEmpty()) {
            h.append('\n');
        }
        h.append("inline const mc_shadow_method_entry mc_shadow_dispatch_table[MC_SHADOW_TABLE_COUNT] = {\n");
        for (DispatchTableEntry e : entries) {
            h.append("    { 0x").append(String.format("%08X", e.id)).append("u, 0x")
                    .append(String.format("%08X", e.sigHash)).append("u, ")
                    .append(cppString(e.cls)).append(", ")
                    .append(cppString(e.name)).append(", ")
                    .append(cppString(e.desc)).append(", ")
                    .append(e.handler == null ? "nullptr" : e.handler).append(" },\n");
        }
        h.append("};\n\n");
        h.append("// Return descriptor character per table entry (the character after ')' in the\n");
        h.append("// canonical descriptor); 'E' marks an enum-bridged return carried as an ordinal.\n");
        h.append("// The dispatcher checks it against the Java call site kind.\n");
        h.append("inline const char mc_shadow_table_ret[MC_SHADOW_TABLE_COUNT] = {\n");
        for (int i = 0; i < entries.size(); i++) {
            char ret = entries.get(i).retKind;
            h.append("    ").append(cppCharLiteral(ret)).append(",  // ")
                    .append(String.format("%08X", entries.get(i).id)).append("\n");
        }
        h.append("};\n\n");
        h.append("// ---- implementation category per table entry --------------------------------\n");
        h.append("// 0 = explicitly unimplemented (fn == nullptr, the dispatcher throws a loud UOE),\n");
        h.append("// 1 = curated C++ handler (fn != nullptr),\n");
        h.append("// 2 = java_native: implemented in the generated Java body (0 JNI; the table entry\n");
        h.append("//     points at the java_native sentinel so diagnostics never report it as absent).\n");
        int cppCount = 0;
        int javaCount = 0;
        h.append("inline const unsigned char mc_shadow_table_kind[MC_SHADOW_TABLE_COUNT] = {\n");
        for (int i = 0; i < entries.size(); i++) {
            String handler = entries.get(i).handler;
            int kind = handler == null ? 0 : (JAVA_NATIVE_HANDLER.equals(handler) ? 2 : 1);
            if (kind == 1) {
                cppCount++;
            } else if (kind == 2) {
                javaCount++;
            }
            h.append("    ").append(kind).append(",  // ")
                    .append(String.format("%08X", entries.get(i).id)).append('\n');
        }
        h.append("};\n\n");
        // Preprocessor macros (not constexpr names): the production bridge can then keep a
        // #ifndef fallback and stay buildable before this generated header is regenerated.
        h.append("#define MC_SHADOW_CPP_HANDLER_COUNT ").append(cppCount).append("u\n");
        h.append("#define MC_SHADOW_JAVA_NATIVE_COUNT ").append(javaCount).append("u\n\n");
        h.append("// ---- generated methodId dispatch index -----------------------------------\n");
        h.append("// Dense Fibonacci-hash bucket switch; bucket bodies resolve their candidates with\n");
        h.append("// immediate compares and return the table index (-1 = unknown methodId).\n");
        h.append("// ").append(bucketCount).append(" buckets for ").append(entries.size())
                .append(" entries, max bucket ").append(maxBucket).append("\n");
        h.append("// This IS the exported C API entry point: a lookup is one call, not two frames.\n");
        h.append("extern \"C\" inline int mc_shadow_dispatch_find(std::uint32_t method_id) {\n");
        h.append("    switch (static_cast<unsigned>((method_id * 0x9E3779B1u) >> ")
                .append(32 - bucketBits).append("u)) {\n");
        // Group empty buckets into shared "return -1" case labels (16 per line keeps the header
        // readable and the generated jump-table entries compact).
        java.util.List<Integer> emptyBuckets = new java.util.ArrayList<Integer>();
        for (int b = 0; b < bucketCount; b++) {
            if (!bucketOrderMap.containsKey(b)) {
                emptyBuckets.add(b);
            }
        }
        for (int i = 0; i < emptyBuckets.size(); i += 16) {
            h.append("        ");
            for (int j = i; j < i + 16 && j < emptyBuckets.size(); j++) {
                h.append("case ").append(emptyBuckets.get(j)).append("u: ");
            }
            h.append("return -1;\n");
        }
        for (int b = 0; b < bucketCount; b++) {
            java.util.List<Integer> list = bucketOrderMap.get(b);
            if (list == null) {
                continue;
            }
            h.append("        case ").append(b).append("u: ");
            for (int k = 0; k < list.size(); k++) {
                int index = list.get(k);
                h.append("if (method_id == 0x").append(String.format("%08X", entries.get(index).id))
                        .append("u) return ").append(index).append("; ");
            }
            h.append("return -1;\n");
        }
        h.append("        default: return -1;\n");
        h.append("    }\n");
        h.append("}\n\n");
        h.append("#endif  // MC_SHADOW_DISPATCH_TABLE_GEN_H\n");
        Files.write(dir.resolve("shadow_dispatch_table.h"), h.toString().getBytes(StandardCharsets.UTF_8));

        StringBuilder c = new StringBuilder(2048);
        c.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        c.append("//\n");
        c.append("// Standalone translation unit for the generated dispatch table.  The production bridge\n");
        c.append("// (native/src/bridge/shadowdispatch.cpp) includes shadow_dispatch_table.h directly so\n");
        c.append("// native/CMakeLists.txt stays frozen; this .cpp exists so the table can also be built\n");
        c.append("// and warning-checked as a standalone object (tests / external harnesses).\n");
        c.append("#include \"shadow_dispatch_table.h\"\n\n");
        c.append("extern \"C\" unsigned mc_shadow_generated_table_count(void) {\n");
        c.append("    return MC_SHADOW_TABLE_COUNT;\n");
        c.append("}\n");
        Files.write(dir.resolve("shadow_dispatch_table.cpp"), c.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ C++ shadow layout header

    /** One deterministic row of the C++ shadow layout: class, storage, member, offset, width, ref. */
    private static final class LayoutRow {
        final String cls;
        final String storage;
        final String member;
        final int offset;
        final int width;
        final boolean isRef;

        LayoutRow(String cls, String storage, String member, int offset, int width, boolean isRef) {
            this.cls = cls;
            this.storage = storage;
            this.member = member;
            this.offset = offset;
            this.width = width;
            this.isRef = isRef;
        }
    }

    /**
     * Slot/class layout of every generated shadow class, sorted deterministically.
     *
     * <p>The C++ side needs it for the reference ABI: a reference argument is a shadow object's
     * pointer, so a curated handler reads the argument's slots (e.g. BlockPos x/y/z) by class +
     * member name; a reference return allocates {@code instance_bytes} of the declared class and
     * fills its slots.  Class names are the canonical (primary namespace) names, i.e. exactly the
     * names that appear in the dispatch descriptors.</p>
     */
    private static List<LayoutRow> layoutRows(LayoutModel layout) {
        List<LayoutRow> rows = new ArrayList<LayoutRow>();
        for (Map.Entry<String, ClassLayout> e : layout.instance.entrySet()) {
            for (Cell cell : e.getValue().cells.values()) {
                if (cell.offset < 0) {
                    continue;
                }
                rows.add(new LayoutRow(e.getKey(), "instance", naturalMember(cell), cell.offset,
                        cell.width, cell.isRef));
            }
        }
        for (Cell cell : layout.staticCells.values()) {
            if (cell.offset < 0) {
                continue;
            }
            rows.add(new LayoutRow(cell.ownerCanonical, "static", naturalMember(cell), cell.offset,
                    cell.width, cell.isRef));
        }
        rows.sort(new Comparator<LayoutRow>() {
            public int compare(LayoutRow a, LayoutRow b) {
                int c = a.cls.compareTo(b.cls);
                if (c != 0) {
                    return c;
                }
                c = a.storage.compareTo(b.storage);
                if (c != 0) {
                    return c;
                }
                return a.member.compareTo(b.member);
            }
        });
        return rows;
    }

    /** Member part of a cell key: "i:x" -> "x", "s:CODEC" -> "CODEC". */
    private static String memberKey(Cell cell) {
        int colon = cell.key.indexOf(':');
        return colon < 0 ? cell.key : cell.key.substring(colon + 1);
    }

    /** Natural member name of a cell (declared field name / accessor suffix). */
    private static String naturalMember(Cell cell) {
        return cell.memberName == null || cell.memberName.isEmpty() ? memberKey(cell) : cell.memberName;
    }

    private static long layoutFingerprint(List<LayoutRow> rows) {
        long h = 0xcbf29ce484222325L;
        for (LayoutRow row : rows) {
            String text = row.cls + "\t" + row.storage + "\t" + row.member + "\t" + row.offset
                    + "\t" + row.width + "\t" + (row.isRef ? 1 : 0);
            for (int i = 0; i < text.length(); i++) {
                h ^= text.charAt(i);
                h *= 0x100000001b3L;
            }
        }
        return h;
    }

    /**
     * Emit {@code shadow_layout.h}: the class -> instance-bytes and class#member -> slot tables the
     * C++ reference ABI reads.  Pure data + inline binary search: no allocation, no JNI, and the
     * header is byte-identical for identical generator inputs (determinism gate).
     */
    private static void writeShadowLayoutHeader(Path dir, LayoutModel layout, List<LayoutRow> rows,
            long layoutFingerprint) throws IOException {
        Files.createDirectories(dir);
        List<LayoutRow> instance = new ArrayList<LayoutRow>();
        List<LayoutRow> statics = new ArrayList<LayoutRow>();
        for (LayoutRow row : rows) {
            (row.storage.equals("instance") ? instance : statics).add(row);
        }
        StringBuilder h = new StringBuilder(1024 * 64);
        h.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        h.append("//\n");
        h.append("// Shadow slot layout for the C++ reference ABI (M-A shadow layer).\n");
        h.append("//\n");
        h.append("// * mc_shadow_layout_find(cls, member)      -> slot of an instance/static member\n");
        h.append("//   (cls is the canonical/primary-namespace name, e.g. \"net.minecraft.core.Vec3i\");\n");
        h.append("// * mc_shadow_layout_instance_bytes(cls)    -> bytes mc_shadow_obj_alloc() needs for a\n");
        h.append("//   returned shadow object of that class;\n");
        h.append("// * is_ref = 1 -> the slot holds a Java-side reference handle (int32), never a raw\n");
        h.append("//   pointer; the C++ side must not interpret it.\n");
        h.append("//\n");
        h.append("// Sorted tables + binary search: deterministic, allocation free, no JNI.\n");
        h.append("// instance-cells: ").append(instance.size())
                .append("  static-cells: ").append(statics.size())
                .append("  classes: ").append(layout.instance.size()).append('\n');
        h.append("// layout-fingerprint: 0x").append(String.format("%016X", layoutFingerprint)).append('\n');
        h.append("#ifndef MC_SHADOW_LAYOUT_GEN_H\n");
        h.append("#define MC_SHADOW_LAYOUT_GEN_H\n\n");
        h.append("#include <cstddef>\n");
        h.append("#include <cstdint>\n");
        h.append("#include <cstring>\n\n");
        h.append("struct mc_shadow_layout_cell {\n");
        h.append("    const char* cls;\n");
        h.append("    const char* member;\n");
        h.append("    std::uint32_t offset;\n");
        h.append("    std::uint16_t width;\n");
        h.append("    std::uint8_t is_ref;   // 1 = Java reference handle slot (int32), not a raw pointer\n");
        h.append("    std::uint8_t reserved;\n");
        h.append("};\n\n");
        h.append("struct mc_shadow_layout_class {\n");
        h.append("    const char* cls;\n");
        h.append("    std::uint32_t instance_bytes;   // bytes owned by one shadow object of this class\n");
        h.append("};\n\n");
        h.append("static constexpr unsigned long long MC_SHADOW_LAYOUT_FINGERPRINT = 0x")
                .append(String.format("%016X", layoutFingerprint)).append("ULL;\n");
        h.append("static constexpr unsigned MC_SHADOW_LAYOUT_INSTANCE_COUNT = ")
                .append(instance.size()).append("u;\n");
        h.append("static constexpr unsigned MC_SHADOW_LAYOUT_STATIC_COUNT = ")
                .append(statics.size()).append("u;\n");
        h.append("static constexpr unsigned MC_SHADOW_LAYOUT_CLASS_COUNT = ")
                .append(layout.instance.size()).append("u;\n\n");
        appendLayoutCellTable(h, "MC_SHADOW_LAYOUT_INSTANCE", instance);
        appendLayoutCellTable(h, "MC_SHADOW_LAYOUT_STATIC", statics);
        List<Map.Entry<String, ClassLayout>> classes =
                new ArrayList<Map.Entry<String, ClassLayout>>(layout.instance.entrySet());
        classes.sort(new Comparator<Map.Entry<String, ClassLayout>>() {
            public int compare(Map.Entry<String, ClassLayout> a, Map.Entry<String, ClassLayout> b) {
                return a.getKey().compareTo(b.getKey());
            }
        });
        h.append("inline const mc_shadow_layout_class MC_SHADOW_LAYOUT_CLASSES[")
                .append(classes.size()).append("] = {\n");
        for (Map.Entry<String, ClassLayout> e : classes) {
            h.append("    { ").append(cppString(e.getKey())).append(", ")
                    .append(e.getValue().instanceBytes).append("u },\n");
        }
        h.append("};\n\n");
        h.append("inline const mc_shadow_layout_cell* mc_shadow_layout_find_in(\n");
        h.append("        const mc_shadow_layout_cell* cells, unsigned count, const char* cls,\n");
        h.append("        const char* member) {\n");
        h.append("    unsigned lo = 0;\n");
        h.append("    unsigned hi = count;\n");
        h.append("    while (lo < hi) {\n");
        h.append("        const unsigned mid = lo + (hi - lo) / 2;\n");
        h.append("        int cmp = std::strcmp(cells[mid].cls, cls);\n");
        h.append("        if (cmp == 0) {\n");
        h.append("            cmp = std::strcmp(cells[mid].member, member);\n");
        h.append("        }\n");
        h.append("        if (cmp < 0) {\n");
        h.append("            lo = mid + 1;\n");
        h.append("        } else if (cmp > 0) {\n");
        h.append("            hi = mid;\n");
        h.append("        } else {\n");
        h.append("            return &cells[mid];\n");
        h.append("        }\n");
        h.append("    }\n");
        h.append("    return nullptr;\n");
        h.append("}\n\n");
        h.append("/** Slot of a member of a generated shadow class; nullptr = no such class/member. */\n");
        h.append("inline const mc_shadow_layout_cell* mc_shadow_layout_find(const char* cls,\n");
        h.append("        const char* member) {\n");
        h.append("    const mc_shadow_layout_cell* cell = mc_shadow_layout_find_in(\n");
        h.append("            MC_SHADOW_LAYOUT_INSTANCE, MC_SHADOW_LAYOUT_INSTANCE_COUNT, cls, member);\n");
        h.append("    if (cell != nullptr) {\n");
        h.append("        return cell;\n");
        h.append("    }\n");
        h.append("    return mc_shadow_layout_find_in(MC_SHADOW_LAYOUT_STATIC,\n");
        h.append("            MC_SHADOW_LAYOUT_STATIC_COUNT, cls, member);\n");
        h.append("}\n\n");
        h.append("/** Instance storage bytes of a generated shadow class; 0 = unknown class. */\n");
        h.append("inline std::uint32_t mc_shadow_layout_instance_bytes(const char* cls) {\n");
        h.append("    unsigned lo = 0;\n");
        h.append("    unsigned hi = MC_SHADOW_LAYOUT_CLASS_COUNT;\n");
        h.append("    while (lo < hi) {\n");
        h.append("        const unsigned mid = lo + (hi - lo) / 2;\n");
        h.append("        const int cmp = std::strcmp(MC_SHADOW_LAYOUT_CLASSES[mid].cls, cls);\n");
        h.append("        if (cmp < 0) {\n");
        h.append("            lo = mid + 1;\n");
        h.append("        } else if (cmp > 0) {\n");
        h.append("            hi = mid;\n");
        h.append("        } else {\n");
        h.append("            return MC_SHADOW_LAYOUT_CLASSES[mid].instance_bytes;\n");
        h.append("        }\n");
        h.append("    }\n");
        h.append("    return 0u;\n");
        h.append("}\n\n");
        h.append("#endif  // MC_SHADOW_LAYOUT_GEN_H\n");
        Files.write(dir.resolve("shadow_layout.h"), h.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void appendLayoutCellTable(StringBuilder h, String name, List<LayoutRow> rows) {
        h.append("inline const mc_shadow_layout_cell ").append(name).append('[')
                .append(rows.size()).append("] = {\n");
        for (LayoutRow row : rows) {
            h.append("    { ").append(cppString(row.cls)).append(", ").append(cppString(row.member))
                    .append(", ").append(row.offset).append("u, ").append(row.width)
                    .append("u, ").append(row.isRef ? "1u" : "0u").append(", 0u },\n");
        }
        h.append("};\n\n");
    }

    // ------------------------------------------------------------------ main pipeline

    /** One real parameterized constructor generated from the server jar bytecode plan. */
    private static final class CtorSpec {
        final String[] paramTypes;
        final String[] assigns; // "field=argN"

        CtorSpec(String[] paramTypes, String[] assigns) {
            this.paramTypes = paramTypes;
            this.assigns = assigns;
        }
    }

    /** True when the ctor plan contains a real single-param (int)/(long) constructor. */
    private static boolean planHasSingleParamCtor(List<CtorSpec> planCtors, String jtype) {
        if (planCtors == null) {
            return false;
        }
        for (CtorSpec spec : planCtors) {
            if (spec.paramTypes.length == 1 && jtype.equals(spec.paramTypes[0])) {
                return true;
            }
        }
        return false;
    }

    /** constructor plan keyed by emitted intermediary slash class name (nested uses '$'). */
    private static Map<String, List<CtorSpec>> CTOR_PLAN = Collections.emptyMap();

    /** Real enum constructor descriptors from the classfile index (canonicalName -> descriptors). */
    private static final Map<String, List<String>> ENUM_CTORS = new HashMap<String, List<String>>();

    /**
     * Load the TSV produced by tools/codegen/gen-nms/ctor_plan.py. Each line:
     * {@code <inter class>\t<comma-separated Java param types>\t<field=argN;...>}.
     * The generated body allocates via super(instanceBytes) and performs the direct
     * parameter stores observed in the real constructor (or same-type inherited
     * field fallback when the real body only chains super(...)).
     */
    private static final Map<String, String> BLOCK_ENTITY_SUPPORT = new LinkedHashMap<>();
    private static final Map<String, String> BLOCK_PROPERTIES = new LinkedHashMap<>();

    private static final Map<String, Map<String, String>> PROPERTY_VALUES = new LinkedHashMap<>();

    private static String enumPropertyInitializer(String[] row) {
        if (row.length < 6 || !row[5].matches("net/minecraft/class_[0-9]+(\\$class_[0-9]+)*")) return null;
        String type = row[5].replace('/', '.').replace('$', '.');
        String args = "(\"" + row[4] + "\", " + type + ".class";
        if (row.length == 6) return "class_2754.method_11850" + args + ")";
        var constants = new java.util.StringJoiner(", ");
        for (int i = 6; i < row.length; ++i) {
            if (!row[i].matches("field_[0-9]+")) return null;
            constants.add(type + "." + row[i]);
        }
        return "class_2754.method_11849" + args + ", new " + type + "[]{" + constants + "})";
    }

    private static void addBlockProperty(String line) {
        String[] row = line.split("\t", -1);
        if (row.length < 5 || !row[1].matches("net/minecraft/class_[0-9]+") || !row[2].matches("field_[0-9]+")
                || !row[4].matches("[a-z0-9_]+")) throw new UsageException("invalid property: " + line);
        String init = switch (row[3]) {
            case "enum" -> enumPropertyInitializer(row);
            case "alias" -> row.length == 5 && row[4].matches("field_[0-9]+") ? "class_2741." + row[4] : null;
            case "bool" -> row.length == 5 ? "class_2746.method_11825(\"" + row[4] + "\")" : null;
            case "int" -> row.length == 7 ? "class_2758.method_11867(\"" + row[4] + "\", "
                    + Integer.parseInt(row[5]) + ", " + Integer.parseInt(row[6]) + ")" : null;
            default -> null;
        };
        if (init == null || BLOCK_PROPERTIES.putIfAbsent(row[1] + "." + row[2], init) != null) {
            throw new UsageException("invalid or duplicate property: " + line);
        }
    }

    private static void loadCtorPlan(Path path) throws IOException {
        if (!Files.isReadable(path)) {
            throw new UsageException("--ctor-plan not readable: " + path);
        }
        Map<String, List<CtorSpec>> plan = new LinkedHashMap<String, List<CtorSpec>>();
        int ctors = 0;
        BLOCK_ENTITY_SUPPORT.clear();
        BLOCK_PROPERTIES.clear();
        PROPERTY_VALUES.clear();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.startsWith("#block-property\t")) addBlockProperty(line);
            if (line.startsWith("#property-value\t")) {
                String[] row = line.split("\t", -1);
                if (row.length != 4 || !row[1].matches("net/minecraft/class_[0-9]+(\\$class_[0-9]+)*")
                        || !row[2].matches("field_[0-9]+") || !row[3].matches("[a-z0-9_]+")
                        || PROPERTY_VALUES.computeIfAbsent(row[1], k -> new LinkedHashMap<>())
                                .putIfAbsent(row[2], row[3]) != null) {
                    throw new UsageException("invalid or duplicate property value: " + line);
                }
            }
            if (line.startsWith("#block-entity\t")) {
                String[] row = line.split("\t", -1);
                if (row.length != 3 || !row[1].matches("field_[0-9]+")
                        || !row[2].matches("field_[0-9]+(,field_[0-9]+)*")) {
                    throw new UsageException("invalid block entity support set: " + line);
                }
                String blocks = "net.minecraft.class_2246." + row[2].replace(",", ", net.minecraft.class_2246.");
                BLOCK_ENTITY_SUPPORT.put(row[1], "new net.minecraft.class_2591(null, java.util.Set.of(" + blocks + "))");
            }
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String[] cols = line.split("\t", -1);
            if (cols.length < 2 || cols[0].isEmpty()) {
                continue;
            }
            String[] types = cols[1].isEmpty() ? new String[0] : cols[1].split(",");
            String[] assigns = cols.length >= 3 && !cols[2].isEmpty() ? cols[2].split(";") : new String[0];
            List<CtorSpec> list = plan.get(cols[0]);
            if (list == null) {
                list = new ArrayList<CtorSpec>();
                plan.put(cols[0], list);
            }
            list.add(new CtorSpec(types, assigns));
            ++ctors;
        }
        CTOR_PLAN = plan;
        System.out.println("[gen] ctor plan loaded: " + path + "  classes=" + plan.size()
                + "  constructors=" + ctors);
    }

    private static void run(Config cfg) throws Exception {
        long t0 = System.currentTimeMillis();
        if (cfg.ctorPlan != null) {
            loadCtorPlan(cfg.ctorPlan);
        }
        // 1. parse + merge mapping files
        MappingSet set = null;
        for (String file : cfg.mappingFiles) {
            Path p = Paths.get(file);
            if (!Files.isReadable(p)) {
                throw new IOException("mapping file not readable: " + p.toAbsolutePath());
            }
            String format = TinyV2Parser.detectFormat(p);
            MappingSet parsed;
            if (format.equals("tiny-v2")) {
                parsed = TinyV2Parser.parse(p);
            } else if (format.equals("proguard")) {
                parsed = MappingParser.parse(p);
            } else {
                throw new IOException("cannot detect mapping format of " + p + " (expected Tiny v2 or ProGuard)");
            }
            System.out.println("[gen] mapping loaded: " + p + "  format=" + format
                    + "  namespaces=[" + parsed.labels() + "]  classes=" + parsed.classes.size());
            if (set == null) {
                set = parsed;
            } else {
                set.mergeFrom(parsed);
                System.out.println("[gen] merged mapping: " + p + " -> namespaces=[" + set.labels() + "]");
            }
        }
        for (String override : cfg.roleOverrides) {
            int eq = override.indexOf('=');
            if (eq < 0) {
                throw new UsageException("--role expects <selector>=<role>: " + override);
            }
            String sel = override.substring(0, eq).trim();
            String roleName = override.substring(eq + 1).trim().toUpperCase();
            int ns = set.resolveNs(sel);
            try {
                set.namespaces.get(ns).role = MappingSet.Role.valueOf(roleName);
            } catch (IllegalArgumentException e) {
                throw new UsageException("unknown role: " + roleName);
            }
            System.out.println("[gen] namespace role override: " + set.label(ns) + " = " + roleName);
        }
        if (cfg.primarySelector != null) {
            set.primaryNs = set.resolveNs(cfg.primarySelector);
        } else {
            set.resolvePrimary();
        }
        // first pass: keep return-type overloads (bridges) until the class file index can separate
        // compiler generated methods from real ones
        set.finalizeModel(cfg.classfileIndexJar != null);
        System.out.println("[gen] primary namespace = " + set.label(set.primaryNs)
                + " (roles: " + set.labels() + ")");

        // 2. enrich from real class files: access flags, inheritance and — crucially for
        //    Forge TSRG2 mappings — the exact field descriptors that the mapping file lacks.
        EnrichStats enrichStats = null;
        if (cfg.classfileIndexJar != null) {
            int indexNs = cfg.classfileIndexNs == null ? set.primaryNs : set.resolveNs(cfg.classfileIndexNs);
            enrichStats = enrichFromClassFiles(set, cfg.classfileIndexJar, indexNs);
            // drop synthetic bridge entries, then recompute canonical keys / stable method ids
            set.dropSyntheticDuplicates();
            set.finalizeModel();
            System.out.println("[gen] type recovery: fields-from-classfile=" + enrichStats.fieldsRecovered
                    + "  fields-object-fallback=" + enrichStats.fieldsFallback
                    + "  (fields seen in enriched classes: " + enrichStats.fieldsTotal + ")");
        }
        if (cfg.hintsFile != null) {
            HierarchyHints.apply(cfg.hintsFile, set);
            System.out.println("[gen] hierarchy hints applied: " + cfg.hintsFile);
        }

        // 3. which namespaces to emit
        List<Integer> outNs = new ArrayList<Integer>();
        if (cfg.nsSelectors.isEmpty()) {
            outNs.add(set.primaryNs);
        } else {
            for (String sel : cfg.nsSelectors) {
                int ns = set.resolveNs(sel);
                if (!outNs.contains(ns)) {
                    outNs.add(ns);
                }
            }
        }

        if (cfg.fieldReport != null) {
            writeFieldReport(cfg.fieldReport, set, outNs, 10);
            System.out.println("[gen] field type report -> " + cfg.fieldReport);
        }

        // 4. select top level classes
        Set<String> includeTops = new HashSet<String>();
        for (String include : cfg.includeTops) {
            String top = include.trim();
            int dollar = top.indexOf('$');
            if (dollar >= 0) {
                top = top.substring(0, dollar);
            }
            while (top.endsWith("/")) {
                top = top.substring(0, top.length() - 1);
            }
            if (!top.isEmpty()) {
                includeTops.add(top);
            }
        }
        TreeMap<String, List<ClassMapping>> groups = new TreeMap<String, List<ClassMapping>>();
        for (ClassMapping c : set.classes) {
            String top = c.topLevelPrimaryName();
            if (top == null || !isValidSlashName(top) || top.endsWith("package-info")) {
                continue;
            }
            // --include bypasses --filter (a curated class is always emitted).
            //
            // The filter is matched against the primary (canonical) top level name AND against
            // every emitted namespace's top level name.  A class can live in a different package
            // per namespace (e.g. obf `f` -> intermediary `net/minecraft/class_1905`, whose
            // canonical/named name is `com/mojang/math/OctahedralGroup`): filtering only on the
            // canonical name would drop such a class from an intermediary/SRG tree even though the
            // emitted name matches the filter, leaving the tree unable to compile its own signatures.
            if (cfg.filter != null && !top.contains(cfg.filter) && !includeTops.contains(top)) {
                boolean matchesEmitted = false;
                for (int ns : outNs) {
                    String emittedTop = c.topLevelName(ns);
                    if (emittedTop != null && emittedTop.contains(cfg.filter)) {
                        matchesEmitted = true;
                        break;
                    }
                }
                if (!matchesEmitted) {
                    continue;
                }
            }
            if (cfg.onlyIndexed && !c.indexed && !isIndexedNested(set, c)) {
                continue;
            }
            List<ClassMapping> list = groups.get(top);
            if (list == null) {
                list = new ArrayList<ClassMapping>();
                groups.put(top, list);
            }
            list.add(c);
        }
        List<String> selectedTops = new ArrayList<String>(groups.keySet());
        if (cfg.limit > 0 && selectedTops.size() > cfg.limit) {
            selectedTops = new ArrayList<String>(selectedTops.subList(0, cfg.limit));
        }
        // --include: force the requested top level classes into the selection (they must exist in
        // the mapping, otherwise the request is a hard error: silently dropping a curated class
        // would produce a dispatch table that cannot ever be called).
        for (String include : cfg.includeTops) {
            String top = include.trim();
            int dollar = top.indexOf('$');
            if (dollar >= 0) {
                top = top.substring(0, dollar);
            }
            while (top.endsWith("/")) {
                top = top.substring(0, top.length() - 1);
            }
            if (!groups.containsKey(top)) {
                throw new UsageException("--include class not in the mapping/selection: " + include);
            }
            if (!selectedTops.contains(top)) {
                selectedTops.add(top);
            }
        }
        selectedTops.sort(Comparator.<String>naturalOrder());
        Map<String, List<ClassMapping>> selected = new LinkedHashMap<String, List<ClassMapping>>();
        Set<String> generated = new HashSet<String>();
        List<ClassMapping> generatedClasses = new ArrayList<ClassMapping>();
        for (String top : selectedTops) {
            ClassMapping topClass = set.byPrimaryName(top);
            if (topClass == null) {
                System.out.println("[gen] warning: top level class has no mapping: " + top);
                continue;
            }
            List<ClassMapping> members = groups.get(top);
            selected.put(top, members);
            for (ClassMapping c : members) {
                generated.add(c.canonicalName);
                generatedClasses.add(c);
            }
        }
        System.out.println("[gen] mapping classes=" + set.classes.size()
                + "  selected top level=" + selected.size()
                + "  classes incl. nested=" + generated.size()
                + (cfg.filter == null ? "" : "  filter='" + cfg.filter + "'"));

        // 4a. drop methods whose signature references a nested type that the mapping does not
        //     contain.  Such a type cannot be emitted as a source-level `Outer.Inner` reference
        //     (the generated Outer shadows the classpath one, so javac cannot fall back to the
        //     server jar).  This only removes methods that cannot be represented at all; the
        //     remaining stubs still refuse explicitly instead of pretending.
        int droppedUnresolvable = dropUnresolvableMethods(set, generated, generatedClasses);
        if (droppedUnresolvable > 0) {
            System.out.println("[gen] warning: dropped " + droppedUnresolvable
                    + " method(s) whose signature references a nested type missing from the mapping");
        }

        // 4a-bis. resolve the opt-in enum bridges and carrier slots (both append-only features:
        //     the class is emitted as a real enum shell / gains an extra int slot, and every
        //     refusal keeps naming what is missing).
        ENUM_BRIDGED.clear();
        CARRIER_SLOTS.clear();
        Map<String, ClassMapping> byCanonical = new HashMap<String, ClassMapping>();
        for (ClassMapping c : set.classes) {
            byCanonical.put(c.canonicalName, c);
        }
        for (String raw : cfg.enumBridges) {
            String canonical = normalizeClassArg(raw);
            if (!generated.contains(canonical)) {
                throw new UsageException("--enum-bridge class is not in the emitted class set: "
                        + raw + " (add --include " + canonical + " so the enum is generated)");
            }
            ClassMapping c = byCanonical.get(canonical);
            if (c == null) {
                throw new UsageException("--enum-bridge class not in the mapping: " + raw);
            }
            if (!c.isEnum()) {
                throw new UsageException("--enum-bridge class is not an enum in the class file index: "
                        + raw + " (requires --classfile-index against the matching server jar)");
            }
            if (enumConstantFields(c).isEmpty()) {
                throw new UsageException("--enum-bridge class has no enum constants in the class "
                        + "file index: " + raw);
            }
            ENUM_BRIDGED.add(canonical);
        }
        if (cfg.enumBridgeAll) {
            int autoBridged = 0;
            for (ClassMapping c : generatedClasses) {
                if (!c.isEnum() || ENUM_BRIDGED.contains(c.canonicalName)) {
                    continue;
                }
                // Anonymous enum-constant body classes are also ACC_ENUM in the class file, but
                // they declare no constants of their own; only real enums (which own at least one
                // ACC_ENUM constant field) become Java enum shells.  Their constant-body
                // subclasses are pruned in the block below because their superclass is bridged.
                if (enumConstantFields(c).isEmpty()) {
                    continue;
                }
                ENUM_BRIDGED.add(c.canonicalName);
                autoBridged++;
            }
            System.out.println("[gen] --enum-bridge-all: auto-bridged " + autoBridged
                    + " real server enum(s)");
        }
        for (String raw : cfg.carrierSlots) {
            int sep = raw.lastIndexOf(':');
            if (sep <= 0 || sep + 1 >= raw.length()) {
                throw new UsageException("--carrier-slot expects <canonicalClass>:<member>: " + raw);
            }
            String canonical = normalizeClassArg(raw.substring(0, sep));
            String member = raw.substring(sep + 1).trim();
            if (!member.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new UsageException("--carrier-slot member is not a Java identifier: " + raw);
            }
            if (!generated.contains(canonical)) {
                throw new UsageException("--carrier-slot class is not in the emitted class set: "
                        + raw + " (add --include " + canonical + ")");
            }
            ClassMapping c = byCanonical.get(canonical);
            if (c == null || c.isInterface()) {
                throw new UsageException("--carrier-slot class must be a concrete mapped class: " + raw);
            }
            List<String> members = CARRIER_SLOTS.get(canonical);
            if (members == null) {
                members = new ArrayList<String>();
                CARRIER_SLOTS.put(canonical, members);
            }
            if (!members.contains(member)) {
                members.add(member);
            }
        }
        if (!ENUM_BRIDGED.isEmpty()) {
            System.out.println("[gen] enum bridges: " + ENUM_BRIDGED.size()
                    + " (constants carried as int ordinals; " + ENUM_BRIDGED + ")");
            // An enum-constant body (`Direction$Axis$1`, ...) is an anonymous subclass of the
            // enum in the real class file.  A bridged enum is a real Java enum, which cannot be
            // extended, so those compiler-generated constant-body classes are not emitted (their
            // `choose` implementations live in the bridged enum's dispatched methods instead).
            int prunedEnumBodies = 0;
            Iterator<ClassMapping> classIt = generatedClasses.iterator();
            while (classIt.hasNext()) {
                ClassMapping c = classIt.next();
                if (c.superName != null && isEnumBridged(c.superName)) {
                    classIt.remove();
                    generated.remove(c.canonicalName);
                    prunedEnumBodies++;
                }
            }
            if (prunedEnumBodies > 0) {
                System.out.println("[gen] pruned " + prunedEnumBodies
                        + " enum-constant body class(es) of bridged enums (cannot extend a Java enum)");
            }
        }
        if (!CARRIER_SLOTS.isEmpty()) {
            System.out.println("[gen] carrier slots: " + CARRIER_SLOTS.size()
                    + " (" + CARRIER_SLOTS + ")");
        }

        // 4b. curated C++ dispatch plan: which C methods get a thin ShadowDispatch body, which
        //     ones are refused here (unsupported ref shapes / >2 params) and which ones native code
        //     treats as explicitly unimplemented (fn == nullptr in the generated table).
        //     The shadow memory layout is built first: the dispatch plan needs to know which
        //     classes have concrete shadow storage (reference returns must be wrap-able) and which
        //     cells are reference slots (dispatch reference arguments are ShadowBase pointers).
        LayoutModel layout = buildLayout(set, generatedClasses);
        DispatchPlan dispatchPlan = loadDispatchPlan(cfg.dispatchSpec);
        // One plan per emitted namespace: the dispatch decision itself is namespace independent
        // (method ids/slots come from canonical keys), but the source type names embedded in the
        // generated Java bodies are namespace specific.
        Map<Integer, Map<String, MethodDispatch>> dispatchByNs =
                new LinkedHashMap<Integer, Map<String, MethodDispatch>>();
        for (Integer ns : outNs) {
            dispatchByNs.put(ns, planDispatch(set, generatedClasses, dispatchPlan, layout, ns));
        }
        Map<String, MethodDispatch> methodDispatch = dispatchByNs.containsKey(set.primaryNs)
                ? dispatchByNs.get(set.primaryNs) : dispatchByNs.get(outNs.get(0));

        // 5. shadow memory runtime (ShadowMemory / ShadowBase / ShadowDispatch /
        //    ShadowIds* / ShadowSlots*) written once per output root
        List<Object[]> constants = set.constants();
        long dispatchFingerprint = mappingFingerprint(constants);
        Map<String, Integer> chunkOf = new HashMap<String, Integer>();
        for (int i = 0; i < constants.size(); i++) {
            chunkOf.put((String) constants.get(i)[0], i / ID_CHUNK_SIZE);
        }
        Map<Integer, Integer> chunkSizes = new LinkedHashMap<Integer, Integer>();
        for (Integer chunk : chunkOf.values()) {
            Integer n = chunkSizes.get(chunk);
            chunkSizes.put(chunk, n == null ? 1 : n + 1);
        }
        List<Object[]> slotConstants = layout.slotConstants();
        for (int i = 0; i < slotConstants.size(); i++) {
            layout.chunkOf.put((String) slotConstants.get(i)[0], i / SLOT_CHUNK_SIZE);
        }
        Map<Integer, Integer> slotChunkSizes = new LinkedHashMap<Integer, Integer>();
        for (Integer chunk : layout.chunkOf.values()) {
            Integer n = slotChunkSizes.get(chunk);
            slotChunkSizes.put(chunk, n == null ? 1 : n + 1);
        }
        Set<Path> runtimeRoots = new HashSet<Path>();
        Map<Path, StringBuilder> manifests = new LinkedHashMap<Path, StringBuilder>();
        for (Integer ns : outNs) {
            Path root = cfg.split ? cfg.outDir.resolve(safeLabel(set.label(ns))) : cfg.outDir;
            Files.createDirectories(root);
            if (!cfg.noRuntime && runtimeRoots.add(root.toAbsolutePath().normalize())) {
                writeRuntime(root, constants, slotConstants, layout, dispatchFingerprint);
            }
            StringBuilder mb = manifests.get(root);
            if (mb == null) {
                mb = new StringBuilder(8192);
                mb.append("# gen-nms shadow memory layout v1 — generated by gen_nms.ShadowGenerator, DO NOT EDIT.\n");
                mb.append("# columns: namespace, class, storage(instance|static), slotConstant, offset, width, members, flags(ref|prim)\n");
                mb.append("# static-region-bytes=").append(layout.staticBytes)
                        .append(" max-object-bytes=").append(layout.maxInstanceBytes)
                        .append(" cell-bytes=").append(layout.staticBytes + layout.maxInstanceBytes)
                        .append('\n');
                manifests.put(root, mb);
            }
            appendLayoutManifest(mb, set, ns, generatedClasses, layout);
        }
        for (Map.Entry<Path, StringBuilder> e : manifests.entrySet()) {
            Path dir = e.getKey().resolve(SHADOW_PKG_DIR);
            Files.createDirectories(dir);
            Files.write(dir.resolve("shadow-layout.tsv"), e.getValue().toString().getBytes(StandardCharsets.UTF_8));
        }

        // 5b. emit the C++ dispatch table skeleton (fixture for native/src/bridge/shadowdispatch)
        List<DispatchTableEntry> dispatchEntries = collectDispatchEntries(set, generatedClasses, methodDispatch);
        int implementedHandlers = 0;
        int cppHandlers = 0;
        int javaNativeHandlers = 0;
        for (DispatchTableEntry e : dispatchEntries) {
            if (e.handler != null) {
                implementedHandlers++;
                if (JAVA_NATIVE_HANDLER.equals(e.handler)) {
                    javaNativeHandlers++;
                } else {
                    cppHandlers++;
                }
            }
        }
        if (cfg.dispatchReport != null) {
            writeDispatchReport(cfg.dispatchReport, generatedClasses, methodDispatch);
            System.out.println("[gen] dispatch report -> " + cfg.dispatchReport.toAbsolutePath());
        }
        if (cfg.dispatchOut != null) {
            List<LayoutRow> layoutRows = layoutRows(layout);
            long layoutFingerprint = layoutFingerprint(layoutRows);
            writeShadowLayoutHeader(cfg.dispatchOut, layout, layoutRows, layoutFingerprint);
            writeDispatchTable(cfg.dispatchOut, dispatchEntries, dispatchFingerprint,
                    "classes=" + generated.size() + " fingerprint=0x"
                            + String.format("%016X", dispatchFingerprint),
                    layoutFingerprint);
            System.out.println("[gen] dispatch table -> " + cfg.dispatchOut.toAbsolutePath()
                    + "  entries=" + dispatchEntries.size()
                    + "  implemented(curated handlers)=" + implementedHandlers
                    + " (cpp=" + cppHandlers + " java_native=" + javaNativeHandlers + ")"
                    + "  unimplemented(fn=nullptr)=" + (dispatchEntries.size() - implementedHandlers)
                    + "  fingerprint=0x" + String.format("%016X", dispatchFingerprint));
            System.out.println("[gen] shadow layout -> "
                    + cfg.dispatchOut.resolve("shadow_layout.h").toAbsolutePath()
                    + "  cells=" + layoutRows.size()
                    + "  classes=" + layout.instance.size()
                    + "  fingerprint=0x" + String.format("%016X", layoutFingerprint));
        }
        if (!dispatchPlan.handlers.isEmpty()) {
            System.out.println("[gen] dispatch spec: curated=" + dispatchPlan.handlers.size()
                    + "  resolved=" + (dispatchPlan.handlers.size() - dispatchPlan.unresolved.size())
                    + "  unresolved=" + dispatchPlan.unresolved.size());
            for (String key : dispatchPlan.unresolved) {
                System.out.println("[gen] warning: dispatch spec method not in the selected class set: " + key);
            }
        }

        // 6. emit per namespace
        Map<Integer, Stats> statsByNs = new LinkedHashMap<Integer, Stats>();
        for (Integer ns : outNs) {
            Path root = cfg.split ? cfg.outDir.resolve(safeLabel(set.label(ns))) : cfg.outDir;
            Files.createDirectories(root);
            Map<String, Set<String>> ownSignatures = new HashMap<String, Set<String>>();
            for (ClassMapping c : generatedClasses) {
                Set<String> sigs = new HashSet<String>();
                for (MethodMapping m : c.methods) {
                    String n = m.name(ns);
                    if (n != null) {
                        sigs.add(n + "/" + paramCount(set, m));
                    }
                }
                ownSignatures.put(c.canonicalName, sigs);
            }
            Map<String, Map<String, String>> accessorPlan = planAccessors(set, generatedClasses, ownSignatures, ns);
            Stats stats = new Stats();
            stats.ns = ns;
            // Grouping must follow the TARGET namespace structure: e.g. Fabric intermediary flattens
            // nested classes into separate top level classes (class_141064), while SRG keeps the
            // Outer$Inner nesting (C_507_$C_141064_).  Grouping by the primary namespace would put
            // class_141064 inside another file and break type resolution.
            TreeMap<String, List<ClassMapping>> nsGroups = new TreeMap<String, List<ClassMapping>>();
            for (ClassMapping c : generatedClasses) {
                String tn = c.topLevelName(ns);
                if (tn == null || !isValidSlashName(tn) || tn.endsWith("package-info")) {
                    stats.skipped++;
                    continue;
                }
                List<ClassMapping> list = nsGroups.get(tn);
                if (list == null) {
                    list = new ArrayList<ClassMapping>();
                    nsGroups.put(tn, list);
                }
                list.add(c);
            }
            for (Map.Entry<String, List<ClassMapping>> e : nsGroups.entrySet()) {
                ClassMapping topClass = set.byName(ns, e.getKey());
                if (topClass == null) {
                    stats.skipped++;
                    continue;
                }
                emitTopLevel(set, topClass, e.getValue(), ns, root, generated, chunkOf, stats, !cfg.noHierarchy,
                        ownSignatures, accessorPlan, layout, dispatchByNs.get(ns));
            }
            statsByNs.put(ns, stats);
        }

        // 7. summary
        long elapsed = System.currentTimeMillis() - t0;
        System.out.println("[gen] output root: " + cfg.outDir.toAbsolutePath());
        for (Integer ns : outNs) {
            Stats s = statsByNs.get(ns);
            Path root = cfg.split ? cfg.outDir.resolve(safeLabel(set.label(ns))) : cfg.outDir;
            System.out.println("[gen] namespace " + set.label(ns) + " (" + set.role(ns) + ")"
                    + ": files=" + s.files + " classes=" + s.classes
                    + " methods(A=" + s.a + ",B=" + s.b + ",C=" + s.c + ")"
                    + " dispatch(routed=" + s.dispatch + ",carried=" + s.dispatchable
                    + ",java_native=" + s.javaNative + ",refused=" + s.refused + ")"
                    + " fields=" + s.fields + " accessors=" + s.accessors
                    + " hierarchy=" + s.hierarchy
                    + (s.skipped > 0 ? " skipped=" + s.skipped : "")
                    + "  root=" + root);
        }
        System.out.println("[gen] shadow memory: cells=" + (layout.instanceCellCount + layout.staticCellCount)
                + " (instance=" + layout.instanceCellCount + ", static=" + layout.staticCellCount + ")"
                + "  slot constants=" + slotConstants.size()
                + "  static-region=" + layout.staticBytes + "B"
                + "  max-object=" + layout.maxInstanceBytes + "B");
        for (String w : layout.warnings) {
            System.out.println("[gen] warning: " + w);
        }
        System.out.println("[gen] runtime support: " + (cfg.noRuntime ? "skipped"
                : "gen_nms.shadow.ShadowBase, ShadowMemory, ShadowDispatch, ShadowIds0.."
                        + Math.max(0, chunkSizes.size() - 1)
                        + ", ShadowSlots0.." + Math.max(0, slotChunkSizes.size() - 1))
                + "  id constants=" + constants.size() + "  slot constants=" + slotConstants.size());
        for (String w : set.warnings) {
            System.out.println("[gen] warning: " + w);
        }
        try {
            THROWABLE_CLASSES.add("net/minecraft/class_151");
            THROWABLE_CLASSES.add("net/minecraft/IdentifierException");
            final java.nio.file.Path tf = cfg.outDir.toAbsolutePath().getParent()
                    .resolve("throwables.txt");
            java.nio.file.Files.write(tf, THROWABLE_CLASSES,
                    java.nio.charset.StandardCharsets.UTF_8);
            System.out.println("[gen] throwable classes=" + THROWABLE_CLASSES.size()
                    + " -> " + tf);
        } catch (Throwable t) {
            System.out.println("[gen] warning: throwables.txt write failed: " + t);
        }
        System.out.println("[gen] done in " + elapsed + " ms");
    }

    /** A nested class is kept when at least one class of its top level group exists in the index jar. */
    private static boolean isIndexedNested(MappingSet set, ClassMapping c) {
        String top = c.topLevelPrimaryName();
        ClassMapping topClass = top == null ? null : set.byPrimaryName(top);
        if (topClass != null && topClass.indexed) {
            return true;
        }
        return false;
    }

    private static final class Stats {
        int ns;
        int files;
        int classes;
        int fields;
        int accessors;
        int hierarchy;
        int a;
        int b;
        int c;
        /** C methods that route through the C++ dispatch table. */
        int dispatch;
        /** of those, primitive-only signatures that can actually be carried by the ABI. */
        int dispatchable;
        /** of those, ref/too-many-parameter signatures refused with an explicit message. */
        int refused;
        /** of those, java_native bodies (implemented in Java, 0 JNI: no ABI crossing at all). */
        int javaNative;
        int skipped;
    }

    // ------------------------------------------------------------------ shadow memory layout

    /**
     * One addressable storage cell of a shadow object (or of the process-wide static region).
     *
     * <p>A cell is identified by owner class + cell key ({@code i:<member>} for instance
     * storage, {@code s:<member>} for static storage).  Getter/setter pairs and synthetic
     * field accessors that refer to the same member share one cell, so a write through
     * {@code setFoo} is visible through {@code getFoo} without any dispatch table.</p>
     */
    private static final class Cell {
        final String ownerCanonical;
        final String key;
        final boolean isStatic;
        int width;
        int offset = -1;
        String constName;
        /** true = the slot holds a Java-side reference handle (int32) instead of a raw value. */
        boolean isRef;
        /** Natural member name (field name / accessor suffix) used by the C++ layout header. */
        String memberName;
        /** true = an extra carrier slot added by --carrier-slot (state id and similar). */
        boolean carrier;
        final List<Object> members = new ArrayList<Object>();

        Cell(String ownerCanonical, String key, boolean isStatic, int width) {
            this.ownerCanonical = ownerCanonical;
            this.key = key;
            this.isStatic = isStatic;
            this.width = width;
        }
    }

    /** Instance layout of one shadow class; own cells only (inherited space is reserved by base). */
    private static final class ClassLayout {
        final String canonicalName;
        final LinkedHashMap<String, Cell> cells = new LinkedHashMap<String, Cell>();
        int instanceBytes;

        ClassLayout(String canonicalName) {
            this.canonicalName = canonicalName;
        }
    }

    /** Complete shadow memory layout for one generator invocation (namespace independent). */
    private static final class LayoutModel {
        final Map<String, ClassLayout> instance = new HashMap<String, ClassLayout>();
        final Map<String, Cell> staticCells = new TreeMap<String, Cell>();
        final Map<String, Integer> constValues = new HashMap<String, Integer>();
        final Map<String, Integer> chunkOf = new HashMap<String, Integer>();
        final Set<String> usedConstNames = new HashSet<String>();
        final List<String> warnings = new ArrayList<String>();
        int staticBytes;
        int instanceCellCount;
        int staticCellCount;
        int maxInstanceBytes;

        List<Object[]> slotConstants() {
            List<Object[]> out = new ArrayList<Object[]>();
            for (Map.Entry<String, Integer> e : constValues.entrySet()) {
                out.add(new Object[] { e.getKey(), e.getValue() });
            }
            out.sort(new Comparator<Object[]>() {
                public int compare(Object[] a, Object[] b) {
                    return ((String) a[0]).compareTo((String) b[0]);
                }
            });
            return out;
        }
    }

    /**
     * Build the slot layout for every selected shadow class.
     *
     * <p>Determinism: classes are processed parent-first and then by canonical name, cells
     * are sorted by cell key, and offsets are aligned to the cell width ({@code i32} on 4
     * bytes, {@code i64} on 8).  The layout is derived from the canonical (primary
     * namespace) model only, so every namespace gets identical offsets/constant names.</p>
     *
     * <p>Instance offsets of a class start after its generated superclass's object size, so
     * a subclass object still contains the inherited storage its inherited getters read.
     * Static cells go to one process-wide region (offset space shared by all classes).</p>
     */
    private static LayoutModel buildLayout(MappingSet set, List<ClassMapping> classes) {
        LayoutModel layout = new LayoutModel();
        Map<String, ClassMapping> byName = new HashMap<String, ClassMapping>();
        for (ClassMapping c : classes) {
            byName.put(c.canonicalName, c);
        }
        Map<String, Integer> depth = new HashMap<String, Integer>();
        for (ClassMapping c : classes) {
            computeDepth(set, c, byName, depth, new HashSet<String>());
        }
        List<ClassMapping> ordered = new ArrayList<ClassMapping>(classes);
        ordered.sort(new Comparator<ClassMapping>() {
            public int compare(ClassMapping a, ClassMapping b) {
                int da = depth.containsKey(a.canonicalName) ? depth.get(a.canonicalName) : 0;
                int db = depth.containsKey(b.canonicalName) ? depth.get(b.canonicalName) : 0;
                if (da != db) {
                    return da - db;
                }
                return a.canonicalName.compareTo(b.canonicalName);
            }
        });
        int primary = set.primaryNs;
        for (ClassMapping c : ordered) {
            ClassLayout cl = new ClassLayout(c.canonicalName);
            int base = 0;
            if (c.superName != null) {
                ClassMapping sup = set.byPrimaryName(c.superName);
                ClassLayout supLayout = sup == null ? null : layout.instance.get(sup.canonicalName);
                if (supLayout != null) {
                    base = supLayout.instanceBytes;
                }
            }
            for (FieldMapping f : c.fields) {
                String fname = f.primaryName();
                if (fname == null || fname.isEmpty()) {
                    continue;
                }
                String type = set.fieldTypeText(f, primary);
                String natural = f.primaryName();
                addCell(layout, cl, c, f.isStatic, lowerFirst(fname),
                        natural == null || natural.isEmpty() ? lowerFirst(fname) : natural,
                        widthOf(type), !isPrimitiveSourceType(type), f);
            }
            for (MethodMapping m : c.methods) {
                if (m.synthetic) {
                    continue;
                }
                String mname = m.primaryName();
                if (mname == null || !isValidIdent(mname)) {
                    continue;
                }
                String ret = set.methodReturnText(m, primary);
                List<String> params = set.methodParamTexts(m, primary);
                boolean varargs = set.methodVarargs(m);
                String category = classify(m, params, ret, varargs);
                if (category.equals("C")) {
                    continue;
                }
                String suffix = accessorSuffix(mname, category);
                if (suffix == null) {
                    continue;
                }
                String type = category.equals("A") ? ret : (params.isEmpty() ? "java.lang.Object" : params.get(0));
                addCell(layout, cl, c, m.isStatic, suffix, suffix, widthOf(type),
                        !isPrimitiveSourceType(type), m);
            }
            List<String> carrierMembers = CARRIER_SLOTS.get(c.canonicalName);
            if (carrierMembers != null) {
                List<String> sorted = new ArrayList<String>(carrierMembers);
                Collections.sort(sorted);
                for (String member : sorted) {
                    addCarrierCell(layout, cl, c, member);
                }
            }
            List<Cell> own = new ArrayList<Cell>(cl.cells.values());
            own.sort(new Comparator<Cell>() {
                public int compare(Cell a, Cell b) {
                    return a.key.compareTo(b.key);
                }
            });
            int off = base;
            for (Cell cell : own) {
                off = alignUp(off, cell.width);
                cell.offset = off;
                off += cell.width;
                layout.instanceCellCount++;
                layout.constValues.put(nameOf(layout, cell), cell.offset);
            }
            cl.instanceBytes = Math.max(8, off);
            layout.maxInstanceBytes = Math.max(layout.maxInstanceBytes, cl.instanceBytes);
            layout.instance.put(c.canonicalName, cl);
        }
        int soff = 0;
        for (Cell cell : layout.staticCells.values()) {
            soff = alignUp(soff, cell.width);
            cell.offset = soff;
            soff += cell.width;
            layout.staticCellCount++;
            layout.constValues.put(nameOf(layout, cell), cell.offset);
        }
        layout.staticBytes = soff;
        return layout;
    }

    private static void addCell(LayoutModel layout, ClassLayout cl, ClassMapping owner,
            boolean isStatic, String suffix, String memberName, int width, boolean isRef,
            Object member) {
        String cellKey = (isStatic ? "s:" : "i:") + suffix;
        Cell cell;
        if (isStatic) {
            String mapKey = owner.canonicalName + "#" + cellKey;
            cell = layout.staticCells.get(mapKey);
            if (cell == null) {
                cell = new Cell(owner.canonicalName, cellKey, true, width);
                layout.staticCells.put(mapKey, cell);
            }
        } else {
            cell = cl.cells.get(cellKey);
            if (cell == null) {
                cell = new Cell(owner.canonicalName, cellKey, false, width);
                cl.cells.put(cellKey, cell);
            }
        }
        if (cell.width != width) {
            layout.warnings.add("shadow cell width conflict: " + owner.canonicalName + " "
                    + cellKey + " has " + cell.width + " and " + width + " byte uses; using "
                    + Math.max(cell.width, width));
        }
        cell.width = Math.max(cell.width, width);
        cell.isRef = cell.isRef || isRef;
        if (cell.memberName == null && memberName != null) {
            cell.memberName = memberName;
        }
        if (!cell.members.contains(member)) {
            cell.members.add(member);
        }
    }

    /**
     * Add one extra carrier value slot (--carrier-slot): a fresh int cell of the class that a
     * curated C++ handler fills after allocating the returned shadow object (e.g. BlockState
     * stateId).  The cell becomes a normal instance cell, so the layout header exposes it to
     * C++ ({@code mc_shadow_layout_lookup(cls, member)}) and the Java tree gets accessors.
     */
    private static void addCarrierCell(LayoutModel layout, ClassLayout cl, ClassMapping owner,
            String member) {
        String cellKey = "i:" + member;
        Cell existing = cl.cells.get(cellKey);
        if (existing != null) {
            throw new IllegalStateException("--carrier-slot " + owner.canonicalName + ":" + member
                    + " collides with an existing shadow cell of that class");
        }
        Cell cell = new Cell(owner.canonicalName, cellKey, false, 4);
        cell.memberName = member;
        cell.carrier = true;
        cl.cells.put(cellKey, cell);
    }

    /** Stable constant name for a cell: hash of owner class + cell key (get/set pairs share it). */
    private static String nameOf(LayoutModel layout, Cell cell) {        if (cell.constName != null) {
            return cell.constName;
        }
        String name = "S_" + String.format("%08X", hash32(cell.ownerCanonical + "#" + cell.key));
        String base = name;
        int n = 2;
        while (layout.usedConstNames.contains(name)) {
            name = base + "_" + n;
            n++;
        }
        layout.usedConstNames.add(name);
        cell.constName = name;
        return name;
    }

    private static Cell instanceCell(LayoutModel layout, ClassMapping c, String suffix) {
        ClassLayout cl = layout.instance.get(c.canonicalName);
        return cl == null ? null : cl.cells.get("i:" + suffix);
    }

    private static Cell staticCell(LayoutModel layout, ClassMapping c, String suffix) {
        return layout.staticCells.get(c.canonicalName + "#s:" + suffix);
    }

    /**
     * Every instance reference slot that belongs to one shadow object of class {@code c}:
     * the generated superclass cells (their offsets are the object's storage prefix) followed
     * by the class's own cells, ascending by offset.  Used to emit the per-class
     * {@code REF_SLOTS} table that ShadowBase releases when the object is freed, so a strong
     * Java reference never outlives the C++ object that points at it.
     */
    private static List<Cell> classRefSlots(MappingSet set, LayoutModel layout, ClassMapping c) {
        List<ClassMapping> chain = new ArrayList<ClassMapping>();
        Set<String> visited = new HashSet<String>();
        ClassMapping cur = c;
        while (cur != null && visited.add(cur.canonicalName)) {
            chain.add(cur);
            cur = cur.superName == null ? null : set.byPrimaryName(cur.superName);
        }
        Collections.reverse(chain); // ancestors first: their storage is the object's prefix
        List<Cell> out = new ArrayList<Cell>();
        for (ClassMapping owner : chain) {
            ClassLayout cl = layout.instance.get(owner.canonicalName);
            if (cl == null) {
                continue;
            }
            List<Cell> refs = new ArrayList<Cell>();
            for (Cell cell : cl.cells.values()) {
                if (cell.isRef) {
                    refs.add(cell);
                }
            }
            refs.sort(new Comparator<Cell>() {
                public int compare(Cell a, Cell b) {
                    return a.offset != b.offset ? a.offset - b.offset : a.key.compareTo(b.key);
                }
            });
            out.addAll(refs);
        }
        return out;
    }

    private static String slotRef(LayoutModel layout, Cell cell, Map<String, Integer> slotChunkOf,
            ClassMapping owner) {
        if (cell == null) {
            throw new IllegalStateException("shadow: missing layout cell for " + owner.canonicalName);
        }
        Integer chunk = slotChunkOf.get(cell.constName);
        return SHADOW_PKG + ".ShadowSlots" + (chunk == null ? 0 : chunk) + "." + cell.constName;
    }

    private static String accessorSuffix(String name, String category) {
        String[] prefixes = category.equals("B") ? new String[] { "set" }
                : new String[] { "get", "is", "has", "should", "can" };
        for (String p : prefixes) {
            if (!name.startsWith(p) || name.length() <= p.length()) {
                continue;
            }
            char ch = name.charAt(p.length());
            if (Character.isUpperCase(ch) || Character.isDigit(ch) || ch == '_') {
                return lowerFirst(name.substring(p.length()));
            }
        }
        return null;
    }

    private static String lowerFirst(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        char ch = s.charAt(0);
        return Character.isUpperCase(ch) ? Character.toLowerCase(ch) + s.substring(1) : s;
    }

    /** Storage width in bytes; anything that is not a primitive is a reference slot (8 bytes). */
    private static int widthOf(String type) {
        if (type == null) {
            return 8;
        }
        if (type.equals("boolean") || type.equals("byte")) {
            return 1;
        }
        if (type.equals("char") || type.equals("short")) {
            return 2;
        }
        if (type.equals("int") || type.equals("float")) {
            return 4;
        }
        if (type.equals("long") || type.equals("double")) {
            return 8;
        }
        return 8;
    }

    private static int alignUp(int value, int width) {
        return (value + width - 1) & ~(width - 1);
    }

    private static int hash32(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= (h >>> 32);
        return (int) (h & 0x7fffffffL);
    }

    // ------------------------------------------------------------------ class file enrichment

    private static final class EnrichStats {
        int enrichedClasses;
        int staticMethods;
        int staticFields;
        int hierarchyEntries;
        int fieldsTotal;
        int fieldsRecovered;
        int fieldsFallback;
    }

    /**
     * Enrich the namespace-agnostic model from a real class file index.
     *
     * <p>{@code ns} selects which mapping namespace the jar's class/member names match: for the
     * official (obfuscated) server jar this is the {@code obf} namespace (index 0), which lets the
     * generator recover the field descriptors that Forge TSRG2 mappings do not carry.</p>
     */
    private static EnrichStats enrichFromClassFiles(MappingSet set, Path jar, int ns) throws IOException {
        ClassFileIndex index = ClassFileIndex.read(jar);
        EnrichStats st = new EnrichStats();
        for (ClassMapping c : set.classes) {
            String mappedName = c.name(ns);
            if (mappedName == null) {
                continue;
            }
            String binary = mappedName.replace('/', '.');
            ClassFileIndex.Info info = index.get(binary);
            if (info == null) {
                continue;
            }
            st.enrichedClasses++;
            c.indexed = true;
            c.access = info.access;
            c.isInterface = info.isInterface();
            c.isEnum = info.isEnum();
            if (info.isEnum()) {
                final List<String> realEnumCtors = new ArrayList<String>();
                for (Map.Entry<String, Integer> ctorEntry : info.constructors.entrySet()) {
                    final Integer ctorAccess = ctorEntry.getValue();
                    if (ctorAccess != null
                            && (ctorAccess.intValue() & ClassFileIndex.ACC_SYNTHETIC) == 0) {
                        realEnumCtors.add(ctorEntry.getKey());
                    }
                }
                ENUM_CTORS.put(c.canonicalName, realEnumCtors);
            }
            c.deprecated = c.deprecated || info.deprecated;
            if (!info.typeParameters.isEmpty()) {
                c.typeParameters.clear();
                c.typeParameters.addAll(info.typeParameters);
            }
            if (info.superName != null && !info.superName.equals("java/lang/Object")) {
                ClassMapping sup = set.byName(ns, info.superName);
                if (sup != null) {
                    c.superName = sup.canonicalName;
                } else if (c.superName == null) {
                    // external superclass (e.g. java/lang/Exception): keep raw name so the
                    // generator can detect Throwable-derived classes for exception rewriting.
                    c.superName = info.superName;
                    st.hierarchyEntries++;
                }
            }
            if (!info.interfaces.isEmpty()) {
                c.interfaces.clear();
                for (String itf : info.interfaces) {
                    ClassMapping im = set.byName(ns, itf);
                    if (im != null) {
                        c.interfaces.add(im.canonicalName);
                        st.hierarchyEntries++;
                    }
                }
            }
            for (MethodMapping m : c.methods) {
                String name = m.name(ns);
                if (name == null) {
                    continue;
                }
                String desc;
                if (m.desc0 != null && !m.desc0.isEmpty()) {
                    desc = ns == 0 ? m.desc0 : set.remapDesc(m.desc0, 0, ns);
                } else {
                    desc = m.canonicalDesc;
                }
                if (desc == null || desc.isEmpty()) {
                    continue;
                }
                Integer flags = index.methodFlags(binary, name, desc);
                if (flags != null) {
                    m.access = flags;
                    m.isStatic = (flags & ClassFileIndex.ACC_STATIC) != 0;
                    m.synthetic = (flags & (ClassFileIndex.ACC_SYNTHETIC | ClassFileIndex.ACC_BRIDGE)) != 0;
                    if (m.isStatic) {
                        st.staticMethods++;
                    }
                }
            }
            for (FieldMapping f : c.fields) {
                String name = f.name(ns);
                if (name == null) {
                    continue;
                }
                st.fieldsTotal++;
                String fileDesc = index.fieldDescriptor(binary, name);
                if (fileDesc != null && !fileDesc.isEmpty()) {
                    if (f.desc0 == null || f.desc0.isEmpty()) {
                        f.desc0 = ns == 0 ? fileDesc : set.remapDesc(fileDesc, ns, 0);
                        f.recoveredDesc = fileDesc;
                        f.descFromClassFile = true;
                        st.fieldsRecovered++;
                    }
                } else if (f.desc0 == null || f.desc0.isEmpty()) {
                    st.fieldsFallback++;
                }
                Integer flags = index.fieldFlags(binary, name);
                if (flags != null) {
                    f.access = flags;
                    f.isStatic = (flags & ClassFileIndex.ACC_STATIC) != 0;
                    if (f.isStatic) {
                        st.staticFields++;
                    }
                }
            }
            if (info.isEnum()) {
                // Server declaration order (linked class-file order) == ordinal order.  Only the
                // ACC_ENUM constant fields of this enum's own type are ordinals; $VALUES is an
                // array and is filtered by its descriptor.
                c.enumConstantOrder.clear();
                final String selfDesc = "L" + mappedName + ";";
                for (Map.Entry<String, Integer> fieldInfo : info.fieldFlags.entrySet()) {
                    if ((fieldInfo.getValue() & ClassFileIndex.ACC_ENUM) == 0) {
                        continue;
                    }
                    final String fieldDesc = info.fieldDescs.get(fieldInfo.getKey());
                    if (fieldDesc == null || !fieldDesc.equals(selfDesc)) {
                        continue;
                    }
                    for (FieldMapping f : c.fields) {
                        if (fieldInfo.getKey().equals(f.name(ns))) {
                            c.enumConstantOrder.add(f);
                            break;
                        }
                    }
                }
            }
        }
        System.out.println("[gen] classfile index: " + jar + "  match-namespace=" + set.label(ns)
                + " (" + set.role(ns) + ")"
                + "  parsed=" + index.parsedClasses + " failed=" + index.failedClasses
                + "  mapped-classes-enriched=" + st.enrichedClasses
                + "  static-methods=" + st.staticMethods + " static-fields=" + st.staticFields
                + "  hierarchy-entries=" + st.hierarchyEntries);
        return st;
    }

    /** TSV evidence: mapping had no field descriptor, bytecode did. */
    /** True when the class is {@code net.minecraft.world.item.Item} or one of its subclasses. */
    private static boolean isItemHierarchy(MappingSet set, ClassMapping c) {
        ClassMapping cur = c;
        int guard = 0;
        while (cur != null && guard++ < 32) {
            if ("net/minecraft/world/item/Item".equals(cur.canonicalName)) {
                return true;
            }
            cur = cur.superName == null ? null : set.byPrimaryName(cur.superName);
        }
        return false;
    }

    private static void writeFieldReport(Path file, MappingSet set, List<Integer> outNs, int limit) throws IOException {
        List<Integer> allNs = new ArrayList<Integer>();
        for (int ns = 0; ns < set.nsCount(); ns++) {
            allNs.add(ns);
        }
        outNs = allNs;
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# field type recovery: mapping file carried no field descriptor (Forge TSRG2 joined.tsrg)\n");
        sb.append("# class(primary)\tfield(primary)\tclassfile(obf) descriptor");
        for (Integer ns : outNs) {
            sb.append('\t').append(set.label(ns)).append(" type");
        }
        sb.append('\n');
        int n = 0;
        for (ClassMapping c : set.classes) {
            for (FieldMapping f : c.fields) {
                if (!f.descFromClassFile) {
                    continue;
                }
                if (n >= limit) {
                    break;
                }
                sb.append(c.canonicalName).append('#').append(f.primaryName())
                        .append('\t').append(f.recoveredDesc);
                for (Integer ns : outNs) {
                    sb.append('\t').append(set.fieldTypeText(f, ns));
                }
                sb.append('\n');
                n++;
            }
            if (n >= limit) {
                break;
            }
        }
        int total = 0;
        for (ClassMapping c : set.classes) {
            for (FieldMapping f : c.fields) {
                if (f.descFromClassFile) {
                    total++;
                }
            }
        }
        sb.append("# recovered in total: ").append(total).append('\n');
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ emission

    private static void emitTopLevel(MappingSet set, ClassMapping topClass, List<ClassMapping> members,
            int ns, Path root, Set<String> generated, Map<String, Integer> chunkOf, Stats stats,
            boolean emitHierarchy, Map<String, Set<String>> ownSignatures,
            Map<String, Map<String, String>> accessorPlan, LayoutModel layout,
            Map<String, MethodDispatch> methodDispatch) throws IOException {
        // group nested classes under their direct parent, using the TARGET namespace names
        Map<String, List<ClassMapping>> children = new HashMap<String, List<ClassMapping>>();
        List<ClassMapping> orphanNested = new ArrayList<ClassMapping>();
        Set<String> targetNames = new HashSet<String>();
        for (ClassMapping c : members) {
            String n = c.name(ns);
            if (n != null) {
                targetNames.add(n);
            }
        }
        for (ClassMapping c : members) {
            if (c == topClass) {
                continue;
            }
            String parent = parentNameInNs(set, c, ns);
            if (parent != null && targetNames.contains(parent)) {
                List<ClassMapping> list = children.get(parent);
                if (list == null) {
                    list = new ArrayList<ClassMapping>();
                    children.put(parent, list);
                }
                list.add(c);
            } else {
                orphanNested.add(c);
            }
        }
        Comparator<ClassMapping> cmp = new Comparator<ClassMapping>() {
            public int compare(ClassMapping a, ClassMapping b) {
                String na = a.name(ns);
                String nb = b.name(ns);
                return (na == null ? "" : na).compareTo(nb == null ? "" : nb);
            }
        };
        for (List<ClassMapping> list : children.values()) {
            list.sort(cmp);
        }
        orphanNested.sort(cmp);

        String targetName = topClass.name(ns);
        String pkg = packageOf(targetName);
        String simple = emittedSimpleName(targetName);
        Path dir = pkg.isEmpty() ? root : root.resolve(pkg.replace('/', '/'));
        Files.createDirectories(dir);
        Path file = dir.resolve(safeFileName(simple) + ".java");

        StringBuilder sb = new StringBuilder(16384);
        sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        sb.append("// shadow namespace: ").append(set.label(ns)).append(" (").append(set.role(ns)).append(")")
                .append("; canonical mapping namespace: ").append(set.label(set.primaryNs)).append('\n');
        sb.append("// Mixin contract: shadow methods are injectable by Mixin; bodies are one-statement thin stubs.\n");
        if (!pkg.isEmpty()) {
            sb.append("package ").append(pkg.replace('/', '.')).append(";\n\n");
        }
        emitClass(set, topClass, ns, sb, 0, false, children, orphanNested, generated, chunkOf, stats,
                ownSignatures, accessorPlan, emitHierarchy, layout, methodDispatch);
        Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8));
        stats.files++;
        stats.classes++;
        for (ClassMapping c : members) {
            if (c != topClass) {
                stats.classes++;
            }
        }
    }

    private static void emitClass(MappingSet set, ClassMapping c, int ns, StringBuilder sb, int indent,
            boolean nested, Map<String, List<ClassMapping>> children, List<ClassMapping> orphanNested,
            Set<String> generated, Map<String, Integer> chunkOf, Stats stats,
            Map<String, Set<String>> ownSignatures, Map<String, Map<String, String>> accessorPlan,
            boolean emitHierarchy, LayoutModel layout, Map<String, MethodDispatch> methodDispatch) {
        String targetName = c.name(ns);
        String simple = emittedSimpleName(targetName);
        // Fully qualified emitted source name for self-references (static factory return type,
        // `new`, singleton).  The short name is unsafe inside a nested class whose superclass
        // chain declares a member type with the same simple name (e.g. an anonymous `_1` in an
        // ancestor): javac then resolves the short name to the inherited member type instead of
        // the class itself and rejects `shadowOf` as an incompatible static-method hide.
        String selfSourceName = MappingSet.safeSourceName(targetName);
        String pad = padding(indent);
        Map<String, String> classAccessorPlan = accessorPlan.get(c.canonicalName);
        if (c.deprecated) {
            sb.append(pad).append("@Deprecated\n");
        }
        boolean isInterface = c.isInterface();
        // An enum-bridged class is emitted as a REAL Java enum: the constants carry the server
        // enum's ordinal order, so a constant can cross the dispatch ABI as an int and a returned
        // ordinal is restored to the very same Java constant.  No shadow object is allocated.
        boolean enumShell = !isInterface && isEnumBridged(c.canonicalName);
        List<FieldMapping> enumConstants = enumShell ? enumConstantFields(c) : null;
        if (enumShell && enumConstants.isEmpty()) {
            throw new IllegalStateException("enum bridge " + c.canonicalName + " has no enum "
                    + "constants in the class file index (missing --classfile-index?)");
        }
        sb.append(pad).append("public ");
        if (nested && !enumShell) {
            sb.append("static ");
        }
        // These two types carry no shadow state. Keep the exact Netty parent (not just
        // RuntimeException) and both marker interfaces so catch and ATHROW agree at run time.
        if (emitHierarchy && (("net/minecraft/class_10941".equals(targetName)
                && "net/minecraft/network/SkipPacketDecoderException".equals(c.canonicalName))
                || ("net/minecraft/class_2548".equals(targetName)
                && "net/minecraft/network/SkipPacketEncoderException".equals(c.canonicalName)))) {
            sb.append("class ").append(simple).append(" extends io.netty.handler.codec.")
                    .append(targetName.endsWith("10941") ? "DecoderException" : "EncoderException")
                    .append(" implements net.minecraft.class_9136.class_10944, net.minecraft.class_10942 {\n")
                    .append("    public ").append(simple).append("(String message) { super(message); }\n")
                    .append("    public ").append(simple).append("(Throwable cause) { super(cause); }\n}\n");
            return;
        }
        sb.append(isInterface ? "interface " : (enumShell ? "enum " : "class ")).append(simple);
        if (!enumShell && !c.typeParameters.isEmpty()) {
            // Mirror the real class's type-parameter arity: mods that reify generic vanilla types
            // by reflection (e.g. bigglobe's AutoCodec calling ReifiedType.parameterize(Registry
            // .class, ...)) check Class.getTypeParameters(). Bounds are left out on purpose - the
            // generated bodies are erased and raw <T,...> keeps the emitted source compiling.
            sb.append('<').append(String.join(", ", c.typeParameters)).append('>');
        }
        if (!enumShell) {
            sb.append(hierarchyClause(set, c, ns, isInterface, generated, stats, emitHierarchy));
        } else {
            // A real Java enum implicitly extends java.lang.Enum and cannot extend ShadowBase;
            // keep the generated interfaces it implements (e.g. StringRepresentable) so mods
            // assigning/casting the enum to those interfaces keep working.
            sb.append(enumImplementsClause(set, c, ns, generated, stats, emitHierarchy));
        }
        sb.append(" {\n");

        // ---- enum-bridged constants: declaration order == server ordinal order ----------------
        if (enumShell) {
            boolean operations = emitHierarchy && "net/minecraft/class_1322$class_1323".equals(targetName);
            boolean mobCategories = emitHierarchy && "net/minecraft/class_1311".equals(targetName)
                    && "net/minecraft/world/entity/MobCategory".equals(c.canonicalName);
            final EnumShellPlan enumPlan = (operations || mobCategories) ? null
                    : enumShellCtorPlan(c, set, ns);
            for (int i = 0; i < enumConstants.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                if (i > 0 && i % 4 == 0) {
                    sb.append('\n').append(pad).append("    ");
                }
                sb.append(sanitizeIdent(enumConstants.get(i).name(ns)));
                if (operations) {
                    sb.append(switch (enumConstants.get(i).name(ns)) {
                        case "field_6328" -> "(\"add_value\", 0)";
                        case "field_6330" -> "(\"add_multiplied_base\", 1)";
                        case "field_6331" -> "(\"add_multiplied_total\", 2)";
                        default -> throw new IllegalStateException("unexpected AttributeModifier.Operation");
                    });
                }
                if (mobCategories) {
                    // MobCategory 1.21.11: constructor shape is also the @Shadow contract
                    // for extensions. Key by field, not by an assumed declaration order.
                    sb.append(switch (enumConstants.get(i).name(ns)) {
                        case "field_6302" -> "(\"monster\", 70, false, false, 128)";
                        case "field_6294" -> "(\"creature\", 10, true, true, 128)";
                        case "field_6303" -> "(\"ambient\", 15, true, false, 128)";
                        case "field_34447" -> "(\"axolotls\", 5, true, false, 128)";
                        case "field_30092" -> "(\"underground_water_creature\", 5, true, false, 128)";
                        case "field_6300" -> "(\"water_creature\", 5, true, false, 128)";
                        case "field_24460" -> "(\"water_ambient\", 20, true, false, 64)";
                        case "field_17715" -> "(\"misc\", -1, true, true, 128)";
                        default -> throw new IllegalStateException("unexpected MobCategory field: " + enumConstants.get(i).name(ns));
                    });
                }
                if (enumPlan != null) {
                    sb.append(enumPlan.argumentsFor(enumConstants.get(i).primaryName()));
                }
                stats.fields++;
            }
            sb.append(";\n\n");
            if (operations) {
                sb.append(pad).append("    private class_1323(String name, int id) { field_45743 = name; field_6329 = id; }\n");
            }
            if (mobCategories) {
                sb.append(pad).append("    private class_1311(String name, int max, boolean friendly, boolean persistent, int distance) {\n");
                sb.append(pad).append("        field_6304 = name; field_6297 = max; field_6298 = friendly; field_6295 = persistent;\n");
                sb.append(pad).append("        field_24461 = 32; field_24462 = distance;\n");
                sb.append(pad).append("    }\n");
            }
            if (enumPlan != null) {
                // 真实枚举构造器（去掉 javac 合成的 name/ordinal 前缀）：Fabric-ASM 枚举扩展生成的
                // 常量子类会调用 super(name, ordinal, args...)，且枚举常量用真实参数构造。
                sb.append(pad).append("    ").append(enumPlan.constructorSource(simple)).append('\n');
            }
            sb.append(pad).append("    /**\n");
            sb.append(pad).append("     * Restore an enum constant from its ordinal (the dispatch ABI\n");
            sb.append(pad).append("     * carries bridged enum values as int ordinals in both directions).\n");
            sb.append(pad).append("     */\n");
            sb.append(pad).append("    public static ").append(selfSourceName)
                    .append(" shadowFromOrdinal(int ordinal) {\n");
            sb.append(pad).append("        ").append(selfSourceName).append("[] values = values();\n");
            sb.append(pad).append("        if (ordinal < 0 || ordinal >= values.length) {\n");
            sb.append(pad).append("            throw new IllegalArgumentException(\"shadow: \" + ordinal\n");
            sb.append(pad).append("                    + \" is not a ").append(c.canonicalName)
                    .append(" ordinal (0..\" + (values.length - 1)\n");
            sb.append(pad).append("                    + \"); missing: an enum-bridged constant "
                    + "of this dispatch table generation\");\n");
            sb.append(pad).append("        }\n");
            sb.append(pad).append("        return values[ordinal];\n");
            sb.append(pad).append("    }\n\n");
        }

        if (emitHierarchy && "net/minecraft/class_5242".equals(targetName)
                && "net/minecraft/commands/arguments/UuidArgument".equals(c.canonicalName)) {
            sb.append(pad).append("    @Override public java.util.UUID parse(com.mojang.brigadier.StringReader reader) throws com.mojang.brigadier.exceptions.CommandSyntaxException { return method_27644(reader); }\n");
        } else if (emitHierarchy && "net/minecraft/class_9329".equals(targetName)) {
            sb.append(pad).append("    @Override public boolean test(net.minecraft.class_9473 getter) { return method_57868(getter); }\n");
        } else if (emitHierarchy && "net/minecraft/class_2960".equals(targetName)
                && "net/minecraft/resources/Identifier".equals(c.canonicalName)) {
            sb.append(pad).append("    @Override public int compareTo(net.minecraft.class_2960 rhs) { return this.method_12833(rhs); }\n");
        } else if (emitHierarchy && targetName.startsWith("net/minecraft/class_")
                && c.canonicalName.startsWith("net/minecraft/world/level/levelgen/blockpredicates/")) {
            if ("net/minecraft/class_6646".equals(targetName)) {
                // Abstract in vanilla. Generated abstract bases are instantiable, so fail loudly
                // unless the subclass supplies the actual server test method below.
                sb.append(pad).append("    @Override default boolean test(net.minecraft.class_5281 level, net.minecraft.class_2338 pos) { throw new UnsupportedOperationException(\"Missing worldgen predicate: \" + getClass()); }\n");
            } else {
                for (MethodMapping m : c.methods) {
                    if (!m.synthetic && "test".equals(m.primaryName())
                            && "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/core/BlockPos;)Z".equals(m.canonicalDesc)) {
                        sb.append(pad).append("    @Override public boolean test(net.minecraft.class_5281 level, net.minecraft.class_2338 pos) { return this.")
                                .append(m.name(ns)).append("(level, pos); }\n");
                    }
                }
            }
        }

        // ---- shadow object constructors
        // `new X()` allocates the C++ shadow object once (a single JNI call); the
        // protected (int) constructor is what subclass constructors chain to.  The
        // protected (long) constructor wraps a pointer the C++ side already allocated
        // (reference return of a C-category dispatch): ShadowBase takes ownership, so
        // shadowRelease()/the GC cleaner frees it exactly like a normal allocation.
        if (!isInterface && !enumShell) {
            ClassLayout cl = layout.instance.get(c.canonicalName);
            int instanceBytes = cl == null ? 8 : cl.instanceBytes;
            List<CtorSpec> planCtors = CTOR_PLAN.get(c.name(ns));
            // Classes with a real single-param (int)/(long) ctor (ColorRGBA(int rgba),
            // Weapon(int), BlockPos(long packed), ...) would collide with the shadow
            // allocation ctors (int shadowBytes)/(long existingPtr): disambiguate those to
            // (int shadowBytes, boolean alloc)/(long existingPtr, boolean wrap) so the REAL
            // ctor keeps its public signature and is callable by mods.
            final boolean hasIntReal = planHasSingleParamCtor(planCtors, "int");
            final boolean hasLongReal = planHasSingleParamCtor(planCtors, "long");
            boolean parentIntReal = false;
            boolean parentLongReal = false;
            if (c.superName != null && !"java/lang/Object".equals(c.superName)) {
                ClassMapping sup = set.byPrimaryName(c.superName);
                if (sup != null && generated.contains(sup.canonicalName)) {
                    List<CtorSpec> parentPlan = CTOR_PLAN.get(sup.name(ns));
                    parentIntReal = planHasSingleParamCtor(parentPlan, "int");
                    parentLongReal = planHasSingleParamCtor(parentPlan, "long");
                }
            }
            sb.append(pad).append("    public ").append(simple).append("() {\n");
            sb.append(pad).append("        super(").append(instanceBytes)
                    .append(parentIntReal ? ", true" : "").append(");\n");
            if ("net/minecraft/class_5132$class_5133".equals(targetName)) {
                sb.append(pad).append("        setField_23714(this.field_23714 = com.google.common.collect.ImmutableMap.builder());\n");
            } else if ("net/minecraft/class_3513".equals(targetName)) {
                sb.append(pad).append("        ShadowIds.init(this, 16);\n");
            } else if ("net/minecraft/class_9227".equals(targetName)) {
                sb.append(pad).append("        setField_49053(this.field_49053 = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>());\n");
                sb.append(pad).append("        this.field_49053.defaultReturnValue(-1);\n");
            } else if ("net/minecraft/class_176$class_177".equals(targetName)
                    && "net/minecraft/util/context/ContextKeySet$Builder".equals(c.canonicalName)) {
                sb.append(pad).append("        setField_1218(this.field_1218 = com.google.common.collect.Sets.newIdentityHashSet());\n");
                sb.append(pad).append("        setField_1217(this.field_1217 = com.google.common.collect.Sets.newIdentityHashSet());\n");
            } else if ("net/minecraft/class_9323$class_9324".equals(targetName)) {
                sb.append(pad).append("        setField_49587(this.field_49587 = new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap());\n");
            } else if ("net/minecraft/class_9463$class_9464$class_9465".equals(targetName)) {
                sb.append(pad).append("        setField_50148(this.field_50148 = (source, ignored) -> class_2315.method_10010(source, 0.7, new class_243(0, 0.1, 0)));\n");
                sb.append(pad).append("        setField_50149(this.field_50149 = 6.0F);\n");
                sb.append(pad).append("        setField_50150(this.field_50150 = 1.1F);\n");
                sb.append(pad).append("        setField_50151(this.field_50151 = java.util.OptionalInt.empty());\n");
            } else if ("net/minecraft/class_9329$class_9330".equals(targetName)) {
                sb.append(pad).append("        setField_49599(this.field_49599 = new java.util.ArrayList());\n");
            } else if ("net/minecraft/class_9326$class_9327".equals(targetName)) {
                sb.append(pad).append("        setField_49593(this.field_49593 = new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap());\n");
            } else if ("net/minecraft/class_1792$class_1793".equals(targetName)) {
                sb.append(pad).append("        setField_49265(this.field_49265 = class_9323.method_57827().method_57839(class_9334.field_49627));\n");
            } else if ("net/minecraft/class_10124$class_10125".equals(targetName)) {
                sb.append(pad).append("        setField_53774(this.field_53774 = 1.6F);\n");
                sb.append(pad).append("        setField_53775(this.field_53775 = net.minecraft.class_1839.field_8950);\n");
                sb.append(pad).append("        setField_53776(this.field_53776 = net.minecraft.class_3417.field_20614);\n");
                sb.append(pad).append("        setField_53777(this.field_53777 = true);\n");
                sb.append(pad).append("        setField_53778(this.field_53778 = new java.util.ArrayList());\n");
            }
            sb.append(pad).append("    }\n\n");
            sb.append(pad).append("    protected ").append(simple).append("(int shadowBytes");
            sb.append(hasIntReal ? ", boolean shadowAlloc" : "").append(") {\n");
            sb.append(pad).append("        super(shadowBytes")
                    .append(parentIntReal ? ", true" : "").append(");\n");
            sb.append(pad).append("    }\n\n");
            sb.append(pad).append("    /** Wrap an existing C++ shadow object (ownership transfers to this instance). */\n");
            sb.append(pad).append("    protected ").append(simple).append("(long existingPtr");
            sb.append(hasLongReal ? ", boolean shadowWrap" : "").append(") {\n");
            sb.append(pad).append("        super(existingPtr")
                    .append(parentLongReal ? ", true" : "").append(");\n");
            sb.append(pad).append("    }\n\n");
            sb.append(pad).append("    /** Wrap a C++ shadow object carried by a native dispatch (0 -> null). */\n");
            sb.append(pad).append("    public static ").append(selfSourceName).append(" shadowOf(long ptr) {\n");
            sb.append(pad).append("        return ptr == 0L ? null : new ").append(selfSourceName)
                    .append(hasLongReal ? "(ptr, true);\n" : "(ptr);\n");
            sb.append(pad).append("    }\n\n");
            // ---- real parameterized constructors (from server-jar bytecode plan) ----
            // Body = same allocation as the default ctor + direct parameter->field stores
            // observed in the real constructor bytecode (or inherited same-type field when
            // the real body only chains super(...)).  Derived/computed fields are NOT
            // reproduced; limitations are documented in docs/audits/2026-12-15-heavy-init-round2.md.
            if (planCtors != null) {
                for (CtorSpec spec : planCtors) {
                    sb.append(pad).append("    public ").append(simple).append("(");
                    for (int ci = 0; ci < spec.paramTypes.length; ci++) {
                        if (ci > 0) {
                            sb.append(", ");
                        }
                        sb.append(spec.paramTypes[ci]).append(" arg").append(ci);
                    }
                    sb.append(") {\n");
                    if ("net/minecraft/class_1293".equals(targetName) && spec.paramTypes.length < 7) {
                        String args = switch (spec.paramTypes.length) {
                            case 1 -> "net.minecraft.class_1293".equals(spec.paramTypes[0])
                                    ? "arg0.field_5896, arg0.field_5895, arg0.field_5893, arg0.field_5892, arg0.field_5890, arg0.field_5889, null"
                                    : "arg0, 0, 0";
                            case 2 -> "int".equals(spec.paramTypes[1]) ? "arg0, arg1, 0"
                                    : "arg0, arg1.comp_2293, arg1.comp_2292, arg1.comp_2294, arg1.comp_2295, arg1.comp_2296, ShadowEffects.hidden(arg0, arg1)";
                            case 3 -> "arg0, arg1, arg2, false, true";
                            case 5 -> "arg0, arg1, arg2, arg3, arg4, arg4";
                            case 6 -> "arg0, arg1, arg2, arg3, arg4, arg5, null";
                            default -> throw new IllegalStateException("unexpected MobEffectInstance constructor");
                        };
                        sb.append(pad).append("        this(").append(args).append(");\n")
                                .append(pad).append("    }\n\n");
                        continue;
                    }
                    // The short overloads delegate. Replaying only their direct putfields loses the hit and level.
                    if ("net/minecraft/class_3965".equals(targetName) && spec.paramTypes.length < 6) {
                        sb.append(pad).append("        this(false, arg0, arg1, arg2, arg3, ")
                                .append(spec.paramTypes.length == 5 ? "arg4" : "false").append(");\n")
                                .append(pad).append("    }\n\n");
                        continue;
                    }
                    if ("net/minecraft/class_1838".equals(targetName) && spec.paramTypes.length == 3) {
                        sb.append(pad).append("        this(arg0.method_73183(), arg0, arg1, arg0.method_5998(arg1), arg2);\n")
                                .append(pad).append("    }\n\n");
                        continue;
                    }
                    sb.append(pad).append("        super(").append(instanceBytes)
                            .append(parentIntReal ? ", true" : "").append(");\n");
                    for (String assign : spec.assigns) {
                        if (assign.isEmpty()) {
                            continue;
                        }
                        int eq = assign.indexOf('=');
                        if (eq <= 0) {
                            continue;
                        }
                        sb.append(pad).append("        this.").append(assign.substring(0, eq))
                                .append(" = ").append(assign.substring(eq + 1)).append(";\n");
                        final String sync = ctorSlotSync(c, assign);
                        if (sync != null) {
                            sb.append(pad).append("        ").append(sync).append("\n");
                        }
                    }
                    // These constructors derive fields and validate values, not just store arguments.
                    switch (targetName) {
                        case "net/minecraft/class_3965" -> sb.append(pad).append("        setField_1329(this.field_1329 = arg1);\n");
                        case "net/minecraft/class_3513" -> {
                            if (spec.paramTypes.length == 1) sb.append(pad).append("        ShadowIds.init(this, arg0);\n");
                        }
                        case "net/minecraft/class_2379" -> {
                            for (int i = 0; i < 3; ++i) {
                                String name = Integer.toString(3776 + i);
                                sb.append(pad).append("        setComp_").append(name).append("(this.comp_").append(name)
                                        .append(" = Float.isFinite(arg").append(i).append(") ? arg").append(i).append(" % 360.0F : 0.0F);\n");
                            }
                        }
                        case "net/minecraft/class_2965" -> {
                            sb.append(pad).append("        if (!(arg0 instanceof class_9463 item)) throw new IllegalArgumentException(\"Expected ProjectileItem\");\n");
                            sb.append(pad).append("        setField_50243(this.field_50243 = item);\n");
                            sb.append(pad).append("        setField_50244(this.field_50244 = item.method_58653());\n");
                        }
                        case "net/minecraft/class_1914", "net/minecraft/class_9306",
                             "net/minecraft/class_3853$class_4161", "net/minecraft/class_3853$class_4164",
                             "net/minecraft/class_3853$class_4165", "net/minecraft/class_3853$class_4166" -> {
                            sb.append(pad).append("        ShadowTrades.init(this");
                            for (int i = 0; i < spec.paramTypes.length; ++i) sb.append(", arg").append(i);
                            sb.append(");\n");
                        }
                        case "net/minecraft/class_9329" -> sb.append(pad).append("        setField_49598(this.field_49598 = java.util.List.copyOf(arg0));\n");
                        case "net/minecraft/class_4481" -> sb.append(pad).append("        ShadowBlockItems.hive(this, null);\n");
                        case "net/minecraft/class_1826" -> sb.append(pad).append("        ShadowEggs.init(this, arg0);\n");
                        case "net/minecraft/class_11580" -> sb.append(pad).append("        setField_61362(arg0); setField_61363(this.field_61363 = ShadowEggs.stripId(arg1));\n");
                        case "net/minecraft/class_2487" -> sb.append(pad).append("        setField_11515(this.field_11515);\n");
                        case "net/minecraft/class_1324", "net/minecraft/class_5131" -> sb.append(pad).append("        ShadowAttributes.init(this);\n");
                        case "net/minecraft/class_5132" -> sb.append(pad).append("        setField_23713(this.field_23713);\n");
                        case "net/minecraft/class_1291", "net/minecraft/class_1289" -> {
                            sb.append(pad).append("        ShadowEffects.effect(this, arg0, arg1);\n");
                            if (spec.paramTypes.length == 3) sb.append(pad).append("        setField_49790(this.field_49790 = effect -> arg2);\n");
                        }
                        case "net/minecraft/class_1293" -> {
                            sb.append(pad).append("        setField_5893(this.field_5893 = Math.clamp(arg2, 0, 255));\n");
                            sb.append(pad).append("        setField_47739(this.field_47739 = new class_9063());\n");
                        }
                        case "net/minecraft/class_1842" -> sb.append(pad).append("        setField_8955(this.field_8955 = java.util.List.of(arg1));\n");
                        case "net/minecraft/class_4158" -> sb.append(pad).append("        setComp_815(this.comp_815 = java.util.Set.copyOf(arg0)); setComp_816(arg1); setComp_817(arg2);\n");
                        case "net/minecraft/class_2689$class_2690" -> sb.append(pad).append("        setField_12318(arg0); setField_12319(this.field_12319 = new java.util.HashMap<>());\n");
                        case "net/minecraft/class_9298" -> sb.append(pad).append("        setComp_2416(this.comp_2416 = arg0);\n");
                        case "net/minecraft/class_9298$class_8751" -> sb.append(pad).append("        setComp_1838(this.comp_1838 = arg0); setComp_1839(this.comp_1839 = arg1);\n");
                    }
                    if ("net/minecraft/class_2348".equals(targetName)) {
                        // DefaultedMappedRegistry(String defaultKey, ResourceKey<? extends Registry<T>> key,
                        // Lifecycle, boolean): the real body chains super(key, lifecycle, intrusive) and
                        // stores Identifier.parse(defaultKey). Without the key the registry is unusable
                        // (FabricRegistryBuilder.buildAndRegister -> RegistryAttributeHolder.get(key)
                        // does computeIfAbsent(null) and throws NullPointerException).
                        sb.append(pad).append("        this.field_41126 = arg1;\n");
                        sb.append(pad).append("        this.setField_41126(arg1);\n");
                        sb.append(pad).append("        this.field_26732 = arg2;\n");
                        sb.append(pad).append("        this.setField_26732(arg2);\n");
                        sb.append(pad).append("        this.field_11014 = net.minecraft.class_2960.method_12829(arg0);\n");
                        sb.append(pad).append("        this.setField_11014(this.field_11014);\n");
                        sb.append(pad).append("        if (this.field_11014 == null) throw new IllegalArgumentException(\"Invalid default key: \" + arg0);\n");
                    }
                    if ("net/minecraft/class_1799".equals(targetName) && "net/minecraft/world/item/ItemStack".equals(c.canonicalName)) {
                        int argc = spec.paramTypes.length;
                        boolean empty = "java.lang.Void".equals(spec.paramTypes[0]);
                        sb.append(pad).append("        ShadowStacks.init(this, arg0, ")
                                .append(argc > 1 ? "arg1" : empty ? "0" : "1").append(", ")
                                .append(argc > 2 ? "arg2" : "null").append(");\n");
                    } else if ("net/minecraft/class_1792".equals(targetName) && "net/minecraft/world/item/Item".equals(c.canonicalName)) {
                        sb.append(pad).append("        ShadowStacks.initItem(this, arg0);\n");
                    } else if ("net/minecraft/class_176".equals(targetName) && "net/minecraft/util/context/ContextKeySet".equals(c.canonicalName)) {
                        sb.append(pad).append("        this.setField_1216(this.field_1216 = java.util.Set.copyOf(arg0));\n");
                        sb.append(pad).append("        this.setField_54892(this.field_54892 = java.util.Set.copyOf(com.google.common.collect.Sets.union(arg0, arg1)));\n");
                    } else if ("net/minecraft/class_9335".equals(targetName)) {
                        sb.append(pad).append("        ShadowComponents.init(this, arg0);\n");
                    } else if ("net/minecraft/class_2338".equals(targetName) && "net/minecraft/core/BlockPos".equals(c.canonicalName)) {
                        // This invokes the storage-allocating superclass overload, not Vec3i(x,y,z).
                        String[] from = spec.paramTypes.length == 1
                                ? new String[] { "arg0.method_10263()", "arg0.method_10264()", "arg0.method_10260()" }
                                : new String[] { "arg0", "arg1", "arg2" };
                        for (int i = 0; i < 3; ++i) {
                            sb.append(pad).append("        this.setField_").append(11175 - i)
                                    .append("(this.field_").append(11175 - i).append(" = ").append(from[i]).append(");\n");
                        }
                    } else if ("net/minecraft/class_238".equals(targetName) && "net/minecraft/world/phys/AABB".equals(c.canonicalName)) {
                        // All three real overloads normalize each axis, even on inverted input.
                        String[] pos = {"arg0.method_10263()", "arg0.method_10264()", "arg0.method_10260()"};
                        int[] high = {1320, 1325, 1324};
                        for (int i = 0; i < 3; ++i) {
                            String a = spec.paramTypes.length == 1 ? pos[i] : spec.paramTypes.length == 2
                                    ? "arg0.field_" + (1352 - i) : "arg" + i;
                            String b = spec.paramTypes.length == 1 ? pos[i] + " + 1.0" : spec.paramTypes.length == 2
                                    ? "arg1.field_" + (1352 - i) : "arg" + (i + 3);
                            int low = 1323 - i;
                            sb.append(pad).append("        this.setField_").append(low).append("(this.field_").append(low)
                                    .append(" = Math.min(").append(a).append(", ").append(b).append("));\n");
                            sb.append(pad).append("        this.setField_").append(high[i]).append("(this.field_").append(high[i])
                                    .append(" = Math.max(").append(a).append(", ").append(b).append("));\n");
                        }
                    } else if ("net/minecraft/class_1329".equals(targetName) || "net/minecraft/class_1320".equals(targetName)) {
                        // RangedAttribute allocates via super(bytes), bypassing Attribute(String, double).
                        sb.append(pad).append("        this.setField_23699(this.field_23699 = arg0);\n");
                        sb.append(pad).append("        this.setField_23697(this.field_23697 = arg1);\n");
                        sb.append(pad).append("        this.setField_51884(this.field_51884 = net.minecraft.class_1320.class_9764.field_51885);\n");
                        if (spec.paramTypes.length == 4) {
                            sb.append(pad).append("        if (arg2 > arg3 || arg1 < arg2 || arg1 > arg3) throw new IllegalArgumentException(\"Invalid ranged attribute: \" + arg0);\n");
                            sb.append(pad).append("        this.setField_6353(this.field_6353 = arg2);\n");
                            sb.append(pad).append("        this.setField_6351(this.field_6351 = arg3);\n");
                        }
                    } else if ("net/minecraft/class_5483$class_1964".equals(targetName)) {
                        // SpawnerData rewrites parameter 0 before the putfield: MISC cannot spawn.
                        sb.append(pad).append("        this.setComp_3488(this.comp_3488 = arg0.method_5891() == net.minecraft.class_1311.field_17715 ? net.minecraft.class_1299.field_6093 : arg0);\n");
                    } else if ("net/minecraft/class_8548".equals(targetName) || "net/minecraft/class_8551".equals(targetName)) {
                        sb.append(pad).append("        this.setField_1246(this.field_1246 = arg0);\n");
                    } else if ("net/minecraft/class_85".equals(targetName)) {
                        sb.append(pad).append("        this.setField_988(this.field_988 = arg2);\n");
                    } else if ("net/minecraft/class_2370".equals(targetName) && spec.paramTypes.length == 2) {
                        sb.append(pad).append("        this.setField_41126(this.field_41126 = arg0);\n");
                        sb.append(pad).append("        this.setField_26732(this.field_26732 = arg1);\n");
                    } else if ("net/minecraft/class_6649".equals(targetName) || "net/minecraft/class_6650".equals(targetName)) {
                        sb.append(pad).append("        this.setField_35157(this.field_35157 = arg0);\n");
                        sb.append(pad).append("        this.setField_").append(targetName.endsWith("6649") ? "35063" : "35066").append("(arg1);\n");
                    } else if ("net/minecraft/class_6848".equals(targetName)) {
                        sb.append(pad).append("        this.setField_35157(this.field_35157 = arg0);\n");
                        sb.append(pad).append("        this.setField_36287(arg1);\n");
                    } else if ("net/minecraft/class_2754".equals(targetName) || "net/minecraft/class_2758".equals(targetName)) {
                        sb.append(pad).append("        net.minecraft.ShadowProperties.init(this, arg0, arg1, arg2);\n");
                    } else if ("net/minecraft/class_2746".equals(targetName)) {
                        sb.append(pad).append("        net.minecraft.ShadowProperties.init(this, arg0);\n");
                    } else if ("net/minecraft/class_2769$class_4933".equals(targetName)) {
                        sb.append(pad).append("        if (!arg0.method_11898().contains(arg1)) throw new IllegalArgumentException(\"Not a value of \" + arg0.method_11899() + \": \" + arg1);\n");
                    }
                    if ("net/minecraft/class_2248".equals(targetName)) {
                        // Run the actual mod override for direct Block(Properties) subclasses.
                        // Native registry wrappers use the no-argument / pointer constructors.
                        sb.append(pad).append("        ShadowBlockItems.initialize(this, null);\n");
                    }
                    // Item hierarchy: Item(Properties) and its subclasses derive descriptionId
                    // from the Properties argument (BigGlobeItems.register validates
                    // item.getDescriptionId() against Util.makeDescriptionId("item"/"block", id)).
                    // Subclass ctors call super(shadowBytes) directly and never run
                    // Item(Properties), so set field_8014 here for every Item subclass.
                    if (isItemHierarchy(set, c)) {
                        for (int pi = 0; pi < spec.paramTypes.length; ++pi) {
                            if ("net.minecraft.class_1792.class_1793".equals(spec.paramTypes[pi])) {
                                sb.append(pad).append("        setField_8014(this.field_8014 = "
                                        + "net.minecraft.ShadowItemBehaviour.effectiveDescriptionId(arg")
                                        .append(pi).append("));\n");
                                break;
                            }
                        }
                    }
                    sb.append(pad).append("    }\n\n");
                }
            }
            // Extra methods for classes whose real superclass is an external library type
            // (e.g. StringRepresentable$StringRepresentableCodec extends DFU MapCodec, so
            // MapCodec.fieldOf(String) is missing in the shadow tree; emit placeholder methods).
            // Synthetic bridges are not in the emitted mapping. Calls through Property<T>
            // must dispatch to the concrete overload just like javac's erased overrides.
            if ("net/minecraft/class_2754".equals(targetName)) {
                emitPropertyBridges(sb, pad, "Enum", "method_11846", "method_64221");
            } else if ("net/minecraft/class_2758".equals(targetName)) {
                emitPropertyBridges(sb, pad, "Integer", "method_11868", "method_64222");
            } else if ("net/minecraft/class_2746".equals(targetName)) {
                emitPropertyBridges(sb, pad, "Boolean", "method_11826", "method_64219");
            }
            if ("net/minecraft/class_2591".equals(targetName)
                    && "net/minecraft/world/level/block/entity/BlockEntityType".equals(c.canonicalName)) {
                // Fabric's supported-block extension is copy-on-write. Never mutate the vanilla set.
                sb.append(pad).append("    public synchronized void addSupportedBlock(net.minecraft.class_2248 block) {\n")
                        .append(pad).append("        java.util.Objects.requireNonNull(block);\n")
                        .append(pad).append("        if (this.field_19315.contains(block)) return;\n")
                        .append(pad).append("        java.util.Set blocks = new java.util.LinkedHashSet(this.field_19315);\n")
                        .append(pad).append("        blocks.add(block);\n")
                        .append(pad).append("        this.setField_19315(this.field_19315 = java.util.Collections.unmodifiableSet(blocks));\n")
                        .append(pad).append("    }\n");
            }
            final List<String> extraMethods = extraClassMethods(c.canonicalName);
            if (extraMethods != null) {
                for (String em : extraMethods) {
                    sb.append(pad).append("    ").append(em).append("\n\n");
                }
            }
            if (SINGLETON_TARGETS.contains(c.canonicalName)) {
                // A java_native `singleton:` rule points at this class: the shadow layer models
                // exactly one host world, so every caller must observe the same instance (the
                // real accessor returns the stored world/level field of the object).  The
                // instance is created lazily; a benign first-use race may allocate and then
                // discard one extra, it can never hand out two live instances.
                sb.append(pad).append("    /**\n");
                sb.append(pad).append("     * Process-wide single host-world instance (the real\n");
                sb.append(pad).append("     * {@code ").append(c.canonicalName)
                        .append("} accessor returns the stored instance; the shadow layer has\n");
                sb.append(pad).append("     * exactly one host world, so this is the same object for every caller).\n");
                sb.append(pad).append("     * Do not call shadowRelease() on it.\n");
                sb.append(pad).append("     */\n");
                sb.append(pad).append("    private static ").append(selfSourceName).append(" __shadowSingleton;\n\n");
                sb.append(pad).append("    public static ").append(selfSourceName).append(" shadowSingleton() {\n");
                sb.append(pad).append("        ").append(selfSourceName).append(" instance = __shadowSingleton;\n");
                sb.append(pad).append("        if (instance == null) {\n");
                sb.append(pad).append("            instance = new ").append(selfSourceName).append("();\n");
                sb.append(pad).append("            __shadowSingleton = instance;\n");
                sb.append(pad).append("        }\n");
                sb.append(pad).append("        return instance;\n");
                sb.append(pad).append("    }\n\n");
            }
            List<Cell> refSlots = classRefSlots(set, layout, c);
            if (!refSlots.isEmpty()) {
                sb.append(pad).append("    /** Instance reference slots of this class (handles released on free). */\n");
                sb.append(pad).append("    private static final int[] REF_SLOTS = { ");
                for (int i = 0; i < refSlots.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(slotRef(layout, refSlots.get(i), layout.chunkOf, c));
                }
                sb.append(" };\n\n");
                sb.append(pad).append("    @Override\n");
                sb.append(pad).append("    protected int[] refSlots() {\n");
                sb.append(pad).append("        return REF_SLOTS;\n");
                sb.append(pad).append("    }\n\n");
            }
        }

        // ---- fields
        Set<String> enumConstantNames = new HashSet<String>();
        if (enumShell) {
            for (FieldMapping f : enumConstants) {
                String n = f.name(ns);
                if (n != null) {
                    enumConstantNames.add(n);
                }
            }
        }
        for (FieldMapping f : c.fields) {
            String fname = sanitizeIdent(f.name(ns));
            if (fname == null || fname.isEmpty()) {
                continue;
            }
            if (enumShell) {
                if (enumConstantNames.contains(f.name(ns))) {
                    continue; // already emitted as a real enum constant
                }
                if (f.access >= 0 && (f.access & ClassFileIndex.ACC_SYNTHETIC) != 0) {
                    continue; // $VALUES and other compiler generated state is provided by `enum`
                }
            }
            String type = set.fieldTypeText(f, ns);
            if (type == null || type.isEmpty()) {
                type = "java.lang.Object";
            }
            boolean enumConstant = (f.access >= 0) && ((f.access & ClassFileIndex.ACC_ENUM) != 0);
            if (c.deprecated || f.deprecated) {
                sb.append(pad).append("    ").append("@Deprecated\n");
            }
            // static Codec / MapCodec / StreamCodec constants: emit a REAL initializer at the
            // declaration instead of null (generated interfaces make static fields implicitly
            // final, so reflection seeding is impossible).  Values: Codec.STRING, MapCodec.unit(\"\"),
            // and a concrete StreamCodec shadow object (class_10185._1); actual data codec shapes /
            // wire encode-decode are NOT emulated (documented in heavy-init-round2.md).
            if (isInterface && "net/minecraft/class_247".equals(targetName)
                    && "net/minecraft/world/phys/shapes/BooleanOp".equals(c.canonicalName)) {
                // Truth table bit index = (first ? 2 : 0) | (second ? 1 : 0).
                int mask = List.of("field_16897", "field_16885", "field_16893", "field_16894",
                        "field_16886", "field_16898", "field_16892", "field_16888",
                        "field_16896", "field_16890", "field_16887", "field_16889",
                        "field_16891", "field_16899", "field_1366", "field_16895").indexOf(fname);
                if (mask >= 0) {
                    sb.append(pad).append("    public static ").append(type).append(' ').append(fname)
                            .append(" = new net.minecraft.ShadowShapes.Operation(").append(mask).append(");\n");
                    stats.fields++;
                    continue;
                }
            }
            final String propertyInit = f.isStatic ? BLOCK_PROPERTIES.get(targetName + "." + fname) : null;
            final String codecInit = switch (targetName + "." + fname) {
                case "net/minecraft/class_2359.field_34829", "net/minecraft/class_3513.field_29828",
                     "net/minecraft/class_9227.field_49052" -> "-1";
                case "net/minecraft/class_3513.field_29829" -> "0.8F";
                case "net/minecraft/class_2945.field_33378" -> "254";
                case "net/minecraft/class_2943.field_48265", "net/minecraft/class_2943.field_48266" -> null;
                case "net/minecraft/class_2379.field_48452" -> "net.minecraft.class_2943.field_13316.codec()";
                case "net/minecraft/class_1311.field_24655", "net/minecraft/class_1322$class_1323.field_45742" ->
                        "net.minecraft.ShadowEnumValues.nameCodec(values())";
                case "net/minecraft/class_1322$class_1323.field_48325" -> "id -> switch (id) { case 1 -> field_6330; case 2 -> field_6331; default -> field_6328; }";
                case "net/minecraft/class_1322$class_1323.field_48326" -> "new ShadowEffects.OperationWire()";
                // CODEC precedes MAP_CODEC in the generated field order. Build the pair together below.
                case "net/minecraft/class_1322.field_46247", "net/minecraft/class_1322.field_49232" -> "null";
                case "net/minecraft/class_1322.field_49233" -> "new ShadowEffects.ModifierWire()";
                case "net/minecraft/class_1293.field_42106" -> "-1";
                case "net/minecraft/class_1293.field_49015" -> "255";
                case "net/minecraft/class_5242.field_24318" -> "new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(new com.mojang.brigadier.LiteralMessage(\"argument.uuid.invalid\"))";
                case "net/minecraft/class_5242.field_24319" -> "java.util.Arrays.asList(\"dd12be42-52a9-4a91-a8a1-11c01849e498\")";
                case "net/minecraft/class_5242.field_24320" -> "java.util.regex.Pattern.compile(\"^([-A-Fa-f0-9]+)\")";
                case "net/minecraft/class_9329.field_49597" -> "new net.minecraft.class_9329(java.util.List.of())";
                case "net/minecraft/class_9298.field_49362" -> "new net.minecraft.class_9298(java.util.List.of())";
                case "net/minecraft/class_9298.field_53798" -> "160";
                case "net/minecraft/class_1646.field_18526" -> "com.google.common.collect.ImmutableMap.of(class_1802.field_8229, 4, class_1802.field_8567, 1, class_1802.field_8179, 1, class_1802.field_8186, 1)";
                case "net/minecraft/class_1646.field_30602" -> "12";
                case "net/minecraft/class_1794.field_8023" -> "net.minecraft.ShadowTilling.defaults()";
                case "net/minecraft/class_9275.field_49284" -> "new class_9275(java.util.Map.of())";
                case "net/minecraft/class_9275.field_49285" -> "ShadowBlockItems.codec()";
                case "net/minecraft/class_9275.field_49287" -> "new ShadowBlockItems.PropertyWire()";
                case "net/minecraft/class_9275.field_49286" -> "ShadowEntityDataSerializer.mapped(field_49287, v -> new class_9275((java.util.Map)v), v -> ((class_9275)v).comp_2381)";
                case "net/minecraft/class_10706.field_56300" -> "new class_10706(java.util.List.of())";
                case "net/minecraft/class_10706.field_56298" -> "ShadowBlockItems.beesCodec()";
                case "net/minecraft/class_10706.field_56299" -> "new ShadowBlockItems.BeesWire()";
                // Legacy plans omit #block-property. Explicit plan entries take precedence below.
                case "net/minecraft/class_2741.field_17586" -> "class_2758.method_11867(\"level\", 0, 8)";
                case "net/minecraft/class_3962.field_17565" -> "class_2741.field_17586";
                case "net/minecraft/class_2741.field_12522" -> "class_2746.method_11825(\"triggered\")";
                case "net/minecraft/class_2315.field_10920" -> "class_2741.field_12522";
                case "net/minecraft/class_3962.field_17566" -> "net.minecraft.ShadowCompost.defaults()";
                case "net/minecraft/class_3962.field_31071" -> "8";
                case "net/minecraft/class_3962.field_31072" -> "0";
                case "net/minecraft/class_3962.field_31073" -> "7";
                case "net/minecraft/class_2741.field_12525" -> "class_2754.method_11849(\"facing\", class_2350.class, new class_2350[]{class_2350.field_11043, class_2350.field_11034, class_2350.field_11035, class_2350.field_11039, class_2350.field_11036, class_2350.field_11033})";
                case "net/minecraft/class_2315.field_10918" -> "class_2741.field_12525";
                case "net/minecraft/class_2315.field_10919" -> "new java.util.IdentityHashMap<>()";
                case "net/minecraft/class_9463$class_9464.field_50147" -> "class_9463.class_9464.method_58663().method_58664()";
                case "net/minecraft/class_3853.field_17067" -> "net.minecraft.ShadowTradeTables.standard()";
                case "net/minecraft/class_3853.field_45128" -> "net.minecraft.ShadowTradeTables.experimental()";
                case "net/minecraft/class_3853.field_17724" -> "net.minecraft.ShadowTradeTables.wandering()";
                case "net/minecraft/class_39.field_667" -> "net.minecraft.ShadowLootFields.LOCATIONS";
                case "net/minecraft/class_39.field_600" -> "net.minecraft.ShadowLootFields.LOCATION_VIEW";
                case "net/minecraft/class_173.field_1178" -> "net.minecraft.ShadowLootContexts.REGISTRY";
                case "net/minecraft/class_173.field_45856" -> "net.minecraft.ShadowLootContexts.CODEC";
                case "net/minecraft/class_3612.field_15906" -> "net.minecraft.ShadowFluids.bind(new net.minecraft.class_3576())";
                case "net/minecraft/class_3612.field_15909" -> "net.minecraft.ShadowFluids.bind(new net.minecraft.class_3621.class_3622())";
                case "net/minecraft/class_3612.field_15910" -> "net.minecraft.ShadowFluids.bind(new net.minecraft.class_3621.class_3623())";
                case "net/minecraft/class_3612.field_15907" -> "net.minecraft.ShadowFluids.bind(new net.minecraft.class_3616.class_3617())";
                case "net/minecraft/class_3612.field_15908" -> "net.minecraft.ShadowFluids.bind(new net.minecraft.class_3616.class_3618())";
                case "net/minecraft/class_8514.field_44638" -> "net.minecraft.ShadowVibrations.RESONANCE";
                case "net/minecraft/class_8514.field_44639" -> "net.minecraft.ShadowVibrations.FREQUENCIES";
                case "net/minecraft/class_5712.field_31449" -> "16";
                case "net/minecraft/class_5712.field_51910" -> "com.mojang.serialization.Codec.lazyInitialized(() -> net.minecraft.class_7923.getField_41171().method_40294())";
                case "net/minecraft/class_2382.field_11176" -> "new net.minecraft.class_2382(0, 0, 0)";
                case "net/minecraft/class_1799.field_8037" -> "new net.minecraft.class_1799((Void) null)";
                case "net/minecraft/class_9323.field_49584" -> "net.minecraft.ShadowComponents.emptyMap()";
                case "net/minecraft/class_9326.field_49588" -> "net.minecraft.ShadowComponents.emptyPatch()";
                case "net/minecraft/class_9326$class_9484.field_50235" -> "new net.minecraft.class_9326.class_9484(net.minecraft.class_9323.field_49584, java.util.Set.of())";
                case "net/minecraft/class_9323.field_50234" -> "com.mojang.serialization.Codec.lazyInitialized(() -> net.minecraft.ShadowComponents.mapCodec(net.minecraft.class_9331.field_50236))";
                case "net/minecraft/class_9331.field_50236" -> "com.mojang.serialization.Codec.lazyInitialized(() -> net.minecraft.ShadowComponents.persistentTypes())";
                case "net/minecraft/class_9331.field_49600" -> "com.mojang.serialization.Codec.lazyInitialized(() -> net.minecraft.class_7923.getField_49658().method_39673())";
                case "net/minecraft/class_9290.field_49340" -> "new net.minecraft.class_9290(java.util.List.of(), java.util.List.of())";
                case "net/minecraft/class_9285.field_49326" -> "new net.minecraft.class_9285(java.util.List.of())";
                case "net/minecraft/class_9304.field_49385" -> "net.minecraft.ShadowComponents.emptyEnchantments()";
                case "net/minecraft/class_12126.field_63413" -> "new net.minecraft.class_12126(net.minecraft.class_12122.field_63399, 6)";
                case "net/minecraft/class_12127.field_63416" -> "new net.minecraft.class_12127(false, true, 0.2F)";
                case "net/minecraft/class_5620.field_46589" -> "net.minecraft.ShadowCauldrons.BY_NAME";
                case "net/minecraft/class_5620.field_46590" -> "net.minecraft.ShadowCauldrons.CODEC";
                case "net/minecraft/class_5620.field_27775" -> "net.minecraft.ShadowCauldrons.EMPTY";
                case "net/minecraft/class_5620.field_27776" -> "net.minecraft.ShadowCauldrons.WATER";
                case "net/minecraft/class_5620.field_27777" -> "net.minecraft.ShadowCauldrons.LAVA";
                case "net/minecraft/class_5620.field_28011" -> "net.minecraft.ShadowCauldrons.POWDER_SNOW";
                case "net/minecraft/class_1269.field_5814" -> "new net.minecraft.class_1269.class_9857()";
                case "net/minecraft/class_1269.field_5811" -> "new net.minecraft.class_1269.class_9859()";
                case "net/minecraft/class_1269.field_52423" -> "new net.minecraft.class_1269.class_9862()";
                case "net/minecraft/class_1269$class_9858.field_52424" -> "new net.minecraft.class_1269.class_9858(false, null)";
                case "net/minecraft/class_1269$class_9858.field_52425" -> "new net.minecraft.class_1269.class_9858(true, null)";
                case "net/minecraft/class_1269.field_5812", "net/minecraft/class_1269.field_52422", "net/minecraft/class_1269.field_21466" ->
                    "new net.minecraft.class_1269.class_9860(net.minecraft.class_1269.class_9861."
                        + ("field_5812".equals(fname) ? "field_52427" : "field_52422".equals(fname) ? "field_52428" : "field_52426")
                        + ", net.minecraft.class_1269.class_9858.field_52425)";
                case "net/minecraft/class_10128.field_53779" -> "net.minecraft.class_10128.method_62858().method_62851()";
                case "net/minecraft/class_10128.field_53780" -> "net.minecraft.class_10128.method_62859().method_62851()";
                case "net/minecraft/class_10128.field_53783" -> "net.minecraft.class_10128.method_62858().method_62852(0.8f).method_62851()";
                case "net/minecraft/class_5341.field_51808" -> "net.minecraft.ShadowLootFields.TYPED_CONDITION";
                case "net/minecraft/class_5341.field_51809" -> "net.minecraft.ShadowLootFields.CONDITION";
                case "net/minecraft/class_131.field_45831" -> "net.minecraft.ShadowLootFields.TYPED_FUNCTION";
                case "net/minecraft/class_131.field_50023" -> "net.minecraft.ShadowLootFields.FUNCTION";
                case "net/minecraft/class_8548.field_45858" -> "net.minecraft.ShadowLootFields.ALL_OF";
                case "net/minecraft/class_5641.field_45835" -> "net.minecraft.ShadowLootFields.SEQUENCE";
                // PlacementUtils static placement modifiers: the generated class declares the
                // fields but never runs the real <clinit>, so they stayed null and mods that read
                // them (biomeswevegone's PlacedFeaturesUtil -> List.of(...)) hit NPE. Seed each
                // from the real initializer.
                case "net/minecraft/class_6817.field_36078" -> "net.minecraft.class_5925.method_39638(net.minecraft.class_2902.class_2903.field_13197)";
                case "net/minecraft/class_6817.field_55187" -> "net.minecraft.class_5925.method_39638(net.minecraft.class_2902.class_2903.field_13203)";
                case "net/minecraft/class_6817.field_36079" -> "net.minecraft.class_5925.method_39638(net.minecraft.class_2902.class_2903.field_13195)";
                case "net/minecraft/class_6817.field_36080" -> "net.minecraft.class_5925.method_39638(net.minecraft.class_2902.class_2903.field_13194)";
                case "net/minecraft/class_6817.field_36081" -> "net.minecraft.class_5925.method_39638(net.minecraft.class_2902.class_2903.field_13200)";
                case "net/minecraft/class_6817.field_36082" -> "net.minecraft.class_6795.method_39634(net.minecraft.class_5843.method_33840(), net.minecraft.class_5843.method_33845())";
                case "net/minecraft/class_6817.field_36083" -> "net.minecraft.class_6795.method_39634(net.minecraft.class_5843.method_33846(10), net.minecraft.class_5843.method_33849(10))";
                case "net/minecraft/class_6817.field_36084" -> "net.minecraft.class_6795.method_39634(net.minecraft.class_5843.method_33846(8), net.minecraft.class_5843.method_33849(8))";
                case "net/minecraft/class_6817.field_36085" -> "net.minecraft.class_6795.method_39634(net.minecraft.class_5843.method_33846(4), net.minecraft.class_5843.method_33849(4))";
                case "net/minecraft/class_6817.field_36086" -> "net.minecraft.class_6795.method_39634(net.minecraft.class_5843.method_33840(), net.minecraft.class_5843.method_33841(256))";
                // Fabric API's StrippableBlockRegistry / TillableBlockRegistry /
                // FlattenableBlockRegistry write into these static maps through accessor mixins
                // (AxeItem.STRIPPABLES, HoeItem.TILLABLES, ShovelItem.FLATTENABLES). The real
                // <clinit> creates them with Maps.newHashMap(); the generated classes declared
                // them null, so the first register() call NPE'd inside Map.put.
                case "net/minecraft/class_1743.field_7898" -> "new java.util.HashMap()";
                case "net/minecraft/class_1821.field_8912" -> "new java.util.HashMap()";
                // VillagerType.BY_BIOME: real <clinit> fills it with the vanilla biome->type
                // defaults; biomeswevegone passes BY_BIOME::put to setVillagerBiomes.
                case "net/minecraft/class_3854.field_17078" -> "new java.util.HashMap()";
                // CustomData.EMPTY: real <clinit> = new CustomData(new CompoundTag()); mods pass it
                // as the default to ItemStack.getOrDefault / CustomData.update (fish-of-thieves).
                case "net/minecraft/class_9279.field_49302" -> "net.minecraft.ShadowCustomData.empty()";
                // SpawnPlacements.DATA_BY_TYPE: real <clinit> builds the entity->spawn-data map;
                // big-globe's BigGlobeMod.onInitialize does restrictions.putIfAbsent(...) through
                // its SpawnRestriction_BackingMapAccess mixin (NPE'd on the null field).
                case "net/minecraft/class_1317.field_6313" -> "new java.util.HashMap()";
                default -> {
                    if ("net/minecraft/class_7924".equals(targetName) && f.isStatic) {
                        yield registryKeyInitializer(type, f.primaryName());
                    }
                    if ("net/minecraft/class_1972".equals(targetName) && f.isStatic) {
                        yield biomeKeyInitializer(type, f.primaryName());
                    }
                    if ("net/minecraft/class_1740".equals(targetName) && f.isStatic
                            && "net.minecraft.class_1741".equals(type)) {
                        yield "new net.minecraft.class_1741(0, java.util.Map.of(), 0, null, 0.0F, 0.0F, null, null)";
                    }
                    yield codecFieldInitializer(type);
                }
            };
            if (isInterface) {
                final String tagInit = tagKeyInitializer(c, f);
                final String rkInit = interfaceResourceKeyInitializer(c, f);
                sb.append(pad).append("    public static ").append(type).append(' ').append(fname)
                        .append(" = ").append(tagInit != null ? tagInit
                                : (rkInit != null ? rkInit
                                : (codecInit != null ? codecInit : defaultValue(type)))).append(";\n");
                stats.fields++;
                continue;
            }
            if (enumConstant) {
                sb.append(pad).append("    public static ").append(type).append(' ').append(fname).append(";\n");
                stats.fields++;
                continue;
            }
            // Keep the original non-public or static reference member name in the class file only. ASM can resolve
            // a named @Accessor without keeping a second mapping table or a second field alive.
            if (emitHierarchy && fname.startsWith("field_") && f.primaryName() != null
                    && !fname.equals(f.primaryName()) && f.primaryName().equals(sanitizeIdent(f.primaryName()))
                    && f.access >= 0 && ((f.access & ClassFileIndex.ACC_PUBLIC) == 0
                        || (f.isStatic && type.startsWith("java.util.")))) {
                sb.append(pad).append("    @gen_nms.shadow.MappedName(\"").append(f.primaryName()).append("\")\n");
            }
            // Fabric mods compiled against intermediary bytecode access mapped fields directly
            // (`getstatic`/`putstatic`/`getfield`/`putfield` on `field_*`); emitting them
            // `private` makes the JVM throw IllegalAccessError.  Widen every mapped field to
            // `public` (static and instance); no `final` so mod writes are not rejected either.
            sb.append(pad).append("    public ");
            if (f.isStatic) {
                sb.append("static ");
            }
            if ("net/minecraft/class_2248".equals(targetName) && "field_10646".equals(fname)) {
                sb.append("volatile "); // publish the completed immutable state table with its default
            }
            sb.append(type).append(' ').append(fname);
            final String instInit = instanceFieldInitializer(c, f, targetName);
            if (f.isStatic && "net/minecraft/class_181".equals(targetName) && "net.minecraft.class_169".equals(type)) {
                sb.append(" = net.minecraft.class_169.method_64964(\"").append(f.primaryName().toLowerCase(java.util.Locale.ROOT)).append("\")");
            } else if (f.isStatic && "net/minecraft/class_173".equals(targetName) && "net.minecraft.class_176".equals(type)) {
                String path = switch (f.primaryName()) {
                    case "PIGLIN_BARTER" -> "barter";
                    case "ALL_PARAMS" -> "generic";
                    default -> f.primaryName().toLowerCase(java.util.Locale.ROOT);
                };
                sb.append(" = net.minecraft.ShadowLootContexts.vanilla(\"").append(path).append("\")");
            } else if (f.isStatic && "net/minecraft/class_2591".equals(targetName) && BLOCK_ENTITY_SUPPORT.containsKey(fname)) {
                sb.append(" = ").append(BLOCK_ENTITY_SUPPORT.get(fname));
            } else if (f.isStatic && "net/minecraft/class_10712".equals(targetName) && "field_56318".equals(fname)) {
                sb.append(" = new net.minecraft.class_10712(false, it.unimi.dsi.fastutil.objects.ReferenceSortedSets.emptySet())");
            } else if (propertyInit != null) {
                sb.append(" = ").append(propertyInit);
            } else if (f.isStatic && codecInit != null) {
                sb.append(" = ").append(codecInit);
            } else if (!f.isStatic && instInit != null) {
                sb.append(" = ").append(instInit);
            }
            sb.append(";\n");
            stats.fields++;
            if (!isInterface && !enumShell) {
                emitFieldAccessors(set, c, f, ns, sb, pad + "    ", type, fname, stats, classAccessorPlan,
                        layout);
                if (propertyInit != null) {
                    sb.append(pad).append("    static { setField_").append(fname.substring(6))
                            .append("(").append(fname).append("); }\n");
                }
            }
        }

        // Class initialization orders superclasses before their subclasses. Define only the
        // accessors declared by this class; never eagerly seed every class on server startup.
        if (emitHierarchy) {
            if ("net/minecraft/class_1322".equals(targetName)) {
                sb.append(pad).append("    static { field_49232 = ShadowEffects.modifierCodec(); field_46247 = field_49232.codec(); }\n");
            }
            String slots = switch (targetName) {
                case "net/minecraft/class_1322" -> "49232 46247 49233";
                case "net/minecraft/class_1293" -> "42106 49014 49015";
                case "net/minecraft/class_9275" -> "49284 49285 49286 49287";
                case "net/minecraft/class_10706" -> "56298 56299 56300";
                default -> null;
            };
            if (slots != null) for (String suffix : slots.split(" ")) {
                sb.append(pad).append("    static { setField_").append(suffix).append("(field_").append(suffix).append("); }\n");
            }
        }
        if (emitHierarchy && "net/minecraft/class_2580".equals(targetName)) {
            sb.append(pad).append("    static {\n");
            sb.append(pad).append("        var tiers = java.util.List.of(java.util.List.of(class_1294.field_5904, class_1294.field_5917), java.util.List.of(class_1294.field_5907, class_1294.field_5913), java.util.List.of(class_1294.field_5910), java.util.List.of(class_1294.field_5924));\n");
            sb.append(pad).append("        setField_11801(field_11801 = tiers);\n");
            sb.append(pad).append("        setField_11798(field_11798 = tiers.stream().flatMap(java.util.Collection::stream).collect(java.util.stream.Collectors.toSet()));\n");
            sb.append(pad).append("    }\n");
        }
        if (emitHierarchy && "net/minecraft/class_4243".equals(targetName)) {
            // GiveGiftToHero.GIFTS: the 13 working professions, not NONE or NITWIT.
            sb.append(pad).append("    static { setField_18984(field_18984 = com.google.common.collect.ImmutableMap.builder()\n");
            int gift = 19062;
            for (int profession : new int[]{17052,17053,17054,17055,17056,17057,17058,17059,17060,17061,17063,17064,17065}) {
                sb.append(pad).append("        .put(class_3852.field_").append(profession)
                        .append(", class_39.field_").append(gift++).append(")\n");
            }
            sb.append(pad).append("        .build()); }\n");
        }
        if (emitHierarchy && "net/minecraft/class_1826".equals(targetName)) {
            sb.append(pad).append("    static { setField_8914(field_8914 = new java.util.IdentityHashMap<>()); }\n");
        }
        if (emitHierarchy && "net/minecraft/class_5135".equals(targetName)) {
            // Fabric's mutable identity map must start with the server's actual 92 suppliers.
            sb.append(pad).append("    static { setField_23730(field_23730 = ShadowAttributePlan.defaults()); }\n");
        }
        if (emitHierarchy && "net/minecraft/class_7477".equals(targetName)) {
            sb.append(pad).append("    public static synchronized void shadowBeePoi() {\n");
            sb.append(pad).append("        var registry = class_7923.getField_41128();\n");
            sb.append(pad).append("        if (registry.method_10223(field_39293.method_29177()).isEmpty()) method_43993(registry, field_39293, method_43988(class_2246.field_20422), 0, 1);\n");
            sb.append(pad).append("        if (registry.method_10223(field_39294.method_29177()).isEmpty()) method_43993(registry, field_39294, method_43988(class_2246.field_20421), 0, 1);\n");
            sb.append(pad).append("    }\n");
            // Some intermediary jars retain the named @Invoker selector. Keep the
            // exact named descriptor as a forwarder to the mapped implementation.
            sb.append(pad).append("    public static void registerBlockStates(class_6880 holder, java.util.Set states) { method_43990(holder, states); }\n");
            sb.append(pad).append("    static { setField_39301(field_39301 = new java.util.concurrent.ConcurrentHashMap<>()); }\n");
            for (FieldMapping f : c.fields) {
                if (f.isStatic && "net.minecraft.class_5321".equals(set.fieldTypeText(f, ns))) {
                    String field = sanitizeIdent(f.name(ns));
                    sb.append(pad).append("    static { set").append(capitalize(field)).append('(').append(field)
                            .append(" = method_43994(\"").append(f.primaryName().toLowerCase(java.util.Locale.ROOT)).append("\")); }\n");
                }
            }
        } else if (emitHierarchy && "net/minecraft/class_4158".equals(targetName)) {
            sb.append(pad).append("    static { setField_39277(field_39277 = holder -> false); }\n");
        }
        if (emitHierarchy && "net/minecraft/class_2943".equals(targetName)) {
            sb.append(pad).append("    static { ShadowTrackedData.serializers(); }\n");
        } else if (emitHierarchy && "net/minecraft/class_2945".equals(targetName)) {
            sb.append(pad).append("    static { setField_49021(field_49021 = new class_9227()); }\n");
        } else if (emitHierarchy && targetName.startsWith("net/minecraft/class_") && !isInterface) {
            for (FieldMapping f : c.fields) {
                if (f.isStatic && "net.minecraft.class_2940".equals(set.fieldTypeText(f, ns))) {
                    sb.append(pad).append("    static { ShadowTrackedData.bind_")
                            .append(targetName.substring("net/minecraft/".length())).append("(); }\n");
                    break;
                }
            }
        }

        // ---- carrier slots (--carrier-slot): extra int value slots a curated C++ handler fills
        List<String> carrierMembers = CARRIER_SLOTS.get(c.canonicalName);
        if (carrierMembers != null && !isInterface && !enumShell) {
            List<String> sorted = new ArrayList<String>(carrierMembers);
            Collections.sort(sorted);
            for (String member : sorted) {
                Cell cell = instanceCell(layout, c, member);
                if (cell == null) {
                    continue;
                }
                String ref = slotRef(layout, cell, layout.chunkOf, c);
                String suffix = Character.toUpperCase(member.charAt(0)) + member.substring(1);
                sb.append(pad).append("    /**\n");
                sb.append(pad).append("     * Carrier slot {@code ").append(member)
                        .append("}: written by the curated C++ handler that allocated\n");
                sb.append(pad).append("     * this shadow object (state id carrier; the slot is C++ "
                        + "shadow memory, read/written 0-JNI).\n");
                sb.append(pad).append("     */\n");
                sb.append(pad).append("    public int shadow").append(suffix).append("() {\n");
                sb.append(pad).append("        return ").append(SHADOW_PKG)
                        .append(".ShadowMemory.readI32(this, ").append(ref).append(");\n");
                sb.append(pad).append("    }\n\n");
                sb.append(pad).append("    public void shadow").append(suffix)
                        .append("(int value) {\n");
                sb.append(pad).append("        ").append(SHADOW_PKG)
                        .append(".ShadowMemory.writeI32(this, ").append(ref)
                        .append(", value);\n");
                sb.append(pad).append("    }\n\n");
            }
        }

        // Extra methods for interfaces (e.g. Registry.addAlias missing from tiny mapping).
        if (isInterface) {
            final List<String> ifaceExtras = extraClassMethods(c.canonicalName);
            if (ifaceExtras != null) {
                for (String em : ifaceExtras) {
                    sb.append(pad).append("    ").append(em).append("\n\n");
                }
            }
        }
        // ---- methods
        for (MethodMapping m : c.methods) {
            String mname = m.name(ns);
            if (mname == null || !isValidIdent(mname)) {
                continue;
            }
            mname = sanitizeIdent(mname);
            if (m.synthetic) {
                continue; // compiler generated bridge; the real method is emitted instead
            }
            String ret = set.methodReturnText(m, ns);
            List<String> params = set.methodParamTexts(m, ns);
            if (isInterface && isObjectMethod(mname, params)) {
                continue; // a default method must not override java.lang.Object members
            }
            if (enumShell && isEnumBuiltinMethod(m, params)) {
                continue; // java.lang.Enum already provides values() and valueOf(String)
            }
            boolean varargs = set.methodVarargs(m);
            if (ret == null || ret.isEmpty()) {
                ret = "java.lang.Object";
            }
            String typeParams = renderTypeParams(set, m, ns);
            String category = classify(m, params, ret, varargs);
            if (category.equals("A") && readHelper(ret) == null) {
                // readRef returns Object; the cast to the mapped type may be generic (unchecked).
                sb.append(pad).append("    ").append("@SuppressWarnings(\"unchecked\")\n");
            }
            if (c.deprecated || m.deprecated) {
                sb.append(pad).append("    ").append("@Deprecated\n");
            }
            // Preserve SAMs: mods install real factories in the gameplay tables.
            boolean abstractAction = isInterface && !m.isStatic && (
                    ("net/minecraft/class_5620".equals(targetName) && "interact".equals(mname)) ||
                    ("net/minecraft/class_9463$class_9466".equals(targetName) && "getDispensePosition".equals(mname)) ||
                    ("net/minecraft/class_3853$class_1652".equals(targetName) && "method_7246".equals(mname)));
            sb.append(pad).append("    public ");
            if (m.isStatic) {
                sb.append("static ");
            } else if (isInterface && !abstractAction) {
                sb.append("default ");
            }
            if (typeParams != null && !typeParams.isEmpty()) {
                sb.append(typeParams).append(' ');
            }
            sb.append(ret).append(' ').append(mname).append('(');
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                String p = params.get(i);
                if (varargs && i == params.size() - 1 && p.endsWith("...")) {
                    sb.append(p.substring(0, p.length() - 3)).append("... arg").append(i);
                } else {
                    sb.append(p).append(" arg").append(i);
                }
            }
            if (abstractAction) {
                sb.append(");\n");
                continue;
            }
            sb.append("net/minecraft/class_5242".equals(targetName) && "method_27644".equals(mname)
                    ? ") throws com.mojang.brigadier.exceptions.CommandSyntaxException {\n" : ") {\n");
            // Block.defaultBlockState retains the owner. A mod block has no vanilla block index,
            // so never round-trip its identity through the numeric fallback (which could become air).
            if ("net/minecraft/class_4970$class_4971".equals(targetName) && "method_26204".equals(mname)) {
                sb.append(pad).append("        if (this.field_24739 instanceof net.minecraft.class_2248 owner) return owner;\n");
            }
            boolean blockDefault = emitHierarchy && "net/minecraft/class_2248".equals(targetName) && "method_9564".equals(mname);
            if (blockDefault) {
                sb.append(pad).append("        if (this.field_10646 != null) return this.field_10646;\n");
            }
            MethodDispatch dispatchInfo = methodDispatch == null ? null : methodDispatch.get(m.constName);
            if (dispatchInfo != null) {
                // C category (or a curated A/B override): the body is one thin dispatch call into
                // the generated C++ table.  Unimplemented entries fail in native code with the
                // exact class#member/descriptor and what is missing; uncarryable signatures are
                // refused here with a precise reason (never a silent 0/null/false).
                stats.c++;
                stats.dispatch++;
                if (enumShell && "method_15434".equals(mname) && PROPERTY_VALUES.containsKey(targetName)) {
                    var names = PROPERTY_VALUES.get(targetName);
                    sb.append(pad).append("        return switch (ordinal()) {\n");
                    for (int i = 0; i < enumConstants.size(); i++) {
                        var field = enumConstants.get(i).name(ns);
                        var text = names.get(field);
                        if (text == null) throw new UsageException("missing serialized name: " + targetName + "." + field);
                        sb.append(pad).append("            case ").append(i).append(" -> ").append(javaStringLiteral(text)).append(";\n");
                    }
                    sb.append(pad).append("            default -> throw new IllegalStateException(name());\n")
                            .append(pad).append("        };\n");
                    stats.javaNative++;
                } else if (dispatchInfo.javaBody != null) {
                    // java_native: ordinary Java body replicating the real bytecode (0 JNI).
                    stats.javaNative++;
                    for (String bodyLine : dispatchInfo.javaBody.split("\n")) {
                        sb.append(pad).append("        ").append(bodyLine.trim()).append('\n');
                    }
                } else if (dispatchInfo.dispatchable) {
                    stats.dispatchable++;
                    String callArgs = dispatchCallArgs(dispatchInfo, m.isStatic);
                    String entry = dispatchEntryName(dispatchInfo);
                    String id = constantFor(m.constName, chunkOf);
                    if (dispatchInfo.enumReturnSourceType != null) {
                        // Enum-bridged return: native code returns the ordinal; the generated
                        // lookup restores the very enum constant (real Java enum identity).
                        sb.append(pad).append("        return ")
                                .append(dispatchInfo.enumReturnSourceType)
                                .append(".shadowFromOrdinal((int) ").append(SHADOW_PKG)
                                .append(".ShadowDispatch.").append(entry).append('(')
                                .append(id).append(", ").append(callArgs).append("));\n");
                    } else if (dispatchInfo.refReturnSourceType != null) {
                        sb.append(pad).append("        long __shadowRef = ").append(SHADOW_PKG)
                                .append(".ShadowDispatch.").append(entry).append('(')
                                .append(id).append(", ")
                                .append(callArgs).append(");\n");
                        sb.append(pad).append("        if (__shadowRef == 0L) {\n");
                        sb.append(pad).append("            return null;\n");
                        sb.append(pad).append("        }\n");
                        // Without emitted hierarchy javac cannot prove the receiver is assignable
                        // to the declared return type (and a cast between two static nested classes
                        // of the same top level is rejected), so flat mode always wraps the pointer.
                        if (dispatchInfo.selfReturnSafe && emitHierarchy) {
                            sb.append(pad).append("        if (__shadowRef == this.shadowPtr()) {\n");
                            sb.append(pad).append("            return this;\n");
                            sb.append(pad).append("        }\n");
                        }
                        if (blockDefault) {
                            // Keep a single native wrapper site for FireBlockWeaver.retainStateOwner.
                            sb.append(pad).append("        var state = net.minecraft.class_2680.shadowOf(__shadowRef);\n")
                                    .append(pad).append("        return this instanceof net.minecraft.class_4481 hive ? ShadowBlockItems.hive(hive, state) : state;\n");
                        } else {
                            sb.append(pad).append("        return ").append(dispatchInfo.refReturnSourceType)
                                    .append(".shadowOf(__shadowRef);\n");
                        }
                    } else if ("v".equals(dispatchInfo.helper)) {
                        sb.append(pad).append("        ").append(SHADOW_PKG).append(".ShadowDispatch.")
                                .append(entry).append('(')
                                .append(id).append(", ").append(callArgs)
                                .append(");\n");
                    } else {
                        sb.append(pad).append("        return ").append(SHADOW_PKG).append(".ShadowDispatch.")
                                .append(entry).append('(')
                                .append(id).append(", ").append(callArgs)
                                .append(");\n");
                    }
                } else {
                    stats.refused++;
                    sb.append(pad).append("        throw ").append(SHADOW_PKG).append(".ShadowDispatch.cannotDispatch(")
                            .append(constantFor(m.constName, chunkOf)).append(", ")
                            .append(javaStringLiteral(dispatchInfo.key)).append(", ")
                            .append(javaStringLiteral(dispatchInfo.cannotReason)).append(");\n");
                }
            } else if (category.equals("A") || category.equals("B")) {
                String suffix = accessorSuffix(m.primaryName(), category);
                Cell cell = suffix == null ? null
                        : (m.isStatic ? staticCell(layout, c, suffix) : instanceCell(layout, c, suffix));
                String ref = slotRef(layout, cell, layout.chunkOf, c);
                if (category.equals("A")) {
                    stats.a++;
                    appendReadBody(sb, pad + "        ", m.isStatic, ret, ref);
                } else {
                    stats.b++;
                    String ptype = params.isEmpty() ? "java.lang.Object" : params.get(0);
                    if (ptype == null || ptype.isEmpty()) {
                        ptype = "java.lang.Object";
                    }
                    appendWriteBody(sb, pad + "        ", m.isStatic, ptype, ref, "arg0");
                }
            } else {
                stats.c++;
                // Defensive: emitted only if the dispatch plan was not computed for this class set.
                sb.append(pad).append("        throw new UnsupportedOperationException(")
                        .append(javaStringLiteral("shadow: C++ dispatch plan missing for "
                                + c.canonicalName + "#" + m.primaryName()))
                        .append(");\n");
            }
            sb.append(pad).append("    }\n");
        }

        // ---- nested classes
        List<ClassMapping> directChildren = children.get(c.name(ns));
        if (directChildren != null) {
            for (ClassMapping child : directChildren) {
                emitClass(set, child, ns, sb, indent + 1, true, children, orphanNested, generated, chunkOf,
                        stats, ownSignatures, accessorPlan, emitHierarchy, layout, methodDispatch);
            }
        }
        if (!nested && !orphanNested.isEmpty()) {
            for (ClassMapping child : orphanNested) {
                emitClass(set, child, ns, sb, indent + 1, true, children, new ArrayList<ClassMapping>(),
                        generated, chunkOf, stats, ownSignatures, accessorPlan, emitHierarchy, layout,
                        methodDispatch);
            }
        }
        sb.append(pad).append("}\n");
        if (!nested) {
            sb.append('\n');
        }
    }

    /**
     * Decide, for every field, whether the synthetic getter/setter skeleton may be emitted.
     * The decision is inherited-signature aware (an accessor must not collide with a method of
     * the same class, an ancestor or an interface) and is computed superclass-first so that
     * parent accessors are visible to children.
     */
    private static Map<String, Map<String, String>> planAccessors(MappingSet set, List<ClassMapping> members,
            Map<String, Set<String>> ownSignatures, int ns) {
        Map<String, ClassMapping> byName = new HashMap<String, ClassMapping>();
        for (ClassMapping c : members) {
            byName.put(c.canonicalName, c);
        }
        Map<String, Integer> depth = new HashMap<String, Integer>();
        for (ClassMapping c : members) {
            computeDepth(set, c, byName, depth, new HashSet<String>());
        }
        List<ClassMapping> ordered = new ArrayList<ClassMapping>(members);
        ordered.sort(new Comparator<ClassMapping>() {
            public int compare(ClassMapping a, ClassMapping b) {
                int da = depth.containsKey(a.canonicalName) ? depth.get(a.canonicalName) : 0;
                int db = depth.containsKey(b.canonicalName) ? depth.get(b.canonicalName) : 0;
                if (da != db) {
                    return da - db;
                }
                return a.canonicalName.compareTo(b.canonicalName);
            }
        });
        Map<String, Map<String, String>> plan = new HashMap<String, Map<String, String>>();
        for (ClassMapping c : ordered) {
            if (c.isInterface()) {
                plan.put(c.canonicalName, new HashMap<String, String>());
                continue;
            }
            Set<String> visible = new HashSet<String>();
            collectSignatures(set, c, ownSignatures, new HashSet<String>(), visible);
            Map<String, String> classPlan = new HashMap<String, String>();
            Set<String> own = ownSignatures.get(c.canonicalName);
            if (own == null) {
                own = new HashSet<String>();
                ownSignatures.put(c.canonicalName, own);
            }
            for (FieldMapping f : c.fields) {
                String fname = sanitizeIdent(f.name(ns));
                String getter = "get" + capitalize(fname);
                String setter = "set" + capitalize(fname);
                StringBuilder flags = new StringBuilder();
                if (!visible.contains(getter + "/0") && !own.contains(getter + "/0")) {
                    flags.append('G');
                    own.add(getter + "/0");
                }
                if (!visible.contains(setter + "/1") && !own.contains(setter + "/1")) {
                    flags.append('S');
                    own.add(setter + "/1");
                }
                classPlan.put(f.primaryName(), flags.toString());
            }
            plan.put(c.canonicalName, classPlan);
        }
        return plan;
    }

    private static void computeDepth(MappingSet set, ClassMapping c, Map<String, ClassMapping> byName,
            Map<String, Integer> depth, Set<String> visiting) {
        if (c == null || depth.containsKey(c.canonicalName)) {
            return;
        }
        if (!visiting.add(c.canonicalName)) {
            depth.put(c.canonicalName, 0);
            return;
        }
        int d = 0;
        if (c.superName != null && byName.containsKey(c.superName)) {
            ClassMapping sup = byName.get(c.superName);
            computeDepth(set, sup, byName, depth, visiting);
            d = Math.max(d, (depth.containsKey(sup.canonicalName) ? depth.get(sup.canonicalName) : 0) + 1);
        }
        for (String i : c.interfaces) {
            if (byName.containsKey(i)) {
                ClassMapping im = byName.get(i);
                computeDepth(set, im, byName, depth, visiting);
                d = Math.max(d, depth.containsKey(im.canonicalName) ? depth.get(im.canonicalName) : 0);
            }
        }
        depth.put(c.canonicalName, d);
    }

    private static void collectSignatures(MappingSet set, ClassMapping c,
            Map<String, Set<String>> ownSignatures, Set<String> visited, Set<String> out) {
        if (c == null || !visited.add(c.canonicalName)) {
            return;
        }
        Set<String> own = ownSignatures.get(c.canonicalName);
        if (own != null) {
            out.addAll(own);
        }
        if (c.superName != null) {
            collectSignatures(set, set.byPrimaryName(c.superName), ownSignatures, visited, out);
        }
        for (String i : c.interfaces) {
            collectSignatures(set, set.byPrimaryName(i), ownSignatures, visited, out);
        }
    }

    private static String renderTypeParams(MappingSet set, MethodMapping m, int ns) {
        if (m.typeParams == null || m.typeParams.length == 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String tp : m.typeParams) {
            sb.append(set.remapTypeText(tp, ns)).append(' ');
        }
        return sb.toString().trim();
    }

    private static void emitFieldAccessors(MappingSet set, ClassMapping c, FieldMapping f, int ns,
            StringBuilder sb, String pad, String type, String fname,
            Stats stats, Map<String, String> classAccessorPlan, LayoutModel layout) {
        String cap = capitalize(fname);
        String getter = "get" + cap;
        String setter = "set" + cap;
        String suffix = lowerFirst(f.primaryName());
        Cell cell = f.isStatic ? staticCell(layout, c, suffix) : instanceCell(layout, c, suffix);
        String slotRef = slotRef(layout, cell, layout.chunkOf, c);
        String flags = classAccessorPlan == null ? "GS" : classAccessorPlan.get(f.primaryName());
        boolean hasGetter = flags != null && flags.contains("G");
        boolean hasSetter = flags != null && flags.contains("S");
        // Every edge of Block -> definition -> states -> Block must be owned by the
        // ordinary Java field. A strong global handle on even one edge would prevent
        // the Cleaner from reclaiming the entire graph, including native storage.
        boolean mirror = !f.isStatic && switch (c.name(ns) + "." + fname) {
            case "net/minecraft/class_2248.field_10646", "net/minecraft/class_2248.field_10647",
                    "net/minecraft/class_2689.field_12317", "net/minecraft/class_2689.field_12315",
                    "net/minecraft/class_2688.field_24739",
                    // Builder / AttributeMap -> instances -> onDirty -> owner are also Java cycles.
                    "net/minecraft/class_5132$class_5133.field_23714", "net/minecraft/class_1324.field_23707",
                    "net/minecraft/class_5131.field_23709", "net/minecraft/class_5131.field_51889",
                    "net/minecraft/class_5131.field_51890" -> true;
            default -> false;
        };
        if (hasGetter) {
            sb.append(pad).append("// field accessor skeleton (mapping has no getter)\n");
            if (readHelper(type) == null) {
                sb.append(pad).append("@SuppressWarnings(\"unchecked\")\n");
            }
            sb.append(pad).append("public ");
            if (f.isStatic) {
                sb.append("static ");
            }
            sb.append(type).append(' ').append(getter).append("() {\n");
            // BuiltInRegistries.LOADERS is filled by the real <clinit> as registerSimple runs,
            // which a shadow class never executes, so the slot starts null and any mod iterating
            // it throws NPE (GlitchCore postRegisterEvents does LOADERS.keySet()). Seeding it from
            // a static initialiser is not an option: class_7923 then initialises before the host
            // has bound ShadowMemory's natives, the <clinit> fails, and every mod referencing the
            // class reports it missing (measured: initialized 87 -> 65, root-init 12/19 -> 0/19).
            // Lazily installing the empty map on first read keeps the timing safe and gives every
            // caller the same instance.
            // The emitted field name is the intermediary one (fname); primaryName() is the named
            // namespace, so matching on it silently never fires.
            boolean builtInRegistriesLoaders = f.isStatic
                    && "field_41169".equals(fname)
                    && c.canonicalName != null
                    && c.canonicalName.contains("BuiltInRegistries");
            if (builtInRegistriesLoaders) {
                sb.append(pad).append("    ").append(SHADOW_PKG).append(".ShadowMemory.ensureStaticRef(")
                        .append(slotRef).append(", java.util.LinkedHashMap::new);\n");
            }
            appendReadBody(sb, pad + "    ", f.isStatic, type, slotRef);
            sb.append(pad).append("}\n");
            stats.accessors++;
        }
        if (hasSetter) {
            sb.append(pad).append("// field accessor skeleton (mapping has no setter)\n");
            sb.append(pad).append("public ");
            if (f.isStatic) {
                sb.append("static ");
            }
            sb.append("void ").append(setter).append('(').append(type).append(" value) {\n");
            if (mirror) {
                sb.append(pad).append("    ").append(SHADOW_PKG).append(".ShadowMemory.writeMirror(this, ")
                        .append(slotRef).append(", value);\n");
                sb.append(pad).append("    this.").append(fname).append(" = value;\n");
            } else {
                appendWriteBody(sb, pad + "    ", f.isStatic, type, slotRef, "value");
            }
            sb.append(pad).append("}\n");
            stats.accessors++;
        }
    }

    /** Generated classes whose real superclass is a JDK Throwable (need Throwable-ized rewrite). */
    private static final Set<String> THROWABLE_CLASSES = new TreeSet<String>();

    private static boolean isThrowableSuper(String superName) {
        return "java/lang/Exception".equals(superName) || "java/lang/RuntimeException".equals(superName)
                || "java/lang/Throwable".equals(superName) || "java/lang/Error".equals(superName);
    }

    private static String hierarchyClause(MappingSet set, ClassMapping c, int ns, boolean isInterface,
            Set<String> generated, Stats stats, boolean emitHierarchy) {
        if (!isInterface && isThrowableSuper(c.superName)) {
            final String emitted = c.name(ns);
            THROWABLE_CLASSES.add((emitted == null ? c.canonicalName : emitted).replace('.', '/'));
        }
        List<String> extendsList = new ArrayList<String>();
        List<String> implementsList = new ArrayList<String>();
        if (emitHierarchy && c.superName != null && !c.superName.equals("java/lang/Object")) {
            ClassMapping sup = set.byPrimaryName(c.superName);
            if (sup != null && generated.contains(sup.canonicalName) && sup.name(ns) != null) {
                extendsList.add(sourceNameOf(sup, ns));
                stats.hierarchy++;
            }
        }
        if (emitHierarchy) {
            for (String iface : c.interfaces) {
                ClassMapping im = set.byPrimaryName(iface);
                if (im != null && generated.contains(im.canonicalName) && im.name(ns) != null) {
                    implementsList.add(sourceNameOf(im, ns));
                    stats.hierarchy++;
                }
            }
        }
        // Mappings omit JDK supertypes and compiler bridges. Preserve these contracts for
        // intermediary code using natural-order maps, the registry iterator and worldgen filters.
        if (emitHierarchy && "net/minecraft/class_5242".equals(c.name(ns))
                && "net/minecraft/commands/arguments/UuidArgument".equals(c.canonicalName)) {
            implementsList.add("com.mojang.brigadier.arguments.ArgumentType<java.util.UUID>");
        } else if (emitHierarchy && "net/minecraft/class_9329".equals(c.name(ns))) {
            implementsList.add("java.util.function.Predicate<net.minecraft.class_9473>");
        } else if (emitHierarchy && "net/minecraft/class_2960".equals(c.name(ns))
                && "net/minecraft/resources/Identifier".equals(c.canonicalName)) {
            implementsList.add("java.lang.Comparable<net.minecraft.class_2960>");
        } else if (emitHierarchy && (("net/minecraft/class_2378".equals(c.name(ns))
                && "net/minecraft/core/Registry".equals(c.canonicalName))
                || ("net/minecraft/class_3513".equals(c.name(ns))
                && "net/minecraft/util/CrudeIncrementalIntIdentityHashBiMap".equals(c.canonicalName))
                || ("net/minecraft/class_9323".equals(c.name(ns))
                && "net/minecraft/core/component/DataComponentMap".equals(c.canonicalName))
                || ("net/minecraft/class_6885".equals(c.name(ns))
                && "net/minecraft/core/HolderSet".equals(c.canonicalName)))) {
            implementsList.add("java.lang.Iterable");
        } else if (emitHierarchy && "net/minecraft/class_6646".equals(c.name(ns))
                && "net/minecraft/world/level/levelgen/blockpredicates/BlockPredicate".equals(c.canonicalName)) {
            implementsList.add("java.util.function.BiPredicate<net.minecraft.class_5281, net.minecraft.class_2338>");
        }
        if (extraCodecInterfaces(c.canonicalName) != null) {
            // Classes whose real superclass is a DFU codec type (StringRepresentableCodec extends
            // MapCodec, RegistryFileCodec implements Codec): shadow classes already extend
            // ShadowBase, so implement the DFU Codec interface directly + raw placeholder methods.
            implementsList.add(extraCodecInterfaces(c.canonicalName));
        }
        StringBuilder sb = new StringBuilder();
        if (isInterface) {
            if (!implementsList.isEmpty()) {
                sb.append(" extends ").append(String.join(", ", implementsList));
            }
            return sb.toString();
        }
        if (!extendsList.isEmpty()) {
            sb.append(" extends ").append(extendsList.get(0));
        } else {
            // Every shadow class owns a C++ shadow-object pointer: the root of each generated
            // hierarchy extends ShadowBase, subclasses inherit it transitively.
            sb.append(" extends ").append(SHADOW_PKG).append(".ShadowBase");
        }
        if (!implementsList.isEmpty()) {
            sb.append(" implements ").append(String.join(", ", implementsList));
        }
        return sb.toString();
    }

    /** Interfaces of a bridged enum shell (real Java enums cannot extend ShadowBase). */
    private static String enumImplementsClause(MappingSet set, ClassMapping c, int ns,
            Set<String> generated, Stats stats, boolean emitHierarchy) {
        List<String> implementsList = new ArrayList<String>();
        if (emitHierarchy) {
            for (String iface : c.interfaces) {
                ClassMapping im = set.byPrimaryName(iface);
                if (im != null && generated.contains(im.canonicalName) && im.name(ns) != null) {
                    implementsList.add(sourceNameOf(im, ns));
                    stats.hierarchy++;
                }
            }
        }
        return implementsList.isEmpty() ? "" : " implements " + String.join(", ", implementsList);
    }

    private static String sourceNameOf(ClassMapping c, int ns) {
        String n = c.name(ns);
        return n == null ? "java.lang.Object" : MappingSet.safeSourceName(n);
    }

    private static String parentNameInNs(MappingSet set, ClassMapping c, int ns) {
        String n = c.name(ns);
        if (n == null) {
            return null;
        }
        int i = n.lastIndexOf('$');
        return i < 0 ? null : n.substring(0, i);
    }

    private static String parentPrimaryName(String canonicalName) {
        int i = canonicalName.lastIndexOf('$');
        return i < 0 ? null : canonicalName.substring(0, i);
    }

    // ------------------------------------------------------------------ method bodies

    /** Mapped methods that a real Java enum shell already inherits/declares itself. */
    private static boolean isEnumBuiltinMethod(MethodMapping m, List<String> params) {
        String pn = m.primaryName();
        if ("values".equals(pn)) {
            return params.isEmpty();
        }
        return "valueOf".equals(pn) && params.size() == 1 && "java.lang.String".equals(params.get(0));
    }

    private static boolean isObjectMethod(String name, List<String> params) {
        if (name.equals("toString") || name.equals("hashCode")) {
            return params.isEmpty();
        }
        return name.equals("equals") && params.size() == 1 && "java.lang.Object".equals(params.get(0));
    }

    private static String classify(MethodMapping m, List<String> params, String ret, boolean varargs) {
        String name = m.primaryName();
        if (name == null || ret == null || params == null) {
            return "C";
        }
        if (params.isEmpty() && !ret.equals("void") && !varargs
                && name.matches("^(get|is|has|should|can)[A-Z0-9_].*")) {
            return "A";
        }
        if (params.size() == 1 && ret.equals("void") && name.matches("^set[A-Z0-9_].*")) {
            return "B";
        }
        return "C";
    }

    private static void appendReadBody(StringBuilder sb, String pad, boolean isStatic, String ret, String slotRef) {
        if (ret == null || ret.isEmpty()) {
            ret = "java.lang.Object";
        }
        String helper = readHelper(ret);
        String self = isStatic ? "" : "this, ";
        if (helper != null) { // primitive
            sb.append(pad).append("return ").append(SHADOW_PKG).append(".ShadowMemory.")
                    .append(helper).append('(').append(self).append(slotRef).append(");\n");
        } else if (ret.equals("java.lang.Object")) {
            // readRef already returns Object: no cast, no [cast] lint warning.
            sb.append(pad).append("return ").append(SHADOW_PKG)
                    .append(".ShadowMemory.readRef(").append(self).append(slotRef).append(");\n");
        } else {
            sb.append(pad).append("return (").append(ret).append(") ").append(SHADOW_PKG)
                    .append(".ShadowMemory.readRef(").append(self).append(slotRef).append(");\n");
        }
    }

    private static void appendWriteBody(StringBuilder sb, String pad, boolean isStatic, String type,
            String slotRef, String valueExpr) {
        if (type == null || type.isEmpty()) {
            type = "java.lang.Object";
        }
        String helper = writeHelper(type);
        String self = isStatic ? "" : "this, ";
        if (helper != null) { // primitive
            sb.append(pad).append(SHADOW_PKG).append(".ShadowMemory.").append(helper)
                    .append('(').append(self).append(slotRef).append(", ").append(valueExpr).append(");\n");
        } else {
            sb.append(pad).append(SHADOW_PKG).append(".ShadowMemory.writeRef(")
                    .append(self).append(slotRef).append(", ").append(valueExpr).append(");\n");
        }
    }

    private static String readHelper(String type) {
        if (type == null) {
            return null;
        }
        if (type.equals("byte")) {
            return "readI8";
        }
        if (type.equals("short")) {
            return "readI16";
        }
        if (type.equals("int")) {
            return "readI32";
        }
        if (type.equals("long")) {
            return "readI64";
        }
        if (type.equals("float")) {
            return "readF32";
        }
        if (type.equals("double")) {
            return "readF64";
        }
        if (type.equals("boolean")) {
            return "readZ";
        }
        if (type.equals("char")) {
            return "readC";
        }
        return null;
    }

    private static String writeHelper(String type) {
        if (type == null) {
            return null;
        }
        String h = readHelper(type);
        return h == null ? null : "write" + h.substring("read".length());
    }

    private static String constantFor(String constName, Map<String, Integer> chunkOf) {
        Integer chunk = chunkOf.get(constName);
        return SHADOW_PKG + ".ShadowIds" + (chunk == null ? 0 : chunk) + "." + constName;
    }

    private static String idRef(String constantRef) {
        return constantRef;
    }

    // ------------------------------------------------------------------ runtime writers

    private static void writeRuntime(Path root, List<Object[]> constants, List<Object[]> slotConstants,
            LayoutModel layout, long dispatchFingerprint) throws IOException {
        Path dir = root.resolve(SHADOW_PKG_DIR);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("MappedName.java"), "package " + SHADOW_PKG + ";\n"
                + "@java.lang.annotation.Target(java.lang.annotation.ElementType.FIELD)\n"
                + "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)\n"
                + "public @interface MappedName { String value(); }\n", StandardCharsets.UTF_8);
        Files.write(dir.resolve("ShadowMemory.java"),
                shadowMemorySource(layout.staticBytes).getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("ShadowBase.java"),
                shadowBaseSource().getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("ShadowDispatch.java"),
                shadowDispatchSource(dispatchFingerprint).getBytes(StandardCharsets.UTF_8));
        int chunks = Math.max(1, (constants.size() + ID_CHUNK_SIZE - 1) / ID_CHUNK_SIZE);
        for (int chunk = 0; chunk < chunks; chunk++) {
            StringBuilder sb = new StringBuilder(1024 * 64);
            sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
            sb.append("// Compile-time dispatch ids: static final int so the JIT can constant-fold\n");
            sb.append("// the branch and the call site carries no boxing / no varargs.\n");
            sb.append("package ").append(SHADOW_PKG).append(";\n\n");
            sb.append("public class ShadowIds").append(chunk).append(" {\n");
            sb.append("    private ShadowIds").append(chunk).append("() {\n    }\n\n");
            int from = chunk * ID_CHUNK_SIZE;
            int to = Math.min(constants.size(), from + ID_CHUNK_SIZE);
            for (int i = from; i < to; i++) {
                Object[] e = constants.get(i);
                sb.append("    public static final int ").append((String) e[0]).append(" = 0x")
                        .append(String.format("%08X", (Integer) e[1])).append(";\n");
            }
            sb.append("}\n");
            Files.write(dir.resolve("ShadowIds" + chunk + ".java"), sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        int slotChunks = Math.max(1, (slotConstants.size() + SLOT_CHUNK_SIZE - 1) / SLOT_CHUNK_SIZE);
        for (int chunk = 0; chunk < slotChunks; chunk++) {
            StringBuilder sb = new StringBuilder(1024 * 32);
            sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
            sb.append("// Shadow memory slot offsets: compile-time static final int constants, so the JIT\n");
            sb.append("// folds `ptr + slot` and the getter/setter call site carries no indirection.\n");
            sb.append("package ").append(SHADOW_PKG).append(";\n\n");
            sb.append("public class ShadowSlots").append(chunk).append(" {\n");
            sb.append("    private ShadowSlots").append(chunk).append("() {\n    }\n\n");
            int from = chunk * SLOT_CHUNK_SIZE;
            int to = Math.min(slotConstants.size(), from + SLOT_CHUNK_SIZE);
            for (int i = from; i < to; i++) {
                Object[] e = slotConstants.get(i);
                sb.append("    public static final int ").append((String) e[0]).append(" = ")
                        .append((Integer) e[1]).append(";\n");
            }
            sb.append("}\n");
            Files.write(dir.resolve("ShadowSlots" + chunk + ".java"), sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder info = new StringBuilder();
        info.append("generated id constants: ").append(constants.size()).append('\n');
        info.append("id chunks: ").append(chunks).append('\n');
        info.append("shadow slot constants: ").append(slotConstants.size()).append('\n');
        info.append("shadow slot chunks: ").append(slotChunks).append('\n');
        info.append("shadow static region bytes: ").append(layout.staticBytes).append('\n');
        info.append("shadow max object bytes: ").append(layout.maxInstanceBytes).append('\n');
        info.append("shadow instance cells: ").append(layout.instanceCellCount).append('\n');
        info.append("shadow static cells: ").append(layout.staticCellCount).append('\n');
        Files.write(dir.resolve("RUNTIME-INFO.txt"), info.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String shadowDispatchSource(long dispatchFingerprint) {
        StringBuilder sb = new StringBuilder(16384);
        String pkg = SHADOW_PKG;
        sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        sb.append("//\n");
        sb.append("// C++ dispatch for C-category shadow methods (M-A shadow layer).\n");
        sb.append("//\n");
        sb.append("// Generated C-category shadow methods carry ONE forwarding statement:\n");
        sb.append("//\n");
        sb.append("//     return gen_nms.shadow.ShadowDispatch.i64(<M_id>, <sigHash>, this, 0L, 0L);\n");
        sb.append("//\n");
        sb.append("// <M_id> is a compile-time constant from ShadowIds* (method id, namespace independent),\n");
        sb.append("// <sigHash> is FNV-1a 32 of the canonical JVM descriptor.  The C++ dispatcher compares\n");
        sb.append("// both against the generated table before it calls a handler, so a Java tree and a C++\n");
        sb.append("// table built from different mappings fail loudly instead of returning a plausible value.\n");
        sb.append("// Arguments are primitives widened to long (float/double keep their exact IEEE-754 bits)\n");
        sb.append("// and reference arguments widened to the shadow object's C++ pointer; the receiver is\n");
        sb.append("// passed as Object (null for static methods).  No boxing, no varargs.\n");
        sb.append("//\n");
        sb.append("// Reference results: `ref(...)` returns the C++ shadow-object pointer (0 = null) that a\n");
        sb.append("// curated handler allocated with mc_shadow_obj_alloc(); the generated call site wraps it\n");
        sb.append("// in the declared shadow class (Class.shadowOf(ptr)), so the Java object owns the block.\n");
        sb.append("//\n");
        sb.append("// Never fake: an unimplemented/unknown method throws UnsupportedOperationException from\n");
        sb.append("// native code naming class#member, descriptor, method id and what is missing; signatures\n");
        sb.append("// the ABI cannot carry (arrays, non-shadow reference types, >2 parameters, varargs) throw\n");
        sb.append("// cannotDispatch(...) with the exact reason.  There is no silent 0/null/false path.\n");
        sb.append("package ").append(pkg).append(";\n\n");
        sb.append("public class ShadowDispatch {\n");
        sb.append("    /** FNV-1a 64 fingerprint of the id constant set this Java tree was generated with. */\n");
        sb.append("    public static final long TABLE_FINGERPRINT = 0x")
                .append(String.format("%016X", dispatchFingerprint)).append("L;\n\n");
        sb.append("    /** Native table fingerprint (0 = no generated dispatch table compiled into the library). */\n");
        sb.append("    public static final long NATIVE_FINGERPRINT;\n\n");
        sb.append("    /** Human readable native-binding state, surfaced in every failure message. */\n");
        sb.append("    public static final String NATIVE_STATUS;\n\n");
        sb.append("    private static final boolean NATIVE_READY;\n\n");
        sb.append("    static {\n");
        sb.append("        boolean ready = false;\n");
        sb.append("        long nativeFingerprint = 0L;\n");
        sb.append("        String status;\n");
        sb.append("        try {\n");
        sb.append("            ShadowMemory.ensureNativeLoaded();\n");
        sb.append("            nativeFingerprint = nTableFingerprint();\n");
        sb.append("            if (nativeFingerprint == 0L) {\n");
        sb.append("                status = \"native dispatch table absent (the native library was built without \"\n");
        sb.append("                        + \"the generated shadow_dispatch_table.h)\";\n");
        sb.append("            } else if (nativeFingerprint != TABLE_FINGERPRINT) {\n");
        sb.append("                status = \"dispatch table fingerprint mismatch: java=0x\"\n");
        sb.append("                        + Long.toHexString(TABLE_FINGERPRINT) + \" native=0x\"\n");
        sb.append("                        + Long.toHexString(nativeFingerprint)\n");
        sb.append("                        + \" (Java shadow tree and C++ dispatch table were generated \"\n");
        sb.append("                        + \"from different mappings/options)\";\n");
        sb.append("            } else {\n");
        sb.append("                status = \"bound (fingerprint=0x\" + Long.toHexString(nativeFingerprint)\n");
        sb.append("                        + \", methods=\" + nTableSize() + \", implemented=\" + nImplementedCount() + \")\";\n");
        sb.append("                ready = true;\n");
        sb.append("            }\n");
        sb.append("        } catch (Throwable t) {\n");
        sb.append("            status = \"native dispatch unavailable: \" + t.getClass().getName()\n");
        sb.append("                    + (t.getMessage() == null ? \"\" : \": \" + t.getMessage());\n");
        sb.append("        }\n");
        sb.append("        NATIVE_READY = ready;\n");
        sb.append("        NATIVE_FINGERPRINT = nativeFingerprint;\n");
        sb.append("        NATIVE_STATUS = status;\n");
        sb.append("    }\n\n");
        sb.append("    private ShadowDispatch() {\n");
        sb.append("    }\n\n");
        sb.append("    private static void requireNative() {\n");
        sb.append("        if (!NATIVE_READY) {\n");
        sb.append("            throw new UnsupportedOperationException(\n");
        sb.append("                    \"shadow: C++ dispatch is not available -- missing: \" + NATIVE_STATUS);\n");
        sb.append("        }\n");
        sb.append("    }\n\n");
        sb.append("    // ---- dispatch entry points ------------------------------------------------------\n");
        sb.append("    // `self` is the Java shadow object (null for static methods); the C++ shadow-object\n");
        sb.append("    // pointer is read from ShadowBase.nativePtr (same package, no boxing).\n");
        sb.append("    //\n");
        sb.append("    // ABI v3 (append-only): the generated body calls `<kind>_<arity>` where <arity> is\n");
        sb.append("    // the EXACT number of declared parameters (0..8; 7..8 cross the appended nCall8/nCallE8).  Bridged enum constants travel as\n");
        sb.append("    // their int ordinal: a parameter is widened by enumArg(), an enum return is restored\n");
        sb.append("    // by Type.shadowFromOrdinal(), and a bridged enum receiver (this.ordinal()) uses the\n");
        sb.append("    // `_e<arity>` entry.  The legacy `<kind>(id, sig, self, a0, a1)` entries below stay\n");
        sb.append("    // exactly as before (2-slot ABI, still announced and still validated).\n");
        sb.append("    private static long ptr(Object self) {\n");
        sb.append("        return self == null ? 0L : ((ShadowBase) self).nativePtr;\n");
        sb.append("    }\n\n");
        sb.append("    // ---- legacy ABI v2 entry points (unchanged: two argument slots) ---------------\n");
        sb.append("    // Kept verbatim so a Java tree generated by an older generator keeps working\n");
        sb.append("    // against this native library (append-only ABI) and so the e2e driver can probe\n");
        sb.append("    // the validation boundary with a hand-written id.\n");
        String[][] legacyKinds = {
                { "i8", "byte", "nI8" }, { "i16", "short", "nI16" }, { "i32", "int", "nI32" },
                { "i64", "long", "nI64" }, { "f32", "float", "nF32" }, { "f64", "double", "nF64" },
                { "z", "boolean", "nZ" }, { "c", "char", "nC" } };
        for (String[] legacyKind : legacyKinds) {
            sb.append("    public static ").append(legacyKind[1]).append(' ')
                    .append(legacyKind[0])
                    .append("(int methodId, int sigHash, Object self, long a0, long a1) {\n");
            sb.append("        requireNative();\n");
            sb.append("        return ").append(legacyKind[2])
                    .append("(methodId, sigHash, ptr(self), a0, a1);\n");
            sb.append("    }\n\n");
        }
        sb.append("    public static void v(int methodId, int sigHash, Object self, long a0, long a1) {\n");
        sb.append("        requireNative();\n");
        sb.append("        nV(methodId, sigHash, ptr(self), a0, a1);\n");
        sb.append("    }\n\n");
        sb.append("    public static long ref(int methodId, int sigHash, Object self, long a0, long a1) {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nRef(methodId, sigHash, ptr(self), a0, a1);\n");
        sb.append("    }\n\n");
        String[][] kinds = {
                { "i8", "byte", "B", "(byte) __r" },
                { "i16", "short", "S", "(short) __r" },
                { "i32", "int", "I", "(int) __r" },
                { "i64", "long", "J", "__r" },
                { "f32", "float", "F", "java.lang.Float.intBitsToFloat((int) __r)" },
                { "f64", "double", "D", "java.lang.Double.longBitsToDouble(__r)" },
                { "z", "boolean", "Z", "__r != 0L" },
                { "c", "char", "C", "(char) (int) __r" },
                { "v", "void", "V", "" },
                { "ref", "long", "L", "__r" },
                { "e", "long", "E", "__r" } };
        // Legacy typed native per (kind) for the hot 0..2-argument path: a generated body keeps
        // crossing the ABI with the v2 typed entry (fewer JNI arguments, no return conversion in
        // Java), so the existing 2442 call sites do not pay anything for the arity extension.
        java.util.Map<String, String> legacyNative = new java.util.HashMap<String, String>();
        legacyNative.put("i8", "nI8");
        legacyNative.put("i16", "nI16");
        legacyNative.put("i32", "nI32");
        legacyNative.put("i64", "nI64");
        legacyNative.put("f32", "nF32");
        legacyNative.put("f64", "nF64");
        legacyNative.put("z", "nZ");
        legacyNative.put("c", "nC");
        legacyNative.put("v", "nV");
        legacyNative.put("ref", "nRef");
        for (String[] kind : kinds) {
            for (int enumReceiver = 0; enumReceiver <= 1; enumReceiver++) {
                for (int arity = 0; arity <= 8; arity++) {
                    StringBuilder params = new StringBuilder(96);
                    params.append("int methodId, int sigHash, ")
                            .append(enumReceiver == 1 ? "int selfOrdinal" : "Object self");
                    for (int i = 0; i < arity; i++) {
                        params.append(", long a").append(i);
                    }
                    String selfArg = enumReceiver == 1 ? "selfOrdinal" : "ptr(self)";
                    String entry = kind[0] + "_" + (enumReceiver == 1 ? "e" : "") + arity;
                    sb.append("    public static ").append(kind[1]).append(' ').append(entry)
                            .append('(').append(params).append(") {\n");
                    sb.append("        requireNative();\n");
                    String legacy = legacyNative.get(kind[0]);
                    if (enumReceiver == 0 && arity <= 2 && legacy != null) {
                        // Hot v2 path: typed native, exactly two slots (padded with 0L).
                        StringBuilder call = new StringBuilder(64);
                        call.append(legacy).append("(methodId, sigHash, ptr(self), ")
                                .append(arity >= 1 ? "a0" : "0L").append(", ")
                                .append(arity >= 2 ? "a1" : "0L").append(')');
                        if ("v".equals(kind[0])) {
                            sb.append("        ").append(call).append(";\n");
                        } else {
                            sb.append("        return ").append(call).append(";\n");
                        }
                        sb.append("    }\n\n");
                        continue;
                    }
                    // ABI v3 generic entry: 0..6 params cross nCall/nCallE, 7..8 params cross the
                    // appended nCall8/nCallE8 (append-only: the 6-slot natives keep their exact
                    // signatures so an older Java tree still binds).
                    String nativeName = enumReceiver == 1
                            ? (arity <= 6 ? "nCallE" : "nCallE8")
                            : (arity <= 6 ? "nCall" : "nCall8");
                    StringBuilder call = new StringBuilder(112);
                    call.append(nativeName).append("('")
                            .append(kind[2]).append("', methodId, sigHash, ").append(selfArg);
                    int slots = arity <= 6 ? 6 : 8;
                    for (int i = 0; i < slots; i++) {
                        call.append(", ").append(i < arity ? "a" + i : "0L");
                    }
                    call.append(')');
                    if ("v".equals(kind[0])) {
                        sb.append("        ").append(call).append(";\n");
                    } else {
                        sb.append("        long __r = ").append(call).append(";\n");
                        sb.append("        return ").append(kind[3]).append(";\n");
                    }
                    sb.append("    }\n\n");
                }
            }
        }
        sb.append("    // ---- reference arguments: a shadow object crosses as its C++ pointer -------------\n");
        sb.append("    // Only shadow objects can be carried: a String/array/foreign object is refused with an\n");
        sb.append("    // explicit message instead of being smuggled through a fake pointer.\n");
        sb.append("    public static long refArg(Object arg, String key) {\n");
        sb.append("        if (arg == null) {\n");
        sb.append("            throw new IllegalArgumentException(\"shadow: null reference argument for \" + key\n");
        sb.append("                    + \" -- missing: a live shadow object (only shadow objects cross the \"\n");
        sb.append("                    + \"reference ABI; String/arrays are not supported)\");\n");
        sb.append("        }\n");
        sb.append("        if (!(arg instanceof ShadowBase)) {\n");
        sb.append("            throw new IllegalArgumentException(\"shadow: reference argument of class \"\n");
        sb.append("                    + arg.getClass().getName() + \" for \" + key\n");
        sb.append("                    + \" is not a shadow object -- missing: a gen_nms.shadow.ShadowBase\"\n");
        sb.append("                    + \" subclass (String/arrays/foreign objects cannot cross the\"\n");
        sb.append("                    + \" reference ABI)\");\n");
        sb.append("        }\n");
        sb.append("        long ptr = ((ShadowBase) arg).nativePtr;\n");
        sb.append("        if (ptr == 0L) {\n");
        sb.append("            throw new IllegalStateException(\"shadow: reference argument for \" + key\n");
        sb.append("                    + \" is an unbound shadow object (nativePtr=0) -- missing: construct it\"\n");
        sb.append("                    + \" first\");\n");
        sb.append("        }\n");
        sb.append("        return ptr;\n");
        sb.append("    }\n\n");
        sb.append("    // ---- bridged enum arguments: a Java enum crosses as its int ordinal ------------\n");
        sb.append("    // The C++ side never materialises an enum instance; it receives the ordinal and the\n");
        sb.append("    // generated enum class restores the constant for an enum return.\n");
        sb.append("    public static long enumArg(Object arg, String key) {\n");
        sb.append("        if (arg == null) {\n");
        sb.append("            throw new IllegalArgumentException(\"shadow: null enum argument for \" + key\n");
        sb.append("                    + \" -- missing: an enum-bridged constant (the dispatch ABI carries \"\n");
        sb.append("                    + \"enum values as int ordinals)\");\n");
        sb.append("        }\n");
        sb.append("        if (!(arg instanceof java.lang.Enum)) {\n");
        sb.append("            throw new IllegalArgumentException(\"shadow: enum argument of class \"\n");
        sb.append("                    + arg.getClass().getName() + \" for \" + key\n");
        sb.append("                    + \" is not a Java enum -- missing: a constant of a class registered \"\n");
        sb.append("                    + \"with --enum-bridge (its ordinal is what C++ consumes)\");\n");
        sb.append("        }\n");
        sb.append("        return (long) ((java.lang.Enum<?>) arg).ordinal();\n");
        sb.append("    }\n\n");
        sb.append("    // ---- explicit refusal for signatures the ABI cannot carry ----------------------\n");
        sb.append("    public static UnsupportedOperationException cannotDispatch(int methodId, String key,\n");
        sb.append("            String missing) {\n");
        sb.append("        return new UnsupportedOperationException(\"shadow: C++ dispatch cannot carry \"\n");
        sb.append("                + key + \" [methodId=0x\" + Integer.toHexString(methodId) + \"] -- missing: \"\n");
        sb.append("                + missing + \" (dispatch ABI carries primitive/void/shadow-object/enum-\"\n");
        sb.append("                + \"ordinal returns with 0..6 parameters; arrays, non-shadow reference \"\n");
        sb.append("                + \"types and unbridged enums are refused)\");\n");
        sb.append("    }\n\n");
        sb.append("    // ---- host binding: shadow object <-> entity-pool slot ---------------------------\n");
        sb.append("    /** Bind a shadow object to an entity-pool slot; Entity.getX/getY/getZ need this. */\n");
        sb.append("    public static void bindEntity(long shadowPtr, int entitySlot) {\n");
        sb.append("        if (shadowPtr == 0L) {\n");
        sb.append("            throw new IllegalArgumentException(\"shadow: bindEntity called with an unbound \"\n");
        sb.append("                    + \"shadow object (nativePtr=0); missing: construct the shadow object first\");\n");
        sb.append("        }\n");
        sb.append("        requireNative();\n");
        sb.append("        nBindEntity(shadowPtr, entitySlot);\n");
        sb.append("    }\n\n");
        sb.append("    /** Remove a shadow object <-> entity-pool binding (call before releasing the object). */\n");
        sb.append("    public static void unbindEntity(long shadowPtr) {\n");
        sb.append("        if (shadowPtr == 0L) {\n");
        sb.append("            return;\n");
        sb.append("        }\n");
        sb.append("        requireNative();\n");
        sb.append("        nUnbindEntity(shadowPtr);\n");
        sb.append("    }\n\n");
        sb.append("    // ---- diagnostics ----------------------------------------------------------------\n");
        sb.append("    /** sigHash of a table entry (0 = the method id is not in the native dispatch table). */\n");
        sb.append("    public static int sigHashOf(int methodId) {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nSigHashOf(methodId);\n");
        sb.append("    }\n\n");
        sb.append("    /** Number of methods in the native dispatch table. */\n");
        sb.append("    public static int tableSize() {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nTableSize();\n");
        sb.append("    }\n\n");
        sb.append("    /** Number of table entries with a curated (implemented) C++ handler. */\n");
        sb.append("    public static int implementedCount() {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nImplementedCount();\n");
        sb.append("    }\n\n");
        sb.append("    /** Number of table entries with a curated (implemented) C++ handler. */\n");
        sb.append("    public static int cppHandlerCount() {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nCppHandlerCount();\n");
        sb.append("    }\n\n");
        sb.append("    /** Number of table entries implemented in Java (java_native, 0 JNI). */\n");
        sb.append("    public static int javaNativeCount() {\n");
        sb.append("        requireNative();\n");
        sb.append("        return nJavaNativeCount();\n");
        sb.append("    }\n\n");
        sb.append("    // ---- natives --------------------------------------------------------------------\n");
        for (String[] e : new String[][] {
                { "byte", "nI8" }, { "short", "nI16" }, { "int", "nI32" }, { "long", "nI64" },
                { "float", "nF32" }, { "double", "nF64" }, { "boolean", "nZ" }, { "char", "nC" } }) {
            sb.append("    private static native ").append(e[0])
                    .append(' ').append(e[1])
                    .append("(int methodId, int sigHash, long selfPtr, long a0, long a1);\n");
        }
        sb.append("    private static native void nV(int methodId, int sigHash, long selfPtr, long a0, long a1);\n\n");
        sb.append("    private static native long nRef(int methodId, int sigHash, long selfPtr, long a0, long a1);\n\n");
        sb.append("    // Generic arity entry (ABI v3): the raw 64-bit result is converted by the typed\n");
        sb.append("    // wrapper above; the native side still validates retCode against the table entry.\n");
        sb.append("    private static native long nCall(int retCode, int methodId, int sigHash, long selfPtr,\n");
        sb.append("            long a0, long a1, long a2, long a3, long a4, long a5);\n\n");
        sb.append("    // Generic arity entry with a bridged-enum receiver (this.ordinal()) instead of a\n");
        sb.append("    // shadow-object pointer.\n");
        sb.append("    private static native long nCallE(int retCode, int methodId, int sigHash,\n");
        sb.append("            int selfOrdinal, long a0, long a1, long a2, long a3, long a4, long a5);\n\n");
        sb.append("    // Appended ABI v3 arity 7..8 entries (append-only: the 6-slot natives above keep\n");
        sb.append("    // their exact signatures).  Used by the Level.addParticle/playSound shapes.\n");
        sb.append("    private static native long nCall8(int retCode, int methodId, int sigHash, long selfPtr,\n");
        sb.append("            long a0, long a1, long a2, long a3, long a4, long a5, long a6, long a7);\n\n");
        sb.append("    private static native long nCallE8(int retCode, int methodId, int sigHash,\n");
        sb.append("            int selfOrdinal, long a0, long a1, long a2, long a3, long a4, long a5,\n");
        sb.append("            long a6, long a7);\n\n");
        sb.append("    private static native void nBindEntity(long shadowPtr, int entitySlot);\n\n");
        sb.append("    private static native void nUnbindEntity(long shadowPtr);\n\n");
        sb.append("    private static native int nSigHashOf(int methodId);\n\n");
        sb.append("    private static native long nTableFingerprint();\n\n");
        sb.append("    private static native int nTableSize();\n\n");
        sb.append("    private static native int nImplementedCount();\n\n");
        sb.append("    private static native int nCppHandlerCount();\n\n");
        sb.append("    private static native int nJavaNativeCount();\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String shadowMemorySource(long staticBytes) {
        StringBuilder sb = new StringBuilder(24576);
        sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        sb.append("//\n");
        sb.append("// Shadow memory bridge: 0-JNI direct memory access for shadow getters/setters.\n");
        sb.append("//\n");
        sb.append("// A shadow object is a plain JVM object (gen_nms.shadow.ShadowBase subclass) that\n");
        sb.append("// owns a pointer into the C++ shadow-object pool:\n");
        sb.append("//\n");
        sb.append("//     nativePtr --> [slot 0][slot 4][slot 8] ...   (C++ owned, 16-byte aligned)\n");
        sb.append("//\n");
        sb.append("// The generated default constructor allocates that block once (a single JNI call).\n");
        sb.append("// After that, every read*/write* is a sun.misc.Unsafe absolute-address access at\n");
        sb.append("// ptr + slot, where slot is a compile-time static final int constant from\n");
        sb.append("// ShadowSlots*: the JIT folds the address arithmetic, so there is no JNI, no\n");
        sb.append("// boxing and no Object... varargs on the read/write path.\n");
        sb.append("//\n");
        sb.append("// Reference slots (Object / arrays) use a Java-side handle table: the C++ slot stores\n");
        sb.append("// a 32-bit handle, the object itself lives in a GC-visible table in this class, so the\n");
        sb.append("// GC can trace it and a released handle fails with an explicit exception instead of a\n");
        sb.append("// fake null.  Reference *parameters/returns* of C-category dispatch methods carry a\n");
        sb.append("// shadow object's C++ pointer as a raw long (see ShadowDispatch).\n");
        sb.append("package ").append(SHADOW_PKG).append(";\n\n");
        sb.append("import java.lang.invoke.MethodHandle;\n");
        sb.append("import java.lang.invoke.MethodHandles;\n\n");
        sb.append("public class ShadowMemory {\n");
        sb.append("    /** Bytes of the process-wide static shadow region; 0 = no static slots. */\n");
        sb.append("    public static final int SHADOW_STATIC_BYTES = ").append(staticBytes).append(";\n\n");

        String[][] prims = {
                { "I8", "byte", "Byte" }, { "I16", "short", "Short" }, { "I32", "int", "Int" },
                { "I64", "long", "Long" }, { "F32", "float", "Float" }, { "F64", "double", "Double" },
                { "Z", "boolean", "Boolean" }, { "C", "char", "Char" } };
        sb.append("    private static final MethodHandle GET_Z;\n");
        sb.append("    private static final MethodHandle GET_I8;\n");
        sb.append("    private static final MethodHandle GET_I16;\n");
        sb.append("    private static final MethodHandle GET_I32;\n");
        sb.append("    private static final MethodHandle GET_I64;\n");
        sb.append("    private static final MethodHandle GET_F32;\n");
        sb.append("    private static final MethodHandle GET_F64;\n");
        sb.append("    private static final MethodHandle GET_C;\n");
        sb.append("    private static final MethodHandle PUT_Z;\n");
        sb.append("    private static final MethodHandle PUT_I8;\n");
        sb.append("    private static final MethodHandle PUT_I16;\n");
        sb.append("    private static final MethodHandle PUT_I32;\n");
        sb.append("    private static final MethodHandle PUT_I64;\n");
        sb.append("    private static final MethodHandle PUT_F32;\n");
        sb.append("    private static final MethodHandle PUT_F64;\n");
        sb.append("    private static final MethodHandle PUT_C;\n\n");
        sb.append("    private static long staticRegion;\n\n");
        sb.append("    // ---- native binding state (host-authority aware, lazy, tolerant) ----\n");
        sb.append("    // The embedding host may call RegisterNatives() on this class, in which case no\n");
        sb.append("    // library has to be loaded at all.  Otherwise ensureNativeLoaded() probes for\n");
        sb.append("    // that binding and falls back to System.load()/System.loadLibrary().  Every\n");
        sb.append("    // failure - including 'library already loaded by another class loader' - is\n");
        sb.append("    // recorded, never thrown: a duplicate load is a no-op on the JVM side.\n");
        sb.append("    private static boolean nativeProbed;\n");
        sb.append("    private static volatile boolean nativeBound;\n");
        sb.append("    private static final java.util.ArrayList<String> nativeNotes =\n");
        sb.append("            new java.util.ArrayList<String>();\n\n");
        sb.append("    static {\n");
        sb.append("        Object unsafe;\n");
        sb.append("        try {\n");
        sb.append("            unsafe = findUnsafe();\n");
        sb.append("        } catch (Throwable t) {\n");
        sb.append("            throw new ExceptionInInitializerError(t);\n");
        sb.append("        }\n");
        for (String[] p : prims) {
            sb.append("        GET_").append(p[0]).append(" = handle(unsafe, \"get").append(p[2])
                    .append("\", Object.class, long.class);\n");
        }
        for (String[] p : prims) {
            sb.append("        PUT_").append(p[0]).append(" = handle(unsafe, \"put").append(p[2])
                    .append("\", Object.class, long.class, ").append(p[1]).append(".class);\n");
        }
        sb.append("\n        // Bind the native shadow-object pool (host RegisterNatives, else a library\n");
        sb.append("        // load).  Never throws: native binding problems are reported through\n");
        sb.append("        // nativeLoadStatus() and only fail the first actual native call.\n");
        sb.append("        ensureNativeLoaded();\n");
        sb.append("    }\n\n");
        sb.append("    private ShadowMemory() {\n    }\n\n");

        for (String[] p : prims) {
            String read = "read" + p[0];
            String write = "write" + p[0];
            String get = "GET_" + p[0];
            String put = "PUT_" + p[0];
            String type = p[1];
            sb.append("    public static ").append(type).append(' ').append(read)
                    .append("(Object self, int slot) {\n");
            sb.append("        try {\n");
            sb.append("            return (").append(type).append(") ").append(get)
                    .append(".invokeExact((Object) null, ptrOf(self) + slot);\n");
            sb.append("        } catch (Throwable t) {\n");
            sb.append("            throw rethrow(t);\n");
            sb.append("        }\n");
            sb.append("    }\n\n");
            sb.append("    public static ").append(type).append(' ').append(read).append("(int slot) {\n");
            sb.append("        long base = staticBase();\n");
            sb.append("        try {\n");
            sb.append("            return (").append(type).append(") ").append(get)
                    .append(".invokeExact((Object) null, base + slot);\n");
            sb.append("        } catch (Throwable t) {\n");
            sb.append("            throw rethrow(t);\n");
            sb.append("        }\n");
            sb.append("    }\n\n");
            sb.append("    public static void ").append(write)
                    .append("(Object self, int slot, ").append(type).append(" value) {\n");
            sb.append("        try {\n");
            sb.append("            ").append(put).append(".invokeExact((Object) null, ptrOf(self) + slot, value);\n");
            sb.append("        } catch (Throwable t) {\n");
            sb.append("            throw rethrow(t);\n");
            sb.append("        }\n");
            sb.append("    }\n\n");
            sb.append("    public static void ").append(write).append("(int slot, ").append(type).append(" value) {\n");
            sb.append("        long base = staticBase();\n");
            sb.append("        try {\n");
            sb.append("            ").append(put).append(".invokeExact((Object) null, base + slot, value);\n");
            sb.append("        } catch (Throwable t) {\n");
            sb.append("            throw rethrow(t);\n");
            sb.append("        }\n");
            sb.append("    }\n\n");
        }
        sb.append(shadowRefTableSource());

        sb.append("    // ---------------------------------------------------------------- allocation\n");
        sb.append("    // C++ shadow-object pool (native/src/bridge/shadowmem.cpp). Construction is the\n");
        sb.append("    // only place a shadow object crosses JNI; reads/writes never do.\n");
        sb.append("    private static native long nAlloc(int bytes);\n\n");
        sb.append("    private static native void nFree(long ptr);\n\n");
        sb.append("    private static native long nPoolUsed();\n\n");
        sb.append("    private static native long nPoolPeak();\n\n");
        sb.append("    private static native long nPoolAllocs();\n\n");
        sb.append("    private static native long nPoolFrees();\n\n");
        sb.append("    /** Diagnostic counter of shadow JNI calls; does not count itself. */\n");
        sb.append("    private static native long nJniCalls();\n\n");
        sb.append(shadowMemoryNativeSource());
        sb.append("    /** Allocate `bytes` of zero-initialised C++ shadow memory (0 on failure). */\n");
        sb.append("    public static long allocate(int bytes) {\n");
        sb.append("        return bytes <= 0 ? 0L : nativeAlloc(bytes);\n");
        sb.append("    }\n\n");
        sb.append("    /** Release memory obtained from allocate(); 0 is ignored. */\n");
        sb.append("    public static void release(long ptr) {\n");
        sb.append("        if (ptr != 0L) {\n");
        sb.append("            nativeFree(ptr);\n");
        sb.append("        }\n");
        sb.append("    }\n\n");
        sb.append("    public static long poolUsed() {\n        return nativePoolUsed();\n    }\n\n");
        sb.append("    public static long poolPeak() {\n        return nativePoolPeak();\n    }\n\n");
        sb.append("    public static long poolAllocs() {\n        return nativePoolAllocs();\n    }\n\n");
        sb.append("    public static long poolFrees() {\n        return nativePoolFrees();\n    }\n\n");
        sb.append("    public static long jniCalls() {\n        return nativeJniCalls();\n    }\n\n");
        sb.append("    /** Base address of the lazily allocated global static-slot region (diagnostic). */\n");
        sb.append("    public static long staticBaseAddress() {\n        return staticBase();\n    }\n\n");

        sb.append("    // ---------------------------------------------------------------- internals\n");
        sb.append("    private static Object findUnsafe() {\n");
        sb.append("        String[] classNames = { \"sun.misc.Unsafe\", \"jdk.internal.misc.Unsafe\" };\n");
        sb.append("        Throwable last = null;\n");
        sb.append("        for (int i = 0; i < classNames.length; i++) {\n");
        sb.append("            try {\n");
        sb.append("                Class<?> type = Class.forName(classNames[i]);\n");
        sb.append("                java.lang.reflect.Field f = type.getDeclaredField(\"theUnsafe\");\n");
        sb.append("                f.setAccessible(true);\n");
        sb.append("                return f.get(null);\n");
        sb.append("            } catch (Throwable t) {\n");
        sb.append("                last = t;\n");
        sb.append("            }\n");
        sb.append("        }\n");
        sb.append("        throw new IllegalStateException(\"shadow: no Unsafe implementation available\", last);\n");
        sb.append("    }\n\n");
        sb.append("    private static MethodHandle handle(Object unsafe, String name, Class<?>... params) {\n");
        sb.append("        try {\n");
        sb.append("            return MethodHandles.lookup()\n");
        sb.append("                    .unreflect(unsafe.getClass().getMethod(name, params))\n");
        sb.append("                    .bindTo(unsafe);\n");
        sb.append("        } catch (Throwable t) {\n");
        sb.append("            throw new IllegalStateException(\"shadow: cannot bind Unsafe.\" + name, t);\n");
        sb.append("        }\n");
        sb.append("    }\n\n");
        sb.append("    private static long ptrOf(Object self) {\n");
        sb.append("        long ptr = ((ShadowBase) self).nativePtr;\n");
        sb.append("        if (ptr == 0L) {\n");
        sb.append("            throw new IllegalStateException(\n");
        sb.append("                    \"shadow: object is not bound to C++ shadow memory (nativePtr=0)\");\n");
        sb.append("        }\n");
        sb.append("        return ptr;\n");
        sb.append("    }\n\n");
        sb.append("    private static long staticBase() {\n");
        sb.append("        long base = staticRegion;\n");
        sb.append("        if (base != 0L) {\n");
        sb.append("            return base;\n");
        sb.append("        }\n");
        sb.append("        return staticBaseSlow();\n");
        sb.append("    }\n\n");
        sb.append("    private static synchronized long staticBaseSlow() {\n");
        sb.append("        if (staticRegion == 0L) {\n");
        sb.append("            if (SHADOW_STATIC_BYTES <= 0) {\n");
        sb.append("                throw new IllegalStateException(\"shadow: no static slots in this generation\");\n");
        sb.append("            }\n");
        sb.append("            long base = nativeAlloc(SHADOW_STATIC_BYTES);\n");
        sb.append("            if (base == 0L) {\n");
        sb.append("                throw new OutOfMemoryError(\"shadow: static shadow region allocation failed (\"\n");
        sb.append("                        + SHADOW_STATIC_BYTES + \" bytes)\");\n");
        sb.append("            }\n");
        sb.append("            staticRegion = base;\n");
        sb.append("        }\n");
        sb.append("        return staticRegion;\n");
        sb.append("    }\n\n");
        sb.append("    private static RuntimeException rethrow(Throwable t) {\n");
        sb.append("        if (t instanceof RuntimeException) {\n");
        sb.append("            throw (RuntimeException) t;\n");
        sb.append("        }\n");
        sb.append("        if (t instanceof Error) {\n");
        sb.append("            throw (Error) t;\n");
        sb.append("        }\n");
        sb.append("        return new IllegalStateException(\"shadow: Unsafe memory access failed\", t);\n");
        sb.append("    }\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Emits the reference-slot support of the generated {@code ShadowMemory}: a Java-side handle
     * table (Object[] + free stack + generations), the {@code readRef} / {@code writeRef}
     * accessors, explicit {@code refRelease(handle)} and the GC cleaner state shared with
     * {@code ShadowBase}.
     *
     * <p>Why a handle table: the C++ shadow object is off-heap memory owned by the bridge, so an
     * object pointer cannot be stored there (the GC would neither trace nor update it).  The
     * handle is an int written through the same 0-JNI Unsafe path as every primitive slot; the
     * strong reference lives here.  Releasing is explicit ({@code refRelease}) or implicit when
     * the owning shadow object is freed (ShadowBase REF_SLOTS + Cleaner), so a strong reference
     * never outlives the C++ slot that refers to it.</p>
     */
    private static String shadowRefTableSource() {
        return """
                // ---- reference slots: Java-side handle table (0 JNI, GC visible) ----------------
                // C++ shadow memory stores a 32-bit handle at a reference slot; the object itself
                // lives in this table so the GC can trace it.  handle 0 == null.
                //
                // Handle layout: bits 0..19 = table index, bits 20..30 = generation.  The generation
                // is bumped on release, so a handle used after refRelease(...) fails with an explicit
                // exception instead of silently reading a different object after slot reuse.
                private static final int REF_INDEX_BITS = 20;
                private static final int REF_INDEX_MASK = (1 << REF_INDEX_BITS) - 1;
                private static final int REF_GEN_MASK = 0x7FF;
                private static final Object REF_LOCK = new Object();
                private static Object[] refObjects = new Object[256];
                private static int[] refGenerations = new int[256];
                private static int[] refFree = new int[256];
                private static int refFreeTop;
                private static int refHigh;
                private static int refLive;
                private static long refAllocs;
                private static long refReleases;
                /** Instance reference slots of classes without reference fields. */
                public static final int[] NO_REF_SLOTS = new int[0];
                private static final java.lang.ref.Cleaner CLEANER = java.lang.ref.Cleaner.create();

                private static void refGrow() {
                    int capacity = refObjects.length << 1;
                    refObjects = java.util.Arrays.copyOf(refObjects, capacity);
                    refGenerations = java.util.Arrays.copyOf(refGenerations, capacity);
                    refFree = java.util.Arrays.copyOf(refFree, capacity);
                }

                /** Allocate a handle for a non-null value; caller holds REF_LOCK. */
                private static int refAlloc(Object value) {
                    int index;
                    if (refFreeTop > 0) {
                        index = refFree[--refFreeTop];
                    } else {
                        if (refHigh == refObjects.length) {
                            refGrow();
                        }
                        index = refHigh++;
                    }
                    refObjects[index] = value;
                    if (refGenerations[index] == 0) {
                        refGenerations[index] = 1;
                    }
                    refLive++;
                    refAllocs++;
                    return ((refGenerations[index] & REF_GEN_MASK) << REF_INDEX_BITS) | index;
                }

                /** Resolve a handle; throws (never returns null) when the handle was released. */
                private static Object refAt(int handle, String op, int slot, long ptr) {
                    if (handle == 0) {
                        return null;
                    }
                    int index = handle & REF_INDEX_MASK;
                    int generation = (handle >>> REF_INDEX_BITS) & REF_GEN_MASK;
                    synchronized (REF_LOCK) {
                        if (index >= refHigh || refGenerations[index] != generation
                                || refObjects[index] == null) {
                            throw releasedRef(op, handle, slot, ptr);
                        }
                        Object object = refObjects[index];
                        return object instanceof Mirror mirror ? mirror.get() : object;
                    }
                }

                /** Release one handle; throws when it is not live (released / never allocated). */
                public static void refRelease(int handle) {
                    if (handle == 0) {
                        throw new IllegalArgumentException(
                                "shadow: refRelease(0) -- handle 0 is the null handle, nothing to release");
                    }
                    int index = handle & REF_INDEX_MASK;
                    int generation = (handle >>> REF_INDEX_BITS) & REF_GEN_MASK;
                    synchronized (REF_LOCK) {
                        if (index >= refHigh || refGenerations[index] != generation
                                || refObjects[index] == null) {
                            throw releasedRef("refRelease", handle, -1, 0L);
                        }
                        refObjects[index] = null;
                        int next = (refGenerations[index] + 1) & REF_GEN_MASK;
                        refGenerations[index] = next == 0 ? 1 : next;
                        if (refFreeTop == refFree.length) {
                            refFree = java.util.Arrays.copyOf(refFree, refFree.length << 1);
                        }
                        refFree[refFreeTop++] = index;
                        refLive--;
                        refReleases++;
                    }
                }

                /** Idempotent release used by the owner-free path (a stale handle is a no-op). */
                private static void releaseHandleQuiet(int handle) {
                    if (handle == 0) {
                        return;
                    }
                    int index = handle & REF_INDEX_MASK;
                    int generation = (handle >>> REF_INDEX_BITS) & REF_GEN_MASK;
                    synchronized (REF_LOCK) {
                        if (index >= refHigh || refGenerations[index] != generation
                                || refObjects[index] == null) {
                            return;
                        }
                        refObjects[index] = null;
                        int next = (refGenerations[index] + 1) & REF_GEN_MASK;
                        refGenerations[index] = next == 0 ? 1 : next;
                        if (refFreeTop == refFree.length) {
                            refFree = java.util.Arrays.copyOf(refFree, refFree.length << 1);
                        }
                        refFree[refFreeTop++] = index;
                        refLive--;
                        refReleases++;
                    }
                }

                /** Release every live handle stored in the given instance reference slots. */
                static void releaseRefSlots(long ptr, int[] slots) {
                    if (slots == null || slots.length == 0) {
                        return;
                    }
                    for (int i = 0; i < slots.length; i++) {
                        int handle = readHandle(ptr + slots[i]);
                        if (handle == 0) {
                            continue;
                        }
                        writeHandle(ptr + slots[i], 0);
                        releaseHandleQuiet(handle);
                    }
                }

                private static int readHandle(long address) {
                    try {
                        return (int) GET_I32.invokeExact((Object) null, address);
                    } catch (Throwable t) {
                        throw rethrow(t);
                    }
                }

                private static void writeHandle(long address, int handle) {
                    try {
                        PUT_I32.invokeExact((Object) null, address, handle);
                    } catch (Throwable t) {
                        throw rethrow(t);
                    }
                }

                // Only generated, field-backed cycle edges use this path. A raw user
                // WeakReference stored by writeRef must still round-trip as itself.
                private static final class Mirror extends java.lang.ref.WeakReference<Object> {
                    Mirror(Object value) { super(value); }
                }

                public static void writeMirror(Object self, int slot, Object value) {
                    writeRef(self, slot, value == null ? null : new Mirror(value));
                }

                /** Read a reference slot of one shadow object (0-JNI; only the slot access is raw). */
                public static Object readRef(Object self, int slot) {
                    long ptr = ptrOf(self);
                    return refAt(readHandle(ptr + slot), "readRef", slot, ptr);
                }

                /** Read a static reference slot of the process-wide static shadow region. */
                public static Object readRef(int slot) {
                    long ptr = staticBase();
                    return refAt(readHandle(ptr + slot), "readRef", slot, ptr);
                }

                /**
                 * Write a reference slot of one shadow object; returns the handle (0 for null) so a
                 * caller may release it explicitly with refRelease(handle).  The handle previously
                 * stored in the slot is released first: a reference slot behaves exactly like an
                 * ordinary field assignment (no handle leaks when a field is overwritten).
                 */
                public static int writeRef(Object self, int slot, Object value) {
                    long ptr = ptrOf(self);
                    synchronized (REF_LOCK) {
                        int previous = readHandle(ptr + slot);
                        int handle = value == null ? 0 : refAlloc(value);
                        writeHandle(ptr + slot, handle);
                        if (previous != 0) {
                            releaseHandleQuiet(previous);
                        }
                        return handle;
                    }
                }

                /**
                 * Installs a value into an instance reference slot on first use and returns it.
                 *
                 * <p>Lets a class whose real constructor would have assigned the field be seeded
                 * at first use instead, since a shadow class never runs that constructor body.
                 * Every later caller sees the same instance.</p>
                 */
                public static Object ensureInstanceRef(Object self, int slot,
                        java.util.function.Supplier<?> factory) {
                    synchronized (REF_LOCK) {
                        Object existing = readRef(self, slot);
                        if (existing != null) {
                            return existing;
                        }
                        Object created = factory.get();
                        writeRef(self, slot, created);
                        return created;
                    }
                }

                /**
                 * Installs a value into a static reference slot on first use and returns it.
                 *
                 * <p>Lets a class whose real {@code <clinit>} would have filled the slot be seeded
                 * at first read instead. That matters because a {@code <clinit>} can run before
                 * the host has bound these natives, and a failing initialiser makes the whole
                 * class unloadable for every caller.</p>
                 */
                public static Object ensureStaticRef(int slot, java.util.function.Supplier<?> factory) {
                    synchronized (REF_LOCK) {
                        Object existing = readRef(slot);
                        if (existing != null) {
                            return existing;
                        }
                        Object created = factory.get();
                        writeRef(slot, created);
                        return created;
                    }
                }

                /** Write a static reference slot; returns the handle (0 for null). */
                public static int writeRef(int slot, Object value) {
                    long ptr = staticBase();
                    synchronized (REF_LOCK) {
                        int previous = readHandle(ptr + slot);
                        int handle = value == null ? 0 : refAlloc(value);
                        writeHandle(ptr + slot, handle);
                        if (previous != 0) {
                            releaseHandleQuiet(previous);
                        }
                        return handle;
                    }
                }

                /** Raw handle stored in an instance reference slot (0 = null).  Diagnostics only. */
                public static int readRefHandle(Object self, int slot) {
                    return readHandle(ptrOf(self) + slot);
                }

                /** Raw handle stored in a static reference slot (0 = null).  Diagnostics only. */
                public static int readRefHandle(int slot) {
                    return readHandle(staticBase() + slot);
                }

                /** Instance reference-slot offsets of a shadow object's class (diagnostics / tests). */
                public static int[] refSlotsOf(Object self) {
                    if (!(self instanceof ShadowBase)) {
                        throw new IllegalArgumentException(
                                "shadow: refSlotsOf expects a shadow object, got "
                                        + (self == null ? "null" : self.getClass().getName()));
                    }
                    return ((ShadowBase) self).refSlots();
                }

                /** Number of live reference handles held by the table (diagnostics / tests). */
                public static int refLiveCount() {
                    synchronized (REF_LOCK) {
                        return refLive;
                    }
                }

                /** Reference handles allocated since process start. */
                public static long refAllocCount() {
                    synchronized (REF_LOCK) {
                        return refAllocs;
                    }
                }

                /** Reference handles released since process start. */
                public static long refReleaseCount() {
                    synchronized (REF_LOCK) {
                        return refReleases;
                    }
                }

                /** One-line handle table state (diagnostics). */
                public static String refTableStatus() {
                    synchronized (REF_LOCK) {
                        return "live=" + refLive + " allocs=" + refAllocs + " releases=" + refReleases
                                + " capacity=" + refObjects.length + " high=" + refHigh;
                    }
                }

                private static IllegalStateException releasedRef(String op, int handle, int slot,
                        long ptr) {
                    return new IllegalStateException("shadow: reference " + op + " failed for handle 0x"
                            + Integer.toHexString(handle) + " (slot=" + slot + ", ptr=0x"
                            + Long.toHexString(ptr) + ") -- missing: the handle was released by"
                            + " refRelease() or its owning shadow object was freed; a released reference"
                            + " is never returned as null/false");
                }

                /**
                 * GC cleaner state of one shadow object: the C++ block plus the instance reference
                 * slots to release with it.  Deliberately does NOT reference the shadow object (the
                 * Cleaner only holds it weakly), so registration never keeps it alive.
                 */
                public static final class Tracked implements Runnable {
                    private long ptr;
                    private final int[] slots;

                    Tracked(long ptr, int[] slots) {
                        this.ptr = ptr;
                        this.slots = slots;
                    }

                    public void run() {
                        long p;
                        synchronized (this) {
                            p = this.ptr;
                            this.ptr = 0L;
                        }
                        if (p != 0L) {
                            releaseRefSlots(p, slots);
                            release(p);
                        }
                    }

                    /** C++ pointer still owned by this state (0 after run()). */
                    public long pointer() {
                        synchronized (this) {
                            return ptr;
                        }
                    }
                }

                /** Register a shadow object with the GC cleaner; the returned state frees it once. */
                public static Tracked track(Object owner, long ptr, int[] slots) {
                    Tracked state = new Tracked(ptr, slots == null ? NO_REF_SLOTS : slots);
                    CLEANER.register(owner, state);
                    return state;
                }

            """;
    }

    /**
     * ShadowBase carries the C++ shadow-object pointer.  The pointer is package-private
     * because ShadowMemory (same package) reads it directly on the hot path; subclasses
     * in net.minecraft.* inherit the field but never touch it.
     *
     * <p>Lifecycle: the generated default constructor allocates one C++ block; call
     * shadowRelease() (or shadowBind()) to hand it back.  The host may also create the
     * object and bind an existing pointer via shadowBind().</p>
     */
    /**
     * Emits the native-library binding block of the generated {@code ShadowMemory}: the host
     * may RegisterNatives() the class itself (host authority, zero library loading), and
     * standalone mods may point at an absolute bridge library path.  Duplicate loads are
     * tolerated and recorded, never thrown.  Written as a text block so the generated Java
     * stays readable; nowdoc-style content means every character is emitted verbatim.
     */
    private static String shadowMemoryNativeSource() {
        return """
            // ------------------------------------------------------- native library binding
            /**
             * Binds this class to the native shadow-object pool. Idempotent, never throws.
             *
             * <p>Resolution order: (1) probe for an existing binding - the embedding host may
             * already have called RegisterNatives() on this class; (2) System.load() on absolute
             * paths from the mcchajian.shadow.library / mcchajian.bridge.library system
             * properties, the MCCHAJIAN_SHADOW_LIBRARY / MCCHAJIAN_BRIDGE_LIB environment
             * variables and the host executable directory (mcchajian_bridge.dll next to
             * mcchajian_host.exe); (3) System.loadLibrary("mcchajian_bridge").</p>
             *
             * <p>Set -Dmcchajian.shadow.native.bound=true when the host binds the natives
             * itself: only step (1) runs, so no library is loaded behind the host's back.
             * A duplicate System.load (the JVM refuses a library another class loader already
             * loaded) is recorded and tolerated - it never escapes as an exception; only the
             * first real native call fails, with a message naming the attempted paths.</p>
             *
             * @return true when the native pool is reachable from this class
             */
            public static synchronized boolean ensureNativeLoaded() {
                if (nativeBound) {
                    return true;
                }
                if (nativeProbed) {
                    return nativeBound;
                }
                nativeProbed = true;
                if (probeNativeBinding()) {
                    return true;
                }
                nativeNote("host prebind probe: native methods are not bound yet");
                if (Boolean.parseBoolean(System.getProperty(
                        "mcchajian.shadow.native.bound", "false"))) {
                    nativeNote("host claims RegisterNatives binding; library load skipped");
                    return false;
                }
                String[] candidates = nativeLibraryCandidates();
                for (int i = 0; i < candidates.length; i++) {
                    if (loadNativePath(candidates[i])) {
                        return true;
                    }
                }
                String libName = System.getProperty(
                        "mcchajian.shadow.library.name", "mcchajian_bridge");
                try {
                    System.loadLibrary(libName);
                    nativeBound = true;
                    nativeNote("System.loadLibrary(" + libName + ")");
                    return true;
                } catch (Throwable t) {
                    nativeNote("System.loadLibrary(" + libName + "): " + oneLine(t));
                    if (alreadyLoaded(t)) {
                        nativeNote("duplicate load tolerated (already loaded by another class loader)");
                    }
                }
                return false;
            }

            /** Human-readable native binding status: "bound|unbound probed=... | note | ...". */
            public static synchronized String nativeLoadStatus() {
                probeNativeBinding();
                StringBuilder status = new StringBuilder(nativeBound ? "bound" : "unbound");
                status.append(" probed=").append(nativeProbed);
                for (int i = 0; i < nativeNotes.size(); i++) {
                    status.append(" | ").append(nativeNotes.get(i));
                }
                return status.toString();
            }

            /** True once the native shadow-object pool is reachable from this class. */
            public static boolean nativeBound() {
                return nativeBound;
            }

            /**
             * Calls the probe native method to discover a binding installed after this class
             * was initialised (the host's RegisterNatives runs after the first FindClass).
             * Never throws.
             */
            private static boolean probeNativeBinding() {
                if (nativeBound) {
                    return true;
                }
                try {
                    nJniCalls();
                    nativeBound = true;
                    nativeNote("bound by host (RegisterNatives)");
                    return true;
                } catch (UnsatisfiedLinkError notBound) {
                    return false;
                }
            }

            private static boolean loadNativePath(String path) {
                try {
                    System.load(path);
                    nativeBound = true;
                    nativeNote("System.load(" + path + ")");
                    return true;
                } catch (Throwable t) {
                    nativeNote("System.load(" + path + "): " + oneLine(t));
                    if (alreadyLoaded(t)) {
                        nativeNote("duplicate load tolerated (already loaded by another class loader)");
                    }
                    return false;
                }
            }

            private static String[] nativeLibraryCandidates() {
                java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<String>();
                addCandidate(out, System.getProperty("mcchajian.shadow.library"));
                addCandidate(out, System.getProperty("mcchajian.bridge.library"));
                addCandidate(out, System.getenv("MCCHAJIAN_SHADOW_LIBRARY"));
                addCandidate(out, System.getenv("MCCHAJIAN_BRIDGE_LIB"));
                addCandidate(out, System.getenv("MCCHAJIAN_BRIDGE_LIBRARY"));
                String fileName;
                String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
                if (os.contains("win")) {
                    fileName = "mcchajian_bridge.dll";
                } else if (os.contains("mac")) {
                    fileName = "libmcchajian_bridge.dylib";
                } else {
                    fileName = "libmcchajian_bridge.so";
                }
                try {
                    java.util.Optional<String> command = ProcessHandle.current().info().command();
                    if (command.isPresent()) {
                        java.nio.file.Path exe = java.nio.file.Path.of(command.get());
                        java.nio.file.Path dir = exe.getParent();
                        if (dir != null) {
                            java.nio.file.Path sibling = dir.resolve(fileName);
                            if (java.nio.file.Files.isRegularFile(sibling)) {
                                addCandidate(out, sibling.toString());
                            }
                        }
                    }
                } catch (Throwable t) {
                    nativeNote("host-exe sibling probe: " + oneLine(t));
                }
                return out.toArray(new String[0]);
            }

            private static void addCandidate(java.util.Set<String> out, String path) {
                if (path == null || path.isEmpty()) {
                    return;
                }
                // System.load() requires an absolute path: resolve relative candidates against
                // the process working directory first so a repo-relative setting still works.
                try {
                    java.nio.file.Path candidate = java.nio.file.Path.of(path);
                    if (!candidate.isAbsolute()) {
                        candidate = candidate.toAbsolutePath();
                    }
                    out.add(candidate.normalize().toString());
                } catch (RuntimeException invalid) {
                    out.add(path);
                }
            }

            private static boolean alreadyLoaded(Throwable t) {
                String message = t.getMessage();
                return message != null
                        && message.toLowerCase(java.util.Locale.ROOT).contains("already loaded");
            }

            private static String oneLine(Throwable t) {
                String message = t.getMessage();
                String text = (message == null) ? t.getClass().getSimpleName()
                        : t.getClass().getSimpleName() + ": " + message;
                return text.replace((char) 10, ' ').replace((char) 13, ' ');
            }

            private static void nativeNote(String note) {
                if (nativeNotes.size() < 32) {
                    nativeNotes.add(note);
                }
            }

            private static UnsatisfiedLinkError nativeLinkError(String operation,
                    UnsatisfiedLinkError cause) {
                return new UnsatisfiedLinkError("shadow: native method " + operation
                        + " is not linked (C++ shadow-object pool unreachable)."
                        + " Host mode: RegisterNatives on gen_nms.shadow.ShadowMemory;"
                        + " standalone mode: -Dmcchajian.shadow.library=<abs mcchajian_bridge.dll>"
                        + " or MCCHAJIAN_SHADOW_LIBRARY. status=" + nativeLoadStatus()
                        + " cause=" + oneLine(cause));
            }

            // ---- native call wrappers: bind lazily, retry once after a successful load ----
            private static long nativeAlloc(int bytes) {
                try {
                    return nAlloc(bytes);
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nAlloc", first);
                    }
                    try {
                        return nAlloc(bytes);
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nAlloc", second);
                    }
                }
            }

            private static void nativeFree(long ptr) {
                try {
                    nFree(ptr);
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nFree", first);
                    }
                    try {
                        nFree(ptr);
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nFree", second);
                    }
                }
            }

            private static long nativePoolUsed() {
                try {
                    return nPoolUsed();
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nPoolUsed", first);
                    }
                    try {
                        return nPoolUsed();
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nPoolUsed", second);
                    }
                }
            }

            private static long nativePoolPeak() {
                try {
                    return nPoolPeak();
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nPoolPeak", first);
                    }
                    try {
                        return nPoolPeak();
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nPoolPeak", second);
                    }
                }
            }

            private static long nativePoolAllocs() {
                try {
                    return nPoolAllocs();
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nPoolAllocs", first);
                    }
                    try {
                        return nPoolAllocs();
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nPoolAllocs", second);
                    }
                }
            }

            private static long nativePoolFrees() {
                try {
                    return nPoolFrees();
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nPoolFrees", first);
                    }
                    try {
                        return nPoolFrees();
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nPoolFrees", second);
                    }
                }
            }

            private static long nativeJniCalls() {
                try {
                    return nJniCalls();
                } catch (UnsatisfiedLinkError first) {
                    if (!ensureNativeLoaded()) {
                        throw nativeLinkError("nJniCalls", first);
                    }
                    try {
                        return nJniCalls();
                    } catch (UnsatisfiedLinkError second) {
                        throw nativeLinkError("nJniCalls", second);
                    }
                }
            }

        """;
    }

    private static String shadowBaseSource() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("// Generated by gen_nms.ShadowGenerator — DO NOT EDIT.\n");
        sb.append("//\n");
        sb.append("// Base class of every generated shadow class: owns the C++ shadow-object pointer.\n");
        sb.append("//\n");
        sb.append("// Lifecycle: `new X()` allocates one C++ block; shadowRelease() (or the GC cleaner)\n");
        sb.append("// releases the block AND the Java-side reference handles of the object's reference\n");
        sb.append("// slots.  shadowBind(ptr) hands ownership of an existing C++ block to this object.\n");
        sb.append("package ").append(SHADOW_PKG).append(";\n\n");
        sb.append("""
        public class ShadowBase {
            /** C++ shadow-object pointer; 0 = unbound. Package-private for the 0-JNI hot path. */
            long nativePtr;

            /** GC cleaner state (C++ block + reference slots); null while unbound. */
            private ShadowMemory.Tracked tracked;

            protected ShadowBase() {
                this.nativePtr = 0L;
            }

            /** Allocate the C++ shadow object for a fresh shadow instance. */
            protected ShadowBase(int shadowBytes) {
                if (shadowBytes <= 0) {
                    throw new IllegalArgumentException("shadow: shadow object size must be > 0");
                }
                long ptr = ShadowMemory.allocate(shadowBytes);
                if (ptr == 0L) {
                    throw new OutOfMemoryError("shadow: C++ shadow-object allocation failed ("
                            + shadowBytes + " bytes)");
                }
                this.nativePtr = ptr;
                this.tracked = ShadowMemory.track(this, ptr, refSlots());
            }

            /**
             * Wrap an existing C++ shadow object (allocated by a native curated handler).
             * Ownership transfers to this instance: shadowRelease()/the GC cleaner frees it.
             */
            protected ShadowBase(long existingPtr) {
                if (existingPtr == 0L) {
                    throw new IllegalArgumentException(
                            "shadow: cannot wrap a null C++ shadow pointer (shadowOf(0L) returns null)");
                }
                this.nativePtr = existingPtr;
                this.tracked = ShadowMemory.track(this, existingPtr, refSlots());
            }

            /** Pointer into the C++ shadow-object pool (0 when unbound). */
            public long shadowPtr() {
                return nativePtr;
            }

            public boolean shadowBound() {
                return nativePtr != 0L;
            }

            /**
             * Instance reference-slot offsets of this shadow class.  Generated classes with
             * reference fields override this with their {@code REF_SLOTS} constant so that
             * releasing the object also releases the Java-side handles stored in its C++
             * reference slots (no strong reference outlives the object that points at it).
             */
            protected int[] refSlots() {
                return ShadowMemory.NO_REF_SLOTS;
            }

            /** Bind an existing C++ shadow object; releases the previous block and its handles. */
            public void shadowBind(long ptr) {
                long previous = this.nativePtr;
                if (previous == ptr) {
                    return;
                }
                releaseTracked(previous);
                if (ptr != 0L) {
                    this.nativePtr = ptr;
                    this.tracked = ShadowMemory.track(this, ptr, refSlots());
                }
            }

            /** Release the C++ shadow object and its reference handles; safe to call twice. */
            public void shadowRelease() {
                long ptr = this.nativePtr;
                this.nativePtr = 0L;
                releaseTracked(ptr);
            }

            private void releaseTracked(long ptr) {
                this.nativePtr = 0L;
                ShadowMemory.Tracked state = this.tracked;
                this.tracked = null;
                if (state != null) {
                    state.run();
                } else if (ptr != 0L) {
                    ShadowMemory.release(ptr);
                }
            }
        }
        """);
        return sb.toString();
    }

    /** Append the layout manifest rows (class member name -> slot constant/offset) for one namespace. */
    private static void appendLayoutManifest(StringBuilder sb, MappingSet set, int ns,
            List<ClassMapping> classes, LayoutModel layout) {
        List<ClassMapping> ordered = new ArrayList<ClassMapping>(classes);
        ordered.sort(new Comparator<ClassMapping>() {
            public int compare(ClassMapping a, ClassMapping b) {
                return a.canonicalName.compareTo(b.canonicalName);
            }
        });
        for (ClassMapping c : ordered) {
            String slash = c.name(ns);
            if (slash == null || !isValidSlashName(slash)) {
                continue;
            }
            String dotted = slash.replace('/', '.');
            ClassLayout cl = layout.instance.get(c.canonicalName);
            if (cl != null) {
                List<Cell> cells = new ArrayList<Cell>(cl.cells.values());
                cells.sort(new Comparator<Cell>() {
                    public int compare(Cell a, Cell b) {
                        return a.offset != b.offset ? a.offset - b.offset : a.key.compareTo(b.key);
                    }
                });
                for (Cell cell : cells) {
                    appendManifestRow(sb, set.label(ns), dotted, "instance", cell, ns);
                }
            }
            for (Cell cell : layout.staticCells.values()) {
                if (!cell.ownerCanonical.equals(c.canonicalName)) {
                    continue;
                }
                appendManifestRow(sb, set.label(ns), dotted, "static", cell, ns);
            }
        }
    }

    private static void appendManifestRow(StringBuilder sb, String nsLabel, String dotted, String storage,
            Cell cell, int ns) {
        StringBuilder members = new StringBuilder();
        for (Object member : cell.members) {
            String n = null;
            if (member instanceof FieldMapping) {
                n = ((FieldMapping) member).name(ns);
            } else if (member instanceof MethodMapping) {
                n = ((MethodMapping) member).name(ns);
            }
            if (n == null) {
                continue;
            }
            if (members.length() > 0) {
                members.append(',');
            }
            members.append(n);
        }
        sb.append(nsLabel).append('\t').append(dotted).append('\t').append(storage).append('\t')
                .append(cell.constName).append('\t').append(cell.offset).append('\t')
                .append(cell.width).append('\t').append(members).append('\t')
                .append(cell.isRef ? "ref" : "prim").append('\n');
    }

    // ------------------------------------------------------------------ naming helpers

    private static String packageOf(String slashName) {
        if (slashName == null) {
            return "";
        }
        int i = slashName.lastIndexOf('/');
        return i < 0 ? "" : slashName.substring(0, i);
    }

    private static String simpleName(String slashName) {
        if (slashName == null) {
            return "Unknown";
        }
        int i = slashName.lastIndexOf('/');
        return i < 0 ? slashName : slashName.substring(i + 1);
    }

    /**
     * Emitted simple name of a target class.  Mirrors {@link MappingSet#safeSourceName} so a
     * declaration and every reference agree, including chained anonymous classes whose
     * sanitized names would otherwise repeat an enclosing class name (JLS 8.1 forbids that).
     */
    /**
     * Inline initializer for specific instance fields whose real constructor builds them from
     * derived state that the ctor plan cannot reproduce.  Currently Block.stateDefinition:
     * mods read {@code Block.field_10647} directly and immediately call {@code any()} (e.g.
     * farmers-delight AbstractStoveBlock/FriendsAndFoes), so every Block instance needs a real
     * StateDefinition even for generated subclasses that call the storage constructor.
     */
    private static String instanceFieldInitializer(ClassMapping c, FieldMapping f, String targetName) {
        if ("net/minecraft/world/level/block/Block".equals(c.canonicalName)
                && "stateDefinition".equals(f.primaryName())) {
            return "net/minecraft/class_2248".equals(targetName)
                    ? "net.minecraft.ShadowBlockItems.shell(this)" : "new net.minecraft.world.level.block.state.StateDefinition()";
        }
        return null;
    }

    /** DFU Codec interface implemented directly by shadow classes with external codec supertypes. */
    private static String extraCodecInterfaces(String canonicalName) {
        if ("net/minecraft/util/StringRepresentable$StringRepresentableCodec".equals(canonicalName)
                || "net/minecraft/resources/RegistryFileCodec".equals(canonicalName)
                || "net/minecraft/resources/RegistryFixedCodec".equals(canonicalName)) {
            return "com.mojang.serialization.Codec";
        }
        return null;
    }

    /** Plain-field ctor assignments also sync the shadow slot accessors for record-like key classes. */
    private static String ctorSlotSync(ClassMapping c, String assign) {
        final int eq = assign.indexOf('=');
        if (eq <= 0) {
            return null;
        }
        final String field = assign.substring(0, eq);
        final String expr = assign.substring(eq + 1).trim();
        if (!expr.startsWith("arg")) {
            return null;
        }
        final String cn = c.canonicalName;
        final String setter;
        if ("net/minecraft/resources/Identifier".equals(cn)) {
            setter = "field_13353".equals(field) ? "setField_13353"
                    : ("field_13355".equals(field) ? "setField_13355" : null);
        } else if ("net/minecraft/resources/ResourceKey".equals(cn)) {
            setter = "field_25137".equals(field) ? "setField_25137"
                    : ("field_25138".equals(field) ? "setField_25138" : null);
        } else if ("net/minecraft/core/Vec3i".equals(cn) && field.startsWith("field_1117")) {
            setter = "setField_" + field.substring(6);
        } else if ("net/minecraft/world/item/SmithingTemplateItem".equals(cn)
                || "net/minecraft/world/effect/MobEffectInstance".equals(cn)
                || "net/minecraft/world/item/alchemy/Potion".equals(cn)
                || "net/minecraft/util/CrudeIncrementalIntIdentityHashBiMap".equals(cn)
                || "net/minecraft/util/context/ContextKey".equals(cn)
                || "net/minecraft/core/MappedRegistry".equals(cn)
                || "net/minecraft/core/HolderSet$Named".equals(cn)
                || "net/minecraft/core/HolderSet$Direct".equals(cn)
                || "net/minecraft/world/level/block/entity/BlockEntityType".equals(cn)
                || "net/minecraft/world/phys/HitResult".equals(cn)
                || "net/minecraft/world/phys/BlockHitResult".equals(cn)
                || "net/minecraft/world/item/context/UseOnContext".equals(cn)
                || "net/minecraft/world/phys/Vec3".equals(cn)
                || "net/minecraft/world/entity/EntityType$Builder".equals(cn)
                || "net/minecraft/core/component/DataComponentType$Builder$SimpleType".equals(cn)
                || "net/minecraft/world/level/storage/loot/entries/LootPoolSingletonContainer".equals(cn)
                || "net/minecraft/world/level/storage/loot/entries/LootPoolEntryContainer".equals(cn)
                || "net/minecraft/world/level/storage/loot/functions/SequenceFunction".equals(cn)) {
            setter = field.startsWith("field_") ? "setField_" + field.substring(6) : null;
        } else if ("net/minecraft/core/dispenser/BlockSource".equals(cn)
                || "net/minecraft/world/effect/MobEffect$AttributeTemplate".equals(cn)
                || "net/minecraft/world/entity/npc/villager/VillagerProfession".equals(cn)
                || "net/minecraft/world/effect/MobEffectInstance$Details".equals(cn)
                || "net/minecraft/world/entity/ai/attributes/AttributeInstance$Packed".equals(cn)
                || "net/minecraft/world/entity/ai/attributes/AttributeModifier".equals(cn)
                || "net/minecraft/network/syncher/EntityDataAccessor".equals(cn)
                || "net/minecraft/world/item/ProjectileItem$DispenseConfig".equals(cn)
                || "net/minecraft/world/level/gameevent/GameEvent$Context".equals(cn)
                || "net/minecraft/world/item/equipment/ArmorMaterial".equals(cn)
                || "net/minecraft/world/level/biome/MobSpawnSettings$SpawnerData".equals(cn)
                || "net/minecraft/world/level/storage/loot/entries/LootPoolEntryType".equals(cn)
                || "net/minecraft/world/level/storage/loot/functions/LootItemFunctionType".equals(cn)
                || "net/minecraft/world/level/storage/loot/predicates/LootItemConditionType".equals(cn)
                || "net/minecraft/world/item/component/Tool".equals(cn)
                || "net/minecraft/world/item/component/Tool$Rule".equals(cn)
                || "net/minecraft/world/item/component/Consumable".equals(cn)
                || "net/minecraft/world/item/consume_effects/PlaySoundConsumeEffect".equals(cn)
                || "net/minecraft/core/cauldron/CauldronInteraction$InteractionMap".equals(cn)
                || "net/minecraft/world/InteractionResult$Success".equals(cn)
                || "net/minecraft/world/InteractionResult$ItemContext".equals(cn)
                || "net/minecraft/sounds/SoundEvent".equals(cn)
                || "net/minecraft/world/level/gameevent/GameEvent".equals(cn)
                || "net/minecraft/core/RegistrationInfo".equals(cn)
                || "net/minecraft/world/item/enchantment/ConditionalEffect".equals(cn)
                || "net/minecraft/core/component/TypedDataComponent".equals(cn)
                || "net/minecraft/core/component/DataComponentPatch$SplitResult".equals(cn)
                || "net/minecraft/world/item/component/ItemAttributeModifiers".equals(cn)
                || "net/minecraft/world/item/component/ItemLore".equals(cn)
                || "net/minecraft/world/item/component/BlockItemStateProperties".equals(cn)
                || "net/minecraft/world/item/component/Bees".equals(cn)
                || "net/minecraft/world/item/component/UseEffects".equals(cn)
                || "net/minecraft/world/item/component/SwingAnimation".equals(cn)
                || "net/minecraft/world/item/component/TooltipDisplay".equals(cn)
                || "net/minecraft/world/level/block/state/properties/Property$Value".equals(cn)
                // Tuple is a plain 2-field container read through method_15441/method_15442; the
                // generated ctor must sync both slots or readers see null (moderner_beta NPE).
                || "net/minecraft/util/Tuple".equals(cn)
                || "net/minecraft/util/KeyDispatchDataCodec".equals(cn)) {
            // Record accessors must see the same values as direct reads by widened mod code.
            // Tuple is not a record: its slots are field_15772/field_15773, so accept both prefixes.
            setter = field.startsWith("comp_") ? "setComp_" + field.substring(5)
                    : (field.startsWith("field_") ? "setField_" + field.substring(6) : null);
        } else if ("net/minecraft/tags/TagKey".equals(cn)) {
            setter = "comp_326".equals(field) ? "setComp_326"
                    : ("comp_327".equals(field) ? "setComp_327" : null);
        } else {
            setter = null;
        }
        return setter == null ? null : "this." + setter + "(" + expr + ");";
    }

    private static void emitPropertyBridges(StringBuilder sb, String pad, String type,
            String name, String index) {
        sb.append(pad).append("    @Override public String method_11901(Comparable v) { return this.")
                .append(name).append("((").append(type).append(") v); }\n");
        sb.append(pad).append("    @Override public int method_64218(Comparable v) { return this.")
                .append(index).append("((").append(type).append(") v); }\n");
    }

    /** Extra hand-written methods merged into specific generated classes (external superclass gaps). */
    private static List<String> extraClassMethods(String canonicalName) {
        if ("net/minecraft/core/Registry".equals(canonicalName)) {
            // 1.21.11 Registry.addAlias(Identifier, Identifier) is missing from the merged tiny
            // mapping; mods (thermoo) call it at init. No-op default (alias table not tracked).
            return java.util.Arrays.asList(
                    "default void addAlias(net.minecraft.class_2960 alias, net.minecraft.class_2960 target) { }");
        }
        if ("net/minecraft/resources/RegistryFileCodec".equals(canonicalName)) {
            return java.util.Arrays.asList(
                    "public com.mojang.serialization.DataResult parse(com.mojang.serialization.DynamicOps ops, Object input) { return com.mojang.serialization.DataResult.error(() -> \"shadow: RegistryFileCodec.parse not implemented\"); }",
                    "public com.mojang.serialization.DataResult encode(Object input, com.mojang.serialization.DynamicOps ops, Object prefix) { return com.mojang.serialization.DataResult.error(() -> \"shadow: RegistryFileCodec.encode not implemented\"); }");
        }
        if ("net/minecraft/resources/RegistryFixedCodec".equals(canonicalName)) {
            // Real RegistryFixedCodec implements DFU Codec<Holder<E>>; cc-tweaked chains
            // `RegistryFixedCodec.create(...).xmap(...)` (Codec default methods). The generated
            // decode(DynamicOps,Object) already matches Decoder; add the erased encode bridge.
            return java.util.Arrays.asList(
                    "public com.mojang.serialization.DataResult encode(Object input, com.mojang.serialization.DynamicOps ops, Object prefix) { return com.mojang.serialization.DataResult.error(() -> \"shadow: RegistryFixedCodec.encode not implemented\"); }");
        }
        if ("net/minecraft/util/StringRepresentable$StringRepresentableCodec".equals(canonicalName)) {
            // Real StringRepresentableCodec implements DFU Codec, so Codec's default methods
            // (fieldOf/optionalFieldOf/listOf/xmap/comapFlatMap/flatXmap/flatComapMap/parse)
            // must NOT be overridden with MapCodec.unit("") placeholders - they shadowed the
            // real DFU defaults and made EnumCodec.fieldOf(...) decode to "" (moderner-beta's
            // CaveGeneration codec then cast "" to SeedMethod). Keep only the erased encode
            // bridge the generated class needs to be concrete; decode/encode are overridden by
            // ShadowStringRepresentable.CodecImpl for the codecs fromEnum/fromValues return.
            return java.util.Arrays.asList(
                    "public com.mojang.serialization.DataResult encode(Object input, com.mojang.serialization.DynamicOps ops, Object prefix) { return com.mojang.serialization.DataResult.error(() -> \"shadow: EnumCodec.encode not implemented\"); }");
        }
        return null;
    }

    /** *Tags interface -> registry path for real TagKey initializers (interface fields are final). */
    private static final Map<String, String> TAG_REGISTRIES = new java.util.HashMap<String, String>();
    static {
        TAG_REGISTRIES.put("net/minecraft/tags/BlockTags", "block");
        TAG_REGISTRIES.put("net/minecraft/tags/ItemTags", "item");
        TAG_REGISTRIES.put("net/minecraft/tags/EntityTypeTags", "entity_type");
        TAG_REGISTRIES.put("net/minecraft/tags/FluidTags", "fluid");
        TAG_REGISTRIES.put("net/minecraft/tags/GameEventTags", "game_event");
        TAG_REGISTRIES.put("net/minecraft/tags/BiomeTags", "worldgen/biome");
        TAG_REGISTRIES.put("net/minecraft/tags/StructureTags", "worldgen/structure");
        TAG_REGISTRIES.put("net/minecraft/tags/DamageTypeTags", "damage_type");
        TAG_REGISTRIES.put("net/minecraft/tags/EnchantmentTags", "enchantment");
        TAG_REGISTRIES.put("net/minecraft/tags/InstrumentTags", "instrument");
        TAG_REGISTRIES.put("net/minecraft/tags/PaintingVariantTags", "painting_variant");
        TAG_REGISTRIES.put("net/minecraft/tags/BannerPatternTags", "banner_pattern");
        TAG_REGISTRIES.put("net/minecraft/tags/PoiTypeTags", "point_of_interest_type");
        TAG_REGISTRIES.put("net/minecraft/tags/DialogTags", "dialog");
        TAG_REGISTRIES.put("net/minecraft/tags/TimelineTags", "timeline");
        TAG_REGISTRIES.put("net/minecraft/tags/FlatLevelGeneratorPresetTags", "worldgen/flat_level_generator_preset");
        TAG_REGISTRIES.put("net/minecraft/tags/WorldPresetTags", "worldgen/world_preset");
    }

    /**
     * Real TagKey initializer for *Tags interface constants (interfaces make static fields
     * implicitly final, so reflection seeding is impossible): TagKey.create(registryKey, id)
     * inlined as constructor calls with Identifier("minecraft", <name lower>).
     */
    /**
     * Interface constant classes whose real static fields are ResourceKeys / Maps cannot be seeded
     * by reflection (interface fields are implicitly static final); emit inline initializers.
     * EquipmentAssets (class_10191): ROOT_ID = createRegistryKey("equipment_asset"); LEATHER etc. =
     * ResourceKey.create(ROOT_ID, "minecraft:<lower>"); CARPETS/HARNESSES = mutable Maps.
     */
    private static String interfaceResourceKeyInitializer(ClassMapping c, FieldMapping f) {
        if (!"net/minecraft/world/item/equipment/EquipmentAssets".equals(c.canonicalName)) {
            return null;
        }
        final String ft = fieldTypeTextSafe(f);
        final String name = f.primaryName();
        if (ft == null || name == null) {
            return null;
        }
        if ("Ljava/util/Map;".equals(ft) || "java.util.Map".equals(ft)) {
            return switch (name) {
                case "CARPETS" -> "net.minecraft.ShadowBlockItems.equipmentByDye(\"_carpet\")";
                case "HARNESSES" -> "net.minecraft.ShadowBlockItems.equipmentByDye(\"_harness\")";
                default -> throw new UsageException("unexpected equipment map: " + name);
            };
        }
        if (!("Lnet/minecraft/resources/ResourceKey;".equals(ft) || "net.minecraft.class_5321".equals(ft))) {
            return null;
        }
        // Fields are emitted alphabetically, so ROOT_ID can still be null here.
        if ("ROOT_ID".equals(name)) return "net.minecraft.ShadowBlockItems.EQUIPMENT_ROOT";
        return "net.minecraft.ShadowBlockItems.equipment(\"" + name.toLowerCase(java.util.Locale.ROOT) + "\")";
    }

    private static String tagKeyInitializer(ClassMapping c, FieldMapping f) {
        final String regPath = TAG_REGISTRIES.get(c.canonicalName);
        final String ft = fieldTypeTextSafe(f);
        if (regPath == null || ft == null
                || !("Lnet/minecraft/tags/TagKey;".equals(ft) || "net.minecraft.class_6862".equals(ft))) {
            return null;
        }
        final String name = f.primaryName();
        if (name == null || !name.matches("[A-Z][A-Z0-9_]*")) {
            return null;
        }
        final String lower = name.toLowerCase(java.util.Locale.ROOT);
        return "new net.minecraft.class_6862(new net.minecraft.class_5321("
                + "new net.minecraft.class_2960(\"minecraft\", \"root\"), "
                + "new net.minecraft.class_2960(\"minecraft\", \"" + regPath + "\")), "
                + "new net.minecraft.class_2960(\"minecraft\", \"" + lower + "\"))";
    }

    private static String fieldTypeTextSafe(FieldMapping f) {
        if (f == null) {
            return null;
        }
        // normalized canonical field type: "<class>#<field>:<type>" -> type
        if (f.canonicalKey != null) {
            final int colon = f.canonicalKey.lastIndexOf(':');
            if (colon > 0) {
                return f.canonicalKey.substring(colon + 1);
            }
        }
        return null;
    }

    /** Real initializer expression for static codec constants (null = keep default). */
    /**
     * Registries (class_7924) static constants: the generated class declares them but never runs
     * the real <clinit>, so mods reading e.g. {@code Registries.BLOCK} got null. Seed each
     * ResourceKey from its real registry path; ROOT_REGISTRY_NAME is the one Identifier field.
     */
    /**
     * Biomes (class_1972) static ResourceKey<Biome> constants: the generated class never runs
     * the real <clinit>, so Biomes.PLAINS and friends were null (critters passes them to its
     * spawn config). Every vanilla entry is register(<lowercase field name>).
     */
    private static String biomeKeyInitializer(String type, String primaryName) {
        if ("net.minecraft.class_5321".equals(type)) {
            return "net.minecraft.ShadowRegistryKeys.biomeKey(\"" + primaryName + "\")";
        }
        return codecFieldInitializer(type);
    }

    private static String registryKeyInitializer(String type, String primaryName) {
        if ("net.minecraft.class_5321".equals(type)) {
            return "net.minecraft.ShadowRegistryKeys.registryKey(\"" + primaryName + "\")";
        }
        if ("net.minecraft.class_2960".equals(type)) {
            return "new net.minecraft.class_2960(\"minecraft\", \"root\")";
        }
        return codecFieldInitializer(type);
    }

    private static String codecFieldInitializer(String type) {
        if ("com.mojang.serialization.Codec".equals(type)) {
            // MapCodec-backed, not Codec.STRING. Vanilla builds most static CODECs with
            // RecordCodecBuilder.mapCodec(...).codec(), whose runtime class is
            // MapCodec.MapCodecCodec; moderner-beta casts CarverConfiguration.CODEC to
            // MapCodec$MapCodecCodec and calls .codec().forGetter(...).
            // NOTE: MapCodec.unit("").codec() is NOT a MapCodecCodec - MapCodec$10 (unit)
            // overrides codec() to return the anonymous unit Codec (MapCodec$11), which is what
            // threw "MapCodec$11 cannot be cast to MapCodec$MapCodecCodec". Wrap unit explicitly.
            return "new com.mojang.serialization.MapCodec.MapCodecCodec("
                    + "com.mojang.serialization.MapCodec.unit(\"\"))";
        }
        if ("com.mojang.serialization.MapCodec".equals(type)) {
            // Must be a MapCodec whose codec() is a real MapCodecCodec with a non-null key
            // stream: big-globe wraps StructureSettings.CODEC via mapCodec.codec() and
            // AutoCodec's DFU2AutoCoder.getKeys() returns null for non-MapCodecCodec codecs
            // ("Coder must have keys"). See ShadowCodecs.emptyMapCodec().
            return "net.minecraft.ShadowCodecs.emptyMapCodec()";
        }
        if ("net.minecraft.class_9139".equals(type)) {
            return "new net.minecraft.class_10185._1()";
        }
        if ("net.minecraft.class_3542$class_7292".equals(type)
                || "net.minecraft.class_3542.class_7292".equals(type)
                || "net.minecraft.class_3542$class_8808".equals(type)
                || "net.minecraft.class_3542.class_8808".equals(type)) {
            return "new net.minecraft.class_3542.class_7292()";
        }
        return null;
    }

    private static String emittedSimpleName(String targetName) {
        String clsPart = simpleName(targetName);
        String[] chain = MappingSet.safeClassNameChain(clsPart);
        return chain[chain.length - 1];
    }

    private static String safeLabel(String label) {
        return label.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static String safeFileName(String simple) {
        return simple.replace('/', '_').replace('\\', '_');
    }

    private static String padding(int indent) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < indent; i++) {
            sb.append("    ");
        }
        return sb.toString();
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) {
            return "X";
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static boolean isValidSlashName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (String part : name.split("/")) {
            if (part.isEmpty() || !isValidIdent(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidIdent(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (!Character.isJavaIdentifierStart(name.charAt(0))) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeIdent(String name) {
        return MappingSet.safeIdent(name);
    }

    private static int paramCount(MappingSet set, MethodMapping m) {
        if (m.desc0 != null) {
            return MappingSet.splitMethodDesc(m.desc0).length - 1;
        }
        return m.namedParamTexts == null ? 0 : m.namedParamTexts.length;
    }

    private static String defaultValue(String type) {
        if (type.equals("boolean")) {
            return "false";
        }
        if (type.equals("char")) {
            return "0";
        }
        if (type.equals("byte") || type.equals("short") || type.equals("int")) {
            return "0";
        }
        if (type.equals("long")) {
            return "0L";
        }
        if (type.equals("float")) {
            return "0f";
        }
        if (type.equals("double")) {
            return "0d";
        }
        return "null";
    }
}
