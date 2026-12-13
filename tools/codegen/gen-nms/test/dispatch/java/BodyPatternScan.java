import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Real-bytecode body-pattern scanner for the shadow dispatch expansion (M-A, dispatch ABI v3).
 *
 * <p>Why this exists: the expanded curated spec may only list methods whose generated body is a
 * <b>replication of the real server bytecode</b>. This scanner proves that claim mechanically: it
 * reads the real 1.21.11 server jar with ASM, classifies the exact instruction sequence of every
 * dispatch-table method into a small set of semantics-preserving patterns, and either</p>
 *
 * <ul>
 *   <li>{@code scan <jar> <table.tsv> <out.tsv>} — emit the classification of every dispatch
 *       table entry (so the expansion list is derived from real bytecode, not guessed), or</li>
 *   <li>{@code verify <jar> <spec> <patterns.tsv>} — check every {@code java_native} line in the
 *       curated spec: the method must still have a recognised real-bytecode pattern, the pattern
 *       manifest must be current, and the rule shape recorded in the spec must match what the
 *       scanner found (a {@code stmts:} body must be a plain {@code putfield}/field-call method
 *       that returns the receiver, an {@code expr:java.lang.Math.sin} body must be a
 *       {@code Math.sin} delegation, a {@code singleton:} body must be {@code return this.f}).</li>
 * </ul>
 *
 * <p>Patterns recognised (the class must also have been the method's declared return type):</p>
 * <pre>
 *   EMPTY            void method whose whole real body is `return`
 *   SELF             `return this`
 *   STORE_SEQ        one or more `this.f = value` (value = an argument, a constant, or
 *                    Optional.of/Optional.ofNullable(argument)), then `return this`
 *   GETFIELD_RET     `return this.f` (single field read)
 *   CALL_ON_FIELD    `this.f.&lt;call&gt;(args...)` (return value discarded), then `return this`
 *   PURE_MATH        body that only loads its arguments and delegates to java.lang.Math.&lt;name&gt;
 *                    (the basis of the 0-JNI Mth.sin/cos/atan2 bodies)
 *   NONE             anything else — not eligible, the dispatcher keeps the loud UOE
 * </pre>
 */
public final class BodyPatternScan {

    // ---- tiny instruction model ----------------------------------------------------------
    private static final int T_ALOAD0 = 1;
    private static final int T_LOAD = 2;      // a local variable load; type char in `desc`
    private static final int T_CONST = 3;     // pushed constant; type char in `desc`
    private static final int T_PUTFIELD = 4;
    private static final int T_GETFIELD = 5;
    private static final int T_INVOKE = 6;
    private static final int T_POP = 7;
    private static final int T_RETURN = 8;
    private static final int T_ARETURN = 9;
    private static final int T_PRIM_RETURN = 10;
    private static final int T_CONVERT = 11;

    private static final class Op {
        final int kind;
        final int opcode;
        final int var;
        final String owner;
        final String name;
        final String desc;
        final Object cst;

        Op(int kind, int opcode, int var, String owner, String name, String desc, Object cst) {
            this.kind = kind;
            this.opcode = opcode;
            this.var = var;
            this.owner = owner;
            this.name = name;
            this.desc = desc;
            this.cst = cst;
        }
    }

    /** Classified pattern of one method. */
    static final class Pattern {
        final String kind;
        final StringBuilder detail = new StringBuilder();

        Pattern(String kind) {
            this.kind = kind;
        }

        boolean eligible() {
            return !"NONE".equals(kind);
        }

        @Override
        public String toString() {
            return kind + (detail.length() == 0 ? "" : ":" + detail);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: BodyPatternScan scan <serverJar> <table.tsv> <out.tsv>");
            System.err.println("       BodyPatternScan verify <serverJar> <spec> <patterns.tsv>");
            System.exit(2);
        }
        if ("scan".equals(args[0])) {
            if (args.length != 4) {
                throw new IllegalArgumentException("scan needs <serverJar> <table.tsv> <out.tsv>");
            }
            scan(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]));
        } else if ("scanall".equals(args[0])) {
            if (args.length != 3) {
                throw new IllegalArgumentException("scanall needs <serverJar> <out.tsv>");
            }
            scanAll(Paths.get(args[1]), Paths.get(args[2]));
        } else if ("verify".equals(args[0])) {
            if (args.length != 4) {
                throw new IllegalArgumentException("verify needs <serverJar> <spec> <patterns.tsv>");
            }
            verify(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]));
        } else {
            throw new IllegalArgumentException("unknown mode: " + args[0]);
        }
    }

    private static void scan(Path jar, Path table, Path out) throws IOException {
        // table.tsv row: id cls name desc fn  (fn == "nullptr" => unimplemented entry)
        Map<String, String> fn = new TreeMap<String, String>();
        Map<String, String> ids = new HashMap<String, String>();
        for (String[] p : readTable(table)) {
            String key = p[1] + "#" + p[2] + ":" + p[3];
            fn.put(key, p[4]);
            ids.put(key, p[0]);
        }
        Map<String, Pattern> db = scanJar(jar);
        StringBuilder sb = new StringBuilder(1 << 20);
        sb.append("# real-bytecode body patterns for every dispatch-table method (M-A shadow expansion)\n");
        sb.append("# columns: id, class, name, desc, tableFn, pattern\n");
        int eligible = 0;
        int unimplementedEligible = 0;
        TreeMap<String, Integer> byKind = new TreeMap<String, Integer>();
        for (Map.Entry<String, String> e : fn.entrySet()) {
            String key = e.getKey();
            Pattern pat = db.get(key);
            if (pat == null) {
                continue;
            }
            if (pat.eligible()) {
                eligible++;
                if ("nullptr".equals(e.getValue())) {
                    unimplementedEligible++;
                }
                Integer c = byKind.get(pat.kind);
                byKind.put(pat.kind, c == null ? 1 : c + 1);
            }
            int hash = key.indexOf('#');
            int colon = key.indexOf(':', hash);
            sb.append(ids.get(key)).append('\t').append(key, 0, hash).append('\t')
                    .append(key, hash + 1, colon).append('\t').append(key, colon + 1,
                            key.length()).append('\t').append(e.getValue()).append('\t')
                    .append(pat).append('\n');
        }
        sb.insert(0, "");
        StringBuilder header = new StringBuilder(256);
        header.append("# table entries scanned=").append(fn.size())
                .append(" eligible=").append(eligible)
                .append(" eligible-and-unimplemented=").append(unimplementedEligible).append('\n');
        for (Map.Entry<String, Integer> e : byKind.entrySet()) {
            header.append("#   ").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, (header + sb.toString()).getBytes(StandardCharsets.UTF_8));
        System.out.println("[scan] table entries=" + fn.size() + " eligible=" + eligible
                + " eligible-and-unimplemented=" + unimplementedEligible);
        for (Map.Entry<String, Integer> e : byKind.entrySet()) {
            System.out.println("[scan]   " + e.getKey() + "=" + e.getValue());
        }
        System.out.println("[scan] -> " + out.toAbsolutePath());
    }

    /** Survey mode: every eligible pattern in the jar (used to rank expansion candidates). */
    private static void scanAll(Path jar, Path out) throws IOException {
        Map<String, Pattern> db = scanJar(jar);
        List<String> rows = new ArrayList<String>();
        for (Map.Entry<String, Pattern> e : new TreeMap<String, Pattern>(db).entrySet()) {
            if (!e.getValue().eligible()) {
                continue;
            }
            String key = e.getKey();
            int hash = key.indexOf('#');
            int colon = key.indexOf(':', hash);
            rows.add(key.substring(0, hash) + "\t" + key.substring(hash + 1, colon) + "\t"
                    + key.substring(colon + 1) + "\t" + e.getValue());
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, rows, StandardCharsets.UTF_8);
        System.out.println("[scanall] eligible methods=" + rows.size() + " -> " + out);
    }

    /**
     * Read dispatch-table rows from either the generated C++ header (id/class/name/descriptor/
     * handler) or a pre-parsed TSV dump, so the e2e can call this scanner directly on the
     * generator output.  Returns rows of {id, cls, name, desc, fn}.
     */
    private static java.util.List<String[]> readTable(Path table) throws IOException {
        String text = new String(Files.readAllBytes(table), StandardCharsets.UTF_8);
        java.util.List<String[]> rows = new java.util.ArrayList<String[]>();
        if (text.contains("{ 0x") && text.contains("MC_SHADOW_TABLE_COUNT")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "\\{ 0x([0-9A-Fa-f]+)u, 0x[0-9A-Fa-f]+u, \"((?:[^\"\\\\]|\\\\.)*)\", "
                    + "\"((?:[^\"\\\\]|\\\\.)*)\", \"((?:[^\"\\\\]|\\\\.)*)\", "
                    + "(\\w+) \\},").matcher(text);
            while (m.find()) {
                rows.add(new String[] {m.group(1), m.group(2), m.group(3), m.group(4),
                        m.group(5)});
            }
            return rows;
        }
        for (String raw : Files.readAllLines(table, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] p = line.split("\t");
            if (p.length == 5) {
                rows.add(p);
            }
        }
        return rows;
    }

    private static void verify(Path jar, Path spec, Path patterns) throws IOException {
        Map<String, String> patternOf = new HashMap<String, String>();
        for (String raw : Files.readAllLines(patterns, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] p = line.split("\t");
            if (p.length < 6) {
                continue;
            }
            patternOf.put(p[1] + "#" + p[2] + ":" + p[3], p[5]);
        }
        Map<String, Pattern> db = scanJar(jar);
        int javaNative = 0;
        int ok = 0;
        List<String> failures = new ArrayList<String>();
        for (String raw : Files.readAllLines(spec, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] p = line.split("\t");
            if (p.length < 3 || !"java_native".equals(p[1].trim())) {
                continue;
            }
            javaNative++;
            String key = p[0].trim();
            String rule = p[2].trim();
            Pattern real = db.get(key);
            String scanned = patternOf.get(key);
            String problem = null;
            if (real == null) {
                problem = "method not found in the real server jar";
            } else if (rule.startsWith("algo:")) {
                // Hand-verified algorithm replica (e.g. the real Mth.sin SIN-table lookup):
                // the pattern is not a trivial transformation, so the check is existence plus
                // the e2e ground-truth parity table (test/dispatch/java/mth-expected.tsv) which
                // was produced by calling the REAL server class with the same inputs.
            } else if (!real.eligible()) {
                problem = "real bytecode is not a recognised semantics-preserving pattern";
            } else if (scanned == null) {
                problem = "not in the pattern manifest (run scan first)";
            } else if (!scanned.equals(real.toString())) {
                problem = "pattern manifest is stale: manifest=" + scanned + " real=" + real;
            } else if (rule.startsWith("stmts:") && !"STORE_SEQ".equals(real.kind)
                    && !"CALL_ON_FIELD".equals(real.kind) && !"EMPTY".equals(real.kind)) {
                problem = "stmts: body but real pattern is " + real.kind;
            } else if (rule.startsWith("expr:")) {
                if (!"PURE_MATH".equals(real.kind) && !"STORE_SEQ".equals(real.kind)
                        && !"SELF".equals(real.kind) && !"GETFIELD_RET".equals(real.kind)) {
                    problem = "expr: body but real pattern is " + real.kind;
                } else if (rule.contains("java.lang.Math.")) {
                    int at = real.detail.indexOf("java/lang/Math.");
                    if (at < 0) {
                        problem = "Math delegation target missing from pattern detail";
                    } else {
                        String target = real.detail.substring(at + "java/lang/Math.".length());
                        int open = target.indexOf('(');
                        String mathName = open < 0 ? target : target.substring(0, open);
                        if (!rule.contains("Math." + mathName + ".")) {
                            problem = "Math body does not call the real delegation target Math."
                                    + mathName;
                        }
                    }
                }
            } else if (rule.startsWith("singleton:") && !"GETFIELD_RET".equals(real.kind)) {
                problem = "singleton body but real pattern is " + real.kind;
            }
            if (problem == null) {
                ok++;
            } else {
                failures.add(key + " -> " + problem);
            }
        }
        for (String f : failures) {
            System.out.println("FAIL java-native-bytecode " + f);
        }
        System.out.println("[verify] java_native lines=" + javaNative + " bytecode-verified=" + ok
                + " failed=" + failures.size());
        if (!failures.isEmpty()) {
            System.exit(1);
        }
    }

    // ---- class file scanning -------------------------------------------------------------

    private static Map<String, Pattern> scanJar(Path jarPath) throws IOException {
        final Map<String, Pattern> db = new HashMap<String, Pattern>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || !name.startsWith("net/minecraft/")
                        || name.startsWith("net/minecraft/client/")) {
                    continue;
                }
                try (java.io.InputStream in = zip.getInputStream(entry)) {
                    new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                        String owner;

                        @Override
                        public void visit(int version, int access, String name2, String signature,
                                String superName, String[] interfaces) {
                            owner = name2;
                        }

                        @Override
                        public MethodVisitor visitMethod(int access, String name2, String desc,
                                String signature, String[] exceptions) {
                            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                                return null;
                            }
                            final String methodOwner = owner;
                            final boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
                            return new MethodVisitor(Opcodes.ASM9) {
                                final List<Op> ops = new ArrayList<Op>();
                                boolean complex;

                                private void add(Op op) {
                                    if (!complex) {
                                        ops.add(op);
                                    }
                                }

                                @Override
                                public void visitInsn(int opcode) {
                                    if (opcode == Opcodes.RETURN) {
                                        add(new Op(T_RETURN, opcode, 0, null, null, null, null));
                                    } else if (opcode == Opcodes.ARETURN) {
                                        add(new Op(T_ARETURN, opcode, 0, null, null, null, null));
                                    } else if (opcode == Opcodes.POP) {
                                        add(new Op(T_POP, opcode, 0, null, null, null, null));
                                    } else if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) {
                                        add(new Op(T_CONST, opcode, 0, null, null, "I",
                                                Integer.valueOf(opcode - Opcodes.ICONST_0)));
                                    } else if (opcode == Opcodes.LCONST_0 || opcode == Opcodes.LCONST_1) {
                                        add(new Op(T_CONST, opcode, 0, null, null, "J",
                                                Long.valueOf(opcode - Opcodes.LCONST_0)));
                                    } else if (opcode >= Opcodes.FCONST_0 && opcode <= Opcodes.FCONST_2) {
                                        add(new Op(T_CONST, opcode, 0, null, null, "F",
                                                Float.valueOf((float) (opcode - Opcodes.FCONST_0))));
                                    } else if (opcode == Opcodes.DCONST_0 || opcode == Opcodes.DCONST_1) {
                                        add(new Op(T_CONST, opcode, 0, null, null, "D",
                                                Double.valueOf((double) (opcode - Opcodes.DCONST_0))));
                                    } else if (opcode == Opcodes.IRETURN || opcode == Opcodes.LRETURN
                                            || opcode == Opcodes.FRETURN || opcode == Opcodes.DRETURN) {
                                        add(new Op(T_PRIM_RETURN, opcode, 0, null, null, null, null));
                                    } else if ((opcode >= Opcodes.I2L && opcode <= Opcodes.I2S)
                                            || opcode == Opcodes.D2F || opcode == Opcodes.D2I
                                            || opcode == Opcodes.D2L
                                            || opcode == Opcodes.F2D || opcode == Opcodes.F2I
                                            || opcode == Opcodes.F2L
                                            || opcode == Opcodes.L2D || opcode == Opcodes.L2F
                                            || opcode == Opcodes.L2I) {
                                        add(new Op(T_CONVERT, opcode, 0, null, null, null, null));
                                    } else {
                                        complex = true;
                                    }
                                }

                                @Override
                                public void visitVarInsn(int opcode, int var) {
                                    int kind;
                                    char type;
                                    if (opcode == Opcodes.ALOAD) {
                                        kind = var == 0 ? T_ALOAD0 : T_LOAD;
                                        type = 'A';
                                    } else if (opcode == Opcodes.ILOAD) {
                                        kind = T_LOAD;
                                        type = 'I';
                                    } else if (opcode == Opcodes.LLOAD) {
                                        kind = T_LOAD;
                                        type = 'J';
                                    } else if (opcode == Opcodes.FLOAD) {
                                        kind = T_LOAD;
                                        type = 'F';
                                    } else if (opcode == Opcodes.DLOAD) {
                                        kind = T_LOAD;
                                        type = 'D';
                                    } else {
                                        complex = true;
                                        return;
                                    }
                                    add(new Op(kind, opcode, var, null, null, String.valueOf(type),
                                            null));
                                }

                                @Override
                                public void visitIntInsn(int opcode, int operand) {
                                    if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) {
                                        add(new Op(T_CONST, opcode, 0, null, null, "I",
                                                Integer.valueOf(operand)));
                                    } else {
                                        complex = true;
                                    }
                                }

                                @Override
                                public void visitLdcInsn(Object value) {
                                    String type;
                                    if (value instanceof Integer) {
                                        type = "I";
                                    } else if (value instanceof Long) {
                                        type = "J";
                                    } else if (value instanceof Float) {
                                        type = "F";
                                    } else if (value instanceof Double) {
                                        type = "D";
                                    } else {
                                        complex = true;
                                        return;
                                    }
                                    add(new Op(T_CONST, Opcodes.LDC, 0, null, null, type, value));
                                }

                                @Override
                                public void visitFieldInsn(int opcode, String owner2, String name2,
                                        String desc2) {
                                    if (opcode == Opcodes.PUTFIELD || opcode == Opcodes.GETFIELD) {
                                        add(new Op(opcode == Opcodes.PUTFIELD ? T_PUTFIELD
                                                : T_GETFIELD, opcode, 0, owner2, name2, desc2, null));
                                    } else {
                                        complex = true;
                                    }
                                }

                                @Override
                                public void visitMethodInsn(int opcode, String owner2,
                                        String name2, String desc2, boolean itf) {
                                    add(new Op(T_INVOKE, opcode, 0, owner2, name2, desc2, null));
                                }

                                @Override
                                public void visitInvokeDynamicInsn(String name2, String desc2,
                                        Handle bsm, Object... args2) {
                                    complex = true;
                                }

                                @Override
                                public void visitJumpInsn(int opcode, Label label) {
                                    complex = true;
                                }

                                @Override
                                public void visitTypeInsn(int opcode, String type) {
                                    complex = true;
                                }

                                @Override
                                public void visitTableSwitchInsn(int min, int max, Label dflt,
                                        Label... labels) {
                                    complex = true;
                                }

                                @Override
                                public void visitLookupSwitchInsn(Label dflt, int[] keys,
                                        Label[] labels) {
                                    complex = true;
                                }

                                @Override
                                public void visitIincInsn(int var, int increment) {
                                    complex = true;
                                }

                                @Override
                                public void visitTryCatchBlock(Label start, Label end,
                                        Label handler, String type) {
                                    complex = true;
                                }

                                @Override
                                public void visitEnd() {
                                    boolean bridge = (access & (Opcodes.ACC_SYNTHETIC
                                            | Opcodes.ACC_BRIDGE)) != 0;
                                    // Complex methods are recorded as NONE (not skipped): the
                                    // curated `algo:` rules must still prove the method exists.
                                    Pattern pat = bridge ? null
                                            : (complex ? new Pattern("NONE")
                                                    : classify(methodOwner, isStatic, name2, desc, ops));
                                    if (pat != null) {
                                        db.put(methodOwner + "#" + name2 + ":" + desc, pat);
                                    }
                                }
                            };
                        }
                    }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
            }
        }
        return db;
    }

    // ---- pattern classification ----------------------------------------------------------

    private static Pattern classify(String owner, boolean isStatic, String name, String desc,
            List<Op> ops) {
        String ret = desc.substring(desc.indexOf(')') + 1);
        Pattern math = classifyPureMath(isStatic, ret, ops);
        if (math != null) {
            return math;
        }
        if (isStatic) {
            return new Pattern("NONE");
        }
        if (ret.equals("V")) {
            if (ops.size() == 1 && ops.get(0).kind == T_RETURN) {
                return new Pattern("EMPTY");
            }
            return new Pattern("NONE");
        }
        // GETFIELD_RET: [aload0, getfield this.f, areturn] — returns `this.<field>`, so the
        // return type is the FIELD type (not necessarily the owner type).
        if (ops.size() == 3 && ops.get(0).kind == T_ALOAD0 && ops.get(1).kind == T_GETFIELD
                && ops.get(2).kind == T_ARETURN && owner.equals(ops.get(1).owner)
                && ret.equals(ops.get(1).desc)) {
            Pattern p = new Pattern("GETFIELD_RET");
            p.detail.append(ops.get(1).owner).append('/').append(ops.get(1).name).append(':')
                    .append(ops.get(1).desc);
            return p;
        }
        if (!ret.equals("L" + owner + ";")) {
            return new Pattern("NONE");
        }
        if (ops.size() == 2 && ops.get(0).kind == T_ALOAD0 && ops.get(1).kind == T_ARETURN) {
            return new Pattern("SELF");
        }
        Pattern store = classifyStoreSeq(owner, ret, ops);
        if (store != null) {
            return store;
        }
        Pattern call = classifyCallOnField(desc, ops);
        if (call != null) {
            return call;
        }
        return new Pattern("NONE");
    }

    /** `this.f = value; ...; return this` where value = arg / const / Optional.of(arg). */
    private static Pattern classifyStoreSeq(String owner, String ret, List<Op> ops) {
        if (ops.size() < 4 || ops.get(ops.size() - 1).kind != T_ARETURN
                || ops.get(ops.size() - 2).kind != T_ALOAD0) {
            return null;
        }
        int end = ops.size() - 2;
        int i = 0;
        StringBuilder detail = new StringBuilder();
        StringBuilder values = new StringBuilder();
        int stores = 0;
        while (i < end) {
            if (ops.get(i).kind != T_ALOAD0) {
                return null;
            }
            i++;
            if (i >= end) {
                return null;
            }
            Op value = ops.get(i);
            String expr;
            String valueType;
            Object constValue = null;
            boolean optional = value.kind == T_LOAD && i + 1 < end
                    && ops.get(i + 1).kind == T_INVOKE
                    && "java/util/Optional".equals(ops.get(i + 1).owner)
                    && ("of".equals(ops.get(i + 1).name) || "ofNullable".equals(ops.get(i + 1).name))
                    && ops.get(i + 1).opcode == Opcodes.INVOKESTATIC;
            if (optional) {
                if (!"A".equals(value.desc)) {
                    return null;
                }
                expr = "optional(arg" + (value.var - 1) + "," + ops.get(i + 1).name + ")";
                valueType = "O";
                i += 2;
            } else if (value.kind == T_LOAD) {
                expr = "arg" + (value.var - 1);
                valueType = value.desc;
                i++;
            } else if (value.kind == T_CONST) {
                constValue = value.cst;
                expr = "const";
                valueType = value.desc;
                i++;
            } else {
                return null;
            }
            if (i >= end || ops.get(i).kind != T_PUTFIELD) {
                return null;
            }
            Op put = ops.get(i);
            i++;
            if (!owner.equals(put.owner)) {
                return null;
            }
            if (!typeFits(valueType, put.desc)) {
                return null;
            }
            if (constValue != null) {
                expr = "const" + constLiteralServer(constValue, put.desc);
            }
            if (stores > 0) {
                detail.append(',');
                values.append(',');
            }
            detail.append(put.name).append('=').append(expr);
            values.append(valueType);
            stores++;
        }
        if (stores == 0) {
            return null;
        }
        Pattern p = new Pattern("STORE_SEQ");
        p.detail.append(detail).append("|types=").append(values);
        return p;
    }

    /** Format a pushed constant as a Java literal that fits the real FIELD descriptor. */
    private static String constLiteralServer(Object value, String fieldDesc) {
        String d = fieldDesc;
        if (d.startsWith("[")) {
            return "null";
        }
        if ("Z".equals(d)) {
            return String.valueOf(((Number) value).intValue() != 0);
        }
        if ("B".equals(d)) {
            return "(byte) " + ((Number) value).intValue();
        }
        if ("S".equals(d)) {
            return "(short) " + ((Number) value).intValue();
        }
        if ("C".equals(d)) {
            return "(char) " + ((Number) value).intValue();
        }
        if ("J".equals(d)) {
            return value + "L";
        }
        if ("F".equals(d)) {
            return java.lang.Float.toString(((Number) value).floatValue()) + "F";
        }
        if ("D".equals(d)) {
            return java.lang.Double.toString(((Number) value).doubleValue()) + "D";
        }
        return String.valueOf(((Number) value).intValue());
    }

    private static boolean typeFits(String valueType, String fieldDesc) {
        if ("O".equals(valueType)) {
            return "Ljava/util/Optional;".equals(fieldDesc);
        }
        if (fieldDesc.startsWith("[") || fieldDesc.startsWith("L")) {
            return "A".equals(valueType);
        }
        return String.valueOf(fieldDesc.charAt(0)).equals(valueType);
    }

    /** `this.f.<call>(args...)` (result discarded), then `return this`. */
    private static Pattern classifyCallOnField(String desc, List<Op> ops) {
        if (ops.size() < 6 || ops.get(0).kind != T_ALOAD0 || ops.get(1).kind != T_GETFIELD
                || ops.get(ops.size() - 1).kind != T_ARETURN
                || ops.get(ops.size() - 2).kind != T_ALOAD0) {
            return null;
        }
        int i = 2;
        int arg = 1;
        while (i < ops.size() - 2 && ops.get(i).kind == T_LOAD) {
            if (ops.get(i).var != arg) {
                return null;
            }
            arg++;
            i++;
        }
        if (i >= ops.size() - 2 || ops.get(i).kind != T_INVOKE) {
            return null;
        }
        Op call = ops.get(i);
        i++;
        String callRet = call.desc.substring(call.desc.indexOf(')') + 1);
        if (!callRet.equals("V")) {
            if (i >= ops.size() - 2 || ops.get(i).kind != T_POP) {
                return null;
            }
            i++;
        }
        if (i != ops.size() - 2) {
            return null;
        }
        Pattern p = new Pattern("CALL_ON_FIELD");
        p.detail.append(ops.get(1).name).append(':').append(ops.get(1).desc).append("->")
                .append(call.owner).append('.').append(call.name).append(call.desc);
        return p;
    }

    private static Pattern classifyPureMath(boolean isStatic, String ret, List<Op> ops) {
        if (!isStatic || ops.size() < 3) {
            return null;
        }
        if (ops.get(ops.size() - 1).kind != T_PRIM_RETURN) {
            return null;
        }
        int i = 0;
        int arg = 0;
        for (; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.kind == T_LOAD) {
                if (op.var != arg) {
                    return null;
                }
                arg++;
            } else {
                break;
            }
        }
        if (i >= ops.size() || ops.get(i).kind != T_INVOKE
                || ops.get(i).opcode != Opcodes.INVOKESTATIC
                || !"java/lang/Math".equals(ops.get(i).owner)) {
            return null;
        }
        Op call = ops.get(i);
        i++;
        while (i < ops.size() - 1 && ops.get(i).kind == T_CONVERT) {
            i++;
        }
        if (i != ops.size() - 1) {
            return null;
        }
        Pattern p = new Pattern("PURE_MATH");
        p.detail.append(call.owner).append('.').append(call.name).append(call.desc);
        return p;
    }
}
