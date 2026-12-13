// ============================================================================
//  API 面扫描 + 壳生成器（P1.5：全类型壳）
//
//  输入：paper-api.jar
//  输出：① api-index.json（类/方法/字段清单）
//        ② 接口/class/enum/record/annotation 壳源码（可编译）
//
//  依赖：JDK 自带的 jdk.internal.org.objectweb.asm（java.base 内），
//        运行需 --add-exports java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED。
//        目的：零外部依赖、秒级扫描 2200+ 类。
// ============================================================================
package mcchajian.codegen;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import jdk.internal.org.objectweb.asm.AnnotationVisitor;
import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.FieldVisitor;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import jdk.internal.org.objectweb.asm.Opcodes;
import jdk.internal.org.objectweb.asm.RecordComponentVisitor;
import jdk.internal.org.objectweb.asm.Type;

public final class ApiGen {

    // ---------------------------------------------------------------- 数据模型
    record FieldInfo(String name, String desc, String sig, int access, Object constant) {}
    record MethodInfo(String name, String desc, String sig, int access, String[] exceptions, String annDefault) {}
    record ClassInfo(String name, int access, String superName, String[] interfaces,
                     String sig, List<FieldInfo> fields, List<MethodInfo> methods,
                     List<String[]> inners, List<String[]> recordComponents) {
        boolean isInterface()  { return (access & Opcodes.ACC_INTERFACE) != 0; }
        boolean isAnnotation() { return (access & Opcodes.ACC_ANNOTATION) != 0; }
        boolean isEnum()       { return (access & Opcodes.ACC_ENUM) != 0; }
        boolean isRecord()     { return "java.lang.Record".equals(superName); }
        boolean isPublic()     { return (access & Opcodes.ACC_PUBLIC) != 0; }
    }

    private static final List<ClassInfo> CLASSES = new ArrayList<>();
    private static final java.util.Set<String> SKIP_FQN = new java.util.HashSet<>();
    private static final Map<String, ClassInfo> BY_NAME = new HashMap<>();
    private static final Map<String, Integer> INNER_ACCESS = new HashMap<>();
    private static final Set<String> GEN_SOURCE = new HashSet<>();
    private static ClassLoader DEP_LOADER;
    /** A 类接线（task-120）：org.bukkit.Material 是否已真实化生成（收尾时补出 MaterialProps）。 */
    private static boolean emittedMaterial = false;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ApiGen <paper-api.jar> <outDir> [--index <json>] [--cp <classpath>] [--skip-list <file>]");
            System.exit(2);
        }
        Path jar = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Path index = null;
        Path skipList = null;
        String cp = null;
        for (int i = 2; i < args.length; i++) {
            if ("--index".equals(args[i]) && i + 1 < args.length) index = Path.of(args[++i]);
            else if ("--cp".equals(args[i]) && i + 1 < args.length) cp = args[++i];
            else if ("--skip-list".equals(args[i]) && i + 1 < args.length) skipList = Path.of(args[++i]);
        }
        if (skipList != null && Files.exists(skipList)) {
            for (String line : Files.readAllLines(skipList, StandardCharsets.UTF_8)) {
                String n = line.trim();
                if (!n.isEmpty() && !n.startsWith("#")) SKIP_FQN.add(n);
            }
            System.err.printf("[scan] skip-list: %d FQN%n", SKIP_FQN.size());
        }
        if (!Files.exists(jar)) { System.err.println("jar not found: " + jar); System.exit(2); }

        // 未显式提供 --cp 时，按 <jar>/../../tools/codegen/deps-cp.txt 自动定位依赖
        // （仅用于反射探测外部超类构造器；缺失时退化为隐式 super()）。
        if (cp == null || cp.isEmpty()) {
            try {
                Path jp = jar.toAbsolutePath().getParent();          // .../reference/api
                Path cand = jp.getParent().getParent().resolve("tools/codegen/deps-cp.txt");
                if (Files.exists(cand)) cp = Files.readString(cand, StandardCharsets.UTF_8).replace("\"", "").trim();
            } catch (RuntimeException ignored) { }
        }

        scan(jar);
        for (ClassInfo c : CLASSES) BY_NAME.put(c.name(), c);
        for (ClassInfo c : CLASSES) GEN_SOURCE.add(c.name().replace('$', '.'));
        for (ClassInfo c : CLASSES) {
            for (String[] ic : c.inners()) {
                try { INNER_ACCESS.put(ic[0], Integer.parseInt(ic[3])); } catch (RuntimeException ignored) { }
            }
        }
        initLoader(cp);

        long ifaces = CLASSES.stream().filter(ClassInfo::isInterface).count();
        long methods = CLASSES.stream().mapToLong(c -> c.methods().size()).sum();
        long fields = CLASSES.stream().mapToLong(c -> c.fields().size()).sum();
        System.err.printf("[scan] classes=%d interfaces=%d methods=%d fields=%d%n",
                CLASSES.size(), ifaces, methods, fields);

        if (index != null) writeIndex(index);

        int nIface = 0, nClass = 0, nEnum = 0, nRec = 0, nAnn = 0;
        int files = 0, skipped = 0, failed = 0, recFallback = 0, nested = 0;
        for (ClassInfo c : CLASSES) {
            if (c.name().contains("$")) { nested++; continue; }   // 嵌套类型内联，不出文件
            if ((c.access() & Opcodes.ACC_SYNTHETIC) != 0) { skipped++; continue; }
            String kind = kindOf(c);
            if ("record".equals(kind) && c.recordComponents().isEmpty()) {
                // 零组件 record 合法（record X()），保留为 record，不退化为 class
                // （class 不能 extends java.lang.Record）
            }
            String src;
            try { src = emitTop(c, kind); }
            catch (RuntimeException ex) { failed++; System.err.println("[skip-bad] " + c.name() + " : " + ex); continue; }
            if (src == null) { skipped++; continue; }
            Path f = out.resolve(c.name().replace('.', '/') + ".java");
            Files.createDirectories(f.getParent());
            Files.writeString(f, src, StandardCharsets.UTF_8);
            files++;
            switch (kind) {
                case "interface"  -> nIface++;
                case "enum"       -> nEnum++;
                case "record"     -> nRec++;
                case "annotation" -> nAnn++;
                default           -> nClass++;
            }
        }
        if (emittedMaterial) {
            // A 类接线（task-120）：Material 数据属性的运行时桥。数据真源仍是 C++ 注册表，
            // 本文件不含任何方块数据，只做「首次访问反射解析 java/rt RegAttrs -> 缓存数组」。
            final Path mp = out.resolve("org/bukkit/MaterialProps.java");
            Files.createDirectories(mp.getParent());
            Files.writeString(mp, MATERIAL_PROPS_SOURCE, StandardCharsets.UTF_8);
            files++;
        }
        System.err.printf("[emit] interfaces=%d classes=%d enums=%d records=%d annotations=%d "
                        + "files=%d skipped=%d nested=%d sigfail=%d record_fallback=%d -> %s%n",
                nIface, nClass, nEnum, nRec, nAnn, files, skipped, nested, failed, recFallback,
                out.toAbsolutePath());
    }

    private static String kindOf(ClassInfo c) {
        if (c.isAnnotation()) return "annotation";
        if (c.isInterface())  return "interface";
        if (c.isEnum())       return "enum";
        if (c.isRecord())     return "record";
        return "class";
    }

    private static void initLoader(String cp) {
        if (cp == null || cp.isEmpty()) return;
        try {
            String[] parts = cp.split(";");
            List<URL> urls = new ArrayList<>();
            for (String p : parts) {
                String s = p.trim();
                if (s.isEmpty()) continue;
                Path path = Path.of(s);
                if (Files.exists(path)) urls.add(path.toUri().toURL());
            }
            DEP_LOADER = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader());
        } catch (Exception ignored) {
            DEP_LOADER = null;
        }
    }

    // ---------------------------------------------------------------- 扫描
    private static void scan(Path jar) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(jar))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String n = e.getName();
                if (!n.endsWith(".class")) continue;
                String base = n.substring(0, n.length() - 6);
                if (base.equals("module-info") || base.equals("package-info") || base.endsWith("/package-info")) continue;
                final String fqn = base.replace('/', '.');
                boolean skip = false;
                for (String s : SKIP_FQN) {
                    if (fqn.equals(s) || fqn.startsWith(s + "$")) { skip = true; break; }
                }
                if (skip) continue;
                byte[] bytes = zis.readAllBytes();
                Collector col = new Collector();
                new ClassReader(bytes).accept(col, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                if (col.info != null) CLASSES.add(col.info);
            }
        }
    }

    private static final class Collector extends ClassVisitor {
        ClassInfo info;
        final List<FieldInfo> fields = new ArrayList<>();
        final List<MethodInfo> methods = new ArrayList<>();
        final Map<Integer, String> annDefaults = new HashMap<>();
        String name, superName, sig;
        int access;
        String[] itfs = new String[0];
        final List<String[]> inners = new ArrayList<>();
        final List<String[]> recs = new ArrayList<>();

        Collector() { super(Opcodes.ASM9); }

        @Override public void visit(int v, int access, String name, String sig, String superName, String[] itfs) {
            this.name = name.replace('/', '.');
            this.access = access;
            this.sig = sig;
            this.superName = superName == null ? null : superName.replace('/', '.');
            if (itfs != null) {
                this.itfs = new String[itfs.length];
                for (int i = 0; i < itfs.length; i++) this.itfs[i] = itfs[i].replace('/', '.');
            }
        }

        @Override public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
            if ((access & Opcodes.ACC_SYNTHETIC) == 0) {
                fields.add(new FieldInfo(name, desc, sig, access, value));
            }
            return null;
        }

        @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
            if ((access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) != 0) return null;
            if (name.startsWith("<")) return null;
            final int idx = methods.size();
            methods.add(new MethodInfo(name, desc, sig, access, ex, null));
            return new MethodVisitor(Opcodes.ASM9) {
                @Override public AnnotationVisitor visitAnnotationDefault() {
                    return new DefaultVisitor(s -> annDefaults.put(idx, s));
                }
            };
        }

        @Override public RecordComponentVisitor visitRecordComponent(String name, String desc, String sig) {
            recs.add(new String[]{ name, desc, sig });
            return null;
        }

        @Override public void visitInnerClass(String name, String outer, String inner, int access) {
            if (outer != null) inners.add(new String[]{name.replace('/', '.'), outer.replace('/', '.'), inner, String.valueOf(access)});
        }

        @Override public void visitEnd() {
            List<MethodInfo> ms = new ArrayList<>(methods.size());
            for (int i = 0; i < methods.size(); i++) {
                MethodInfo m = methods.get(i);
                String d = annDefaults.get(i);
                ms.add(d == null ? m : new MethodInfo(m.name(), m.desc(), m.sig(), m.access(), m.exceptions(), d));
            }
            info = new ClassInfo(name, access, superName, itfs, sig, List.copyOf(fields),
                    List.copyOf(ms), List.copyOf(inners), List.copyOf(recs));
        }
    }

    // ---------------------------------------------------------------- 索引 JSON
    private static void writeIndex(Path out) throws IOException {
        Files.createDirectories(out.toAbsolutePath().getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8))) {
            w.println("{");
            w.println("  \"generated_by\": \"ApiGen/0.2\",");
            w.println("  \"classes\": [");
            for (int i = 0; i < CLASSES.size(); i++) {
                ClassInfo c = CLASSES.get(i);
                w.printf("    {\"name\":%s,\"access\":%d,\"super\":%s,\"interfaces\":[%s],\"methods\":[",
                        q(c.name()), c.access(), c.superName() == null ? "null" : q(c.superName()),
                        joinQ(c.interfaces()));
                for (int j = 0; j < c.methods().size(); j++) {
                    MethodInfo m = c.methods().get(j);
                    w.printf("%s{\"name\":%s,\"desc\":%s,\"sig\":%s,\"access\":%d,\"throws\":[%s]}",
                            j == 0 ? "" : ",", q(m.name()), q(m.desc()),
                            m.sig() == null ? "null" : q(m.sig()), m.access(), joinQ(m.exceptions() == null ? new String[0] : m.exceptions()));
                }
                w.print("],\"fields\":[");
                for (int j = 0; j < c.fields().size(); j++) {
                    FieldInfo f = c.fields().get(j);
                    w.printf("%s{\"name\":%s,\"desc\":%s}", j == 0 ? "" : ",", q(f.name()), q(f.desc()));
                }
                w.printf("]}%s%n", i + 1 == CLASSES.size() ? "" : ",");
            }
            w.println("  ]");
            w.println("}");
        }
    }

    private static String joinQ(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) sb.append(','); sb.append(q(a[i].replace('/', '.'))); }
        return sb.toString();
    }

    private static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"'  -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default   -> sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    // ---------------------------------------------------------------- 顶层分发
    private static String emitTop(ClassInfo c, String kind) {
        int dot = c.name().lastIndexOf('.');
        String pkg = dot > 0 ? c.name().substring(0, dot) : "";
        String pkgPrefix = pkg.isEmpty() ? "" : "package " + pkg + ";\n\n";
        return switch (kind) {
            case "interface"  -> emitInterface(c, 0);              // 旧逻辑自带 package
            case "annotation" -> pkgPrefix + emitAnnotation(c, 0, false);
            case "enum"       -> pkgPrefix + emitEnumFull(c, 0, false);
            case "record"     -> pkgPrefix + emitRecord(c, 0, false);
            default           -> pkgPrefix + emitClass(c, 0, false);
        };
    }

    private static String memberPrefix(ClassInfo c, boolean nested) {
        StringBuilder sb = new StringBuilder();
        if (nested) {
            sb.append("public ");
            if (isStaticNested(c)) sb.append("static ");
        } else if (c.isPublic()) {
            sb.append("public ");
        }
        return sb.toString();
    }

    private static boolean isStaticNested(ClassInfo c) {
        Integer a = INNER_ACCESS.get(c.name());
        return a != null && (a & Opcodes.ACC_STATIC) != 0;
    }

    private static String classPrefix(ClassInfo c, boolean nested) {
        StringBuilder sb = new StringBuilder(memberPrefix(c, nested));
        if ((c.access() & Opcodes.ACC_ABSTRACT) != 0) sb.append("abstract ");
        else if ((c.access() & Opcodes.ACC_FINAL) != 0) sb.append("final ");
        return sb.toString();
    }

    // ---------------------------------------------------------------- class 壳
    private static String emitClass(ClassInfo c, int indent, boolean nested) {
        String pad = "    ".repeat(indent);
        String member = pad + "    ";
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append(classPrefix(c, nested)).append("class ").append(shortName(c.name()));
        if (c.sig() != null) sb.append(typeParamsOf(c.sig()));
        List<String> supers = classSupers(c);
        boolean showExt = false;
        if (!supers.isEmpty()) {
            String sup = supers.get(0);
            showExt = !"java.lang.Object".equals(sup) && (!nested || keepNestedExtends(c));
            if (showExt) sb.append(" extends ").append(sup);
            if (supers.size() > 1) sb.append(" implements ").append(String.join(", ", supers.subList(1, supers.size())));
        }
        sb.append(" {\n");

        for (FieldInfo f : c.fields()) {
            if ((f.access() & Opcodes.ACC_ENUM) != 0) continue;
            if ((f.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            sb.append(member).append(fieldMods(f.access())).append(typeOf(f.sig(), f.desc())).append(' ')
              .append(f.name()).append(" = ").append(fieldInit(f)).append(";\n");
        }

        String sa = showExt ? superArgs(c) : "";
        sb.append(member).append("public ").append(shortName(c.name())).append("() throws java.lang.Throwable { ");
        if (sa != null && !sa.isEmpty()) sb.append("super(").append(sa).append("); ");
        sb.append("throw new UnsupportedOperationException(\"stub\"); }\n");

        for (MethodInfo m : c.methods()) {
            String decl = methodDecl(m);
            if (decl == null) continue;
            sb.append(member).append(methodMods(m.access())).append(decl)
              .append(" { throw new UnsupportedOperationException(\"stub\"); }\n");
        }

        emitNestedInto(sb, c, indent);
        sb.append(pad).append("}\n");
        return sb.toString();
    }

    /**
     * 嵌套 class 的显式 extends 是否安全：外部非静态内部类（如 snakeyaml 的
     * SafeRepresenter$RepresentMap）无法在本类体里直接继承；只对“本工具生成的、
     * 且是静态嵌套”或“顶层外部类”保留 extends，其余放弃继承（仅保留类型本身）。
     */
    private static boolean keepNestedExtends(ClassInfo c) {
        String raw = c.superName();
        if (raw == null || "java.lang.Object".equals(raw)) return false;
        if (raw.indexOf('$') >= 0) {
            Integer a = INNER_ACCESS.get(raw);
            boolean generated = GEN_SOURCE.contains(raw.replace('$', '.'));
            return generated && a != null && (a & Opcodes.ACC_STATIC) != 0;
        }
        return true;
    }

    // ---------------------------------------------------------------- Material 真实化（A 类接线 task-120）
    //
    //  org.bukkit.Material 的数据属性在 native 注册表里已有真值（kAttrs[].flags /
    //  hardness_bits），此前生成壳一律 throw UOE("stub")。这里按「数据已存在才真实化」
    //  原则实现；无数据的方法保持 UOE 并在消息里写清缺什么（绝不编造）。
    //
    //  设计：数据不写进生成物（唯一真源仍在 C++ 注册表）。生成一个同包运行时桥
    //  org.bukkit.MaterialProps：首次访问时反射解析 java/rt 的
    //  com.mcchajian.rt.RegAttrs（宿主已把 kAttrs 表地址经 MCCHAJIAN_REG_ATTRS 公布，
    //  Java 侧 0 JNI 直读），取回按 Material.ordinal 索引的数组并缓存；此后属性查询
    //  是纯数组读（0 反射、0 分配）。这样生成物可独立编译（gen-api 的 classpath 只有
    //  paper-api 依赖），运行期又只读 C++ 真源。

    /** Material 的数据属性 -> 真实方法体（null = 无数据，保持 UOE）。 */
    private static String materialRealBody(MethodInfo m) {
        final String n = m.name();
        final String d = m.desc();
        if ("isSolid".equals(n) && "()Z".equals(d)) {
            return "final int f = org.bukkit.MaterialProps.flags(this); return f >= 0 && (f & 2) != 0;";
        }
        if ("isOccluding".equals(n) && "()Z".equals(d)) {
            return "final int f = org.bukkit.MaterialProps.flags(this); return f >= 0 && (f & 2) != 0 && (f & 1) == 0;";
        }
        if ("isTransparent".equals(n) && "()Z".equals(d)) {
            return "final int f = org.bukkit.MaterialProps.flags(this); return f >= 0 && (f & 1) != 0;";
        }
        if ("isCollidable".equals(n) && "()Z".equals(d)) {
            return "final int f = org.bukkit.MaterialProps.flags(this); if (f < 0) { throw new java.lang.IllegalArgumentException(this + \" is not a block\"); } return (f & 2) != 0;";
        }
        if ("isAir".equals(n) && "()Z".equals(d)) {
            return "return this == AIR || this == CAVE_AIR || this == VOID_AIR || this == LEGACY_AIR;";
        }
        if ("isEmpty".equals(n) && "()Z".equals(d)) {
            return "return isAir();";
        }
        if ("isLegacy".equals(n) && "()Z".equals(d)) {
            return "return name().startsWith(LEGACY_PREFIX);";
        }
        if ("getHardness".equals(n) && "()F".equals(d)) {
            return "final float h = org.bukkit.MaterialProps.hardness(this); if (java.lang.Float.isNaN(h)) { throw new java.lang.IllegalArgumentException(\"The Material is not a block!\"); } return h;";
        }
        if ("getMaxStackSize".equals(n) && "()I".equals(d)) {
            return "return org.bukkit.MaterialProps.maxStackSize(this);";
        }
        return null;
    }

    /** 无数据的 Material 方法：UOE 消息里写清缺什么（审计口径：不编造）。 */
    private static String materialStubMessage(MethodInfo m) {
        final String why;
        switch (m.name()) {
            case "isBurnable":
                why = "缺 burnable 数据：blocks.json / native 注册表无该字段（审计 §3 列为 B 类新子系统）";
                break;
            case "isFlammable":
                why = "缺 flammable 数据：blocks.json / native 注册表无该字段";
                break;
            case "getTranslationKey":
            case "getBlockTranslationKey":
            case "getItemTranslationKey":
                why = "缺 i18n 翻译键表：native 无 translationKey 数据源";
                break;
            case "getItemRarity":
                why = "缺物品稀有度数据：items.json 无 rarity 字段";
                break;
            case "getMaxDurability":
                why = "缺物品耐久数据：items.json 无 durability 字段";
                break;
            case "createBlockData":
                why = "缺 BlockData 构造/Builder 实现（运行期 BlockData 壳仅镜像 Material）";
                break;
            case "getData":
                why = "缺 legacy MaterialData 体系（1.13 前 byte data）";
                break;
            case "getKey":
                why = "缺 NamespacedKey 真实构造器（生成壳为 stub）；名字->键映射未接线";
                break;
            case "getId":
                why = "缺 legacy 数字 id 数据：native 注册表用 state/名字模型，无 legacy id 表";
                break;
            case "isBlock":
            case "isItem":
            case "isEdible":
            case "isRecord":
            case "isInteractable":
            case "hasGravity":
            case "isFuel":
            case "isCompostable":
            case "getCompostChance":
                why = "缺该分类/行为数据：native 注册表未提供（不编造值）";
                break;
            default:
                why = "缺该属性的运行期数据源：native 注册表/数据表未提供（不编造值）";
                break;
        }
        return "not implemented: Material." + m.name() + "（" + why + "）";
    }

    /**
     * 生成物 org/bukkit/MaterialProps.java 的内容（固定模板，确定性输出）。
     *
     * <p>只含「反射解析一次 + 缓存数组 + 语义判定」，不含任何方块数据：数据真源是
     * C++ {@code kAttrs[]}。失败语义 = 可判定降级（IllegalStateException），绝不猜值。
     */
    private static final String MATERIAL_PROPS_SOURCE = """
            package org.bukkit;

            // ============================================================================
            //  AUTO-GENERATED FILE - DO NOT EDIT BY HAND.
            //  Generator : tools/codegen/src/mcchajian/codegen/ApiGen.java
            //  Role      : Material 数据属性运行时桥（A 类接线 task-120）
            //
            //  数据唯一真源在 C++ 方块注册表（native/gen/block_registry.gen.cpp 的
            //  kAttrs[kBlockCount]：12 B/项 = flags | light | hardness_bits）。本类不内嵌
            //  任何方块数据：首次访问时反射解析 java/rt 的 com.mcchajian.rt.RegAttrs
            //  （宿主经 MCCHAJIAN_REG_ATTRS 公布 C++ 表地址后，Java 侧 0 JNI 直读），取回
            //  按 Material.ordinal 索引的数组并缓存；此后 Material.isSolid()/isOccluding()/
            //  isCollidable()/getHardness()/getMaxStackSize() 均为纯数组读（0 反射）。
            //
            //  失败语义（可判定降级，不猜值）：运行期桥或 attrs 表缺失时抛
            //  IllegalStateException，绝不返回编造值。
            // ============================================================================
            final class MaterialProps {

                private static volatile boolean bound = false;
                private static volatile int[] flags;
                private static volatile int[] hardnessBits;
                private static volatile int[] maxStackSizes;

                private MaterialProps() {
                }

                private static synchronized void bind() {
                    if (bound) {
                        return;
                    }
                    try {
                        final Class<?> reg = Class.forName("com.mcchajian.rt.RegAttrs");
                        final int[] f = (int[]) reg.getMethod("flagsByOrdinal").invoke(null);
                        final int[] h = (int[]) reg.getMethod("hardnessBitsByOrdinal").invoke(null);
                        final int[] s = (int[]) reg.getMethod("maxStackSizesByOrdinal").invoke(null);
                        if (f == null || h == null || s == null) {
                            throw new IllegalStateException("RegAttrs 返回 null 数组");
                        }
                        flags = f;
                        hardnessBits = h;
                        maxStackSizes = s;
                        bound = true;
                    } catch (final Throwable t) {
                        throw new IllegalStateException(
                                "Material 数据属性桥不可用：需要 java/rt 的 com.mcchajian.rt.RegAttrs"
                                + " 且宿主已公布 MCCHAJIAN_REG_ATTRS（C++ kAttrs 表地址）", t);
                    }
                }

                private static void ensure() {
                    if (!bound) {
                        bind();
                    }
                }

                /** Material 对应方块的注册表 flags；非方块（物品/legacy）返回 -1。 */
                static int flags(final Material material) {
                    ensure();
                    final int[] a = flags;
                    final int o = material.ordinal();
                    return (o >= 0 && o < a.length) ? a[o] : -1;
                }

                /** 破坏硬度（IEEE-754 float32 还原）；非方块返回 NaN（调用方按 Bukkit 语义抛 IAE）。 */
                static float hardness(final Material material) {
                    // 注意：不能拿 hardness_bits 的符号位当"非方块"判据 —— bedrock 的
                    // hardness = -1.0f 位模式是 0xBF800000（负 int），但它是合法方块。
                    // 方块判定统一走 flags()（非方块 = -1）。
                    if (flags(material) < 0) {
                        return Float.NaN;
                    }
                    final int[] a = hardnessBits;
                    final int o = material.ordinal();
                    if (o < 0 || o >= a.length) {
                        return Float.NaN;
                    }
                    return Float.intBitsToFloat(a[o]);
                }

                /** 最大堆叠数（复用 ItemStack 侧 items.json 数据源，经 RegAttrs 汇总）。 */
                static int maxStackSize(final Material material) {
                    ensure();
                    final int[] a = maxStackSizes;
                    final int o = material.ordinal();
                    return (o >= 0 && o < a.length && a[o] > 0) ? a[o] : 64;
                }
            }
            """;

    // ---------------------------------------------------------------- enum 壳
    private static String emitEnumFull(ClassInfo c, int indent, boolean nested) {
        String pad = "    ".repeat(indent);
        String member = pad + "    ";
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append(memberPrefix(c, nested)).append("enum ").append(shortName(c.name()));
        if (c.sig() != null) sb.append(typeParamsOf(c.sig()));
        List<String> impl = enumInterfaces(c);
        if (!impl.isEmpty()) sb.append(" implements ").append(String.join(", ", impl));
        sb.append(" {\n");

        List<String> consts = new ArrayList<>();
        List<FieldInfo> fields = new ArrayList<>();
        for (FieldInfo f : c.fields()) {
            if ((f.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            if ((f.access() & Opcodes.ACC_ENUM) != 0) consts.add(f.name());
            else fields.add(f);
        }
        boolean hasMembers = !fields.isEmpty() || !c.methods().isEmpty() || hasEmittableNested(c);
        if (!consts.isEmpty()) sb.append(member).append(String.join(", ", consts)).append(";\n");
        else if (hasMembers) sb.append(member).append(";\n");

        for (FieldInfo f : fields) {
            sb.append(member).append(fieldMods(f.access())).append(typeOf(f.sig(), f.desc())).append(' ')
              .append(f.name()).append(" = ").append(fieldInit(f)).append(";\n");
        }
        final boolean material = "org.bukkit.Material".equals(c.name());
        if (material) emittedMaterial = true;
        for (MethodInfo m : c.methods()) {
            if (m.name().equals("values") || m.name().equals("valueOf")) continue; // 编译器自动生成
            String decl = methodDecl(m);
            if (decl == null) continue;
            if (material) {
                final String realBody = materialRealBody(m);
                if (realBody != null) {
                    sb.append(member).append(methodMods(m.access())).append(decl)
                      .append(" { ").append(realBody).append(" }\n");
                } else {
                    sb.append(member).append(methodMods(m.access())).append(decl)
                      .append(" { throw new UnsupportedOperationException(\"")
                      .append(materialStubMessage(m)).append("\"); }\n");
                }
                continue;
            }
            sb.append(member).append(methodMods(m.access())).append(decl)
              .append(" { throw new UnsupportedOperationException(\"stub\"); }\n");
        }

        emitNestedInto(sb, c, indent);
        sb.append(pad).append("}\n");
        return sb.toString();
    }

    // ---------------------------------------------------------------- record 壳
    private static String emitRecord(ClassInfo c, int indent, boolean nested) {
        String pad = "    ".repeat(indent);
        String member = pad + "    ";
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append(memberPrefix(c, nested)).append("record ").append(shortName(c.name()));
        if (c.sig() != null) sb.append(typeParamsOf(c.sig()));
        List<String> comps = new ArrayList<>();
        for (String[] rc : c.recordComponents()) comps.add(typeOf(rc[2], rc[1]) + " " + rc[0]);
        sb.append('(').append(String.join(", ", comps)).append(')');
        List<String> impl = recordInterfaces(c);
        if (!impl.isEmpty()) sb.append(" implements ").append(String.join(", ", impl));
        sb.append(" {\n");

        // record 只能有静态字段（组件字段由 record 机制生成，不再重复声明）
        for (FieldInfo f : c.fields()) {
            if ((f.access() & Opcodes.ACC_STATIC) == 0) continue;
            if ((f.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            sb.append(member).append(fieldMods(f.access())).append(typeOf(f.sig(), f.desc())).append(' ')
              .append(f.name()).append(" = ").append(fieldInit(f)).append(";\n");
        }
        for (MethodInfo m : c.methods()) {
            if (isRecordAccessor(m, c)) continue; // 访问器由 record 机制生成
            String decl = methodDecl(m);
            if (decl == null) continue;
            sb.append(member).append(methodMods(m.access())).append(decl)
              .append(" { throw new UnsupportedOperationException(\"stub\"); }\n");
        }

        emitNestedInto(sb, c, indent);
        sb.append(pad).append("}\n");
        return sb.toString();
    }

    private static boolean isRecordAccessor(MethodInfo m, ClassInfo c) {
        for (String[] rc : c.recordComponents()) {
            if (m.name().equals(rc[0]) && m.desc().equals("()" + rc[1])) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- annotation 壳
    private static String emitAnnotation(ClassInfo c, int indent, boolean nested) {
        String pad = "    ".repeat(indent);
        String member = pad + "    ";
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append(memberPrefix(c, nested)).append("@interface ").append(shortName(c.name())).append(" {\n");
        for (FieldInfo f : c.fields()) {
            if ((f.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            if ((f.access() & Opcodes.ACC_ENUM) != 0) continue;
            sb.append(member).append(typeOf(f.sig(), f.desc())).append(' ')
              .append(f.name()).append(" = ").append(fieldInit(f)).append(";\n");
        }
        for (MethodInfo m : c.methods()) {
            String ret = descAt(m.desc(), m.desc().indexOf(')') + 1);
            sb.append(member).append(ret).append(' ').append(m.name()).append("()");
            if (m.annDefault() != null) sb.append(" default ").append(m.annDefault());
            sb.append(";\n");
        }
        emitNestedInto(sb, c, indent);
        sb.append(pad).append("}\n");
        return sb.toString();
    }

    // ---------------------------------------------------------------- 嵌套类型内联
    private static void emitNestedInto(StringBuilder sb, ClassInfo outer, int indent) {
        for (String[] ic : outer.inners()) {
            if (!ic[1].equals(outer.name())) continue;
            ClassInfo n = BY_NAME.get(ic[0]);
            if (n == null) continue;
            if ((n.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            String innerSimple = ic[2];
            if (innerSimple == null || innerSimple.isEmpty()
                    || !Character.isJavaIdentifierStart(innerSimple.charAt(0))) continue; // 跳过匿名/局部类
            sb.append(emitNestedType(n, indent + 1));
        }
    }

    private static boolean hasEmittableNested(ClassInfo outer) {
        for (String[] ic : outer.inners()) {
            if (!ic[1].equals(outer.name())) continue;
            ClassInfo n = BY_NAME.get(ic[0]);
            if (n == null) continue;
            if ((n.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            String innerSimple = ic[2];
            if (innerSimple == null || innerSimple.isEmpty()
                    || !Character.isJavaIdentifierStart(innerSimple.charAt(0))) continue;
            return true;
        }
        return false;
    }

    private static String emitNestedType(ClassInfo c, int indent) {
        if (c.isAnnotation()) return emitAnnotation(c, indent, true);
        if (c.isInterface())  return emitInterface(c, indent);
        if (c.isEnum())       return emitEnumFull(c, indent, true);
        if (c.isRecord())     return emitRecord(c, indent, true);
        return emitClass(c, indent, true);
    }

    // ---------------------------------------------------------------- 签名解析辅助
    private static String typeParamsOf(String sig) {
        try { return readTypeParams(sig, new int[]{0}); }
        catch (RuntimeException ex) { return ""; }
    }

    /** 签名里的父类型列表：第一项为超类（class）/Enum（enum）/Record（record），其余为接口。 */
    private static List<String> classSupers(ClassInfo c) {
        List<String> supers = new ArrayList<>();
        if (c.sig() != null) {
            try {
                int[] pos = {0};
                readTypeParams(c.sig(), pos);
                while (pos[0] < c.sig().length()) supers.add(readType(c.sig(), pos));
            } catch (RuntimeException ignored) { supers.clear(); }
        }
        if (supers.isEmpty()) {
            if (c.superName() != null) supers.add(c.superName().replace('$', '.'));
            for (String itf : c.interfaces()) supers.add(itf.replace('$', '.'));
        }
        return supers;
    }

    private static List<String> enumInterfaces(ClassInfo c) {
        List<String> out = new ArrayList<>();
        List<String> supers = classSupers(c);
        for (int i = 0; i < supers.size(); i++) {
            String s = supers.get(i);
            if (i == 0 && s.startsWith("java.lang.Enum")) continue;
            out.add(s);
        }
        return out;
    }

    private static List<String> recordInterfaces(ClassInfo c) {
        List<String> out = new ArrayList<>();
        List<String> supers = classSupers(c);
        for (int i = 0; i < supers.size(); i++) {
            String s = supers.get(i);
            if (i == 0 && s.equals("java.lang.Record")) continue;
            out.add(s);
        }
        return out;
    }

    // ---------------------------------------------------------------- 超类构造参数
    /** 生成显式 super(...) 参数；返回 "" 表示可用隐式 super()，返回 null 表示无法确定。 */
    private static String superArgs(ClassInfo c) {
        String sup = c.superName();
        if (sup == null || "java.lang.Object".equals(sup)) return "";
        if (BY_NAME.containsKey(sup)) return ""; // 本工具生成的超类均有 public 无参构造
        if (DEP_LOADER == null) return "";
        try {
            Class<?> k = Class.forName(sup, false, DEP_LOADER);
            List<Constructor<?>> cs = new ArrayList<>();
            for (Constructor<?> ct : k.getDeclaredConstructors()) {
                if (!Modifier.isPrivate(ct.getModifiers())) cs.add(ct);
            }
            if (cs.isEmpty()) return null;
            cs.sort(Comparator.<Constructor<?>>comparingInt(ct -> ct.getParameterCount())
                    .thenComparing(ApiGen::ctorKey));
            Constructor<?> best = cs.get(0);
            Class<?>[] ps = best.getParameterTypes();
            if (ps.length == 0) return "";
            List<String> args = new ArrayList<>();
            for (Class<?> p : ps) args.add(defaultForClass(p));
            return String.join(", ", args);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String ctorKey(Constructor<?> ct) {
        StringBuilder sb = new StringBuilder();
        for (Class<?> p : ct.getParameterTypes()) sb.append(p.getName()).append(',');
        return sb.toString();
    }

    private static String defaultForClass(Class<?> p) {
        if (p == boolean.class) return "false";
        if (p == char.class) return "'\\u0000'";
        if (p == byte.class || p == short.class || p == int.class) return "0";
        if (p == long.class) return "0L";
        if (p == float.class) return "0f";
        if (p == double.class) return "0d";
        // 引用类型一律加类型强转：`super(null, null, null, 0f, 0)` 在超类有多个
        // 同参数个数、仅引用类型不同的重载时是**歧义调用**（如 CookingRecipe 同时有
        // (NamespacedKey,ItemStack,Material,float,int) 与
        // (NamespacedKey,ItemStack,RecipeChoice,float,int)）→ javac 报
        // "reference to X is ambiguous"。强转后每个实参类型唯一确定。
        return "(" + p.getCanonicalName() + ") null";
    }

    // ---------------------------------------------------------------- 字段/方法修饰符与默认值
    private static String fieldMods(int access) {
        StringBuilder sb = new StringBuilder();
        if ((access & Opcodes.ACC_PUBLIC) != 0) sb.append("public ");
        else if ((access & Opcodes.ACC_PROTECTED) != 0) sb.append("protected ");
        else if ((access & Opcodes.ACC_PRIVATE) != 0) sb.append("private ");
        if ((access & Opcodes.ACC_STATIC) != 0) sb.append("static ");
        if ((access & Opcodes.ACC_FINAL) != 0) sb.append("final ");
        if ((access & Opcodes.ACC_VOLATILE) != 0) sb.append("volatile ");
        if ((access & Opcodes.ACC_TRANSIENT) != 0) sb.append("transient ");
        return sb.toString();
    }

    private static String methodMods(int access) {
        StringBuilder sb = new StringBuilder();
        if ((access & Opcodes.ACC_PUBLIC) != 0) sb.append("public ");
        else if ((access & Opcodes.ACC_PROTECTED) != 0) sb.append("protected ");
        else if ((access & Opcodes.ACC_PRIVATE) != 0) sb.append("private ");
        if ((access & Opcodes.ACC_STATIC) != 0) sb.append("static ");
        if ((access & Opcodes.ACC_FINAL) != 0) sb.append("final ");
        if ((access & Opcodes.ACC_SYNCHRONIZED) != 0) sb.append("synchronized ");
        return sb.toString();
    }

    private static String fieldInit(FieldInfo f) {
        if (f.constant() != null) return constantLiteral(f.constant(), f.desc());
        return defaultForDesc(f.desc());
    }

    private static char descBaseChar(String desc) {
        int i = 0;
        while (i < desc.length() && desc.charAt(i) == '[') i++;
        return i < desc.length() ? desc.charAt(i) : 'L';
    }

    private static String defaultForDesc(String desc) {
        if (desc.charAt(0) == '[') return "null"; // 数组引用类型，默认 null
        return switch (descBaseChar(desc)) {
            case 'Z' -> "false";
            case 'B', 'S', 'I', 'C' -> "0";
            case 'J' -> "0L";
            case 'F' -> "0f";
            case 'D' -> "0d";
            default -> "null";
        };
    }

    private static String constantLiteral(Object value, String desc) {
        char ch = descBaseChar(desc);
        if (value instanceof Integer v) {
            if (ch == 'Z') return v != 0 ? "true" : "false";
            if (ch == 'C') return charLit((char) v.intValue());
            return v.toString();
        }
        if (value instanceof Long v) return v + "L";
        if (value instanceof Float v) return floatLit(v);
        if (value instanceof Double v) return doubleLit(v);
        if (value instanceof String v) return strLit(v);
        if (value instanceof Byte v) return v.toString();
        if (value instanceof Short v) return v.toString();
        if (value instanceof Character v) return charLit(v);
        if (value instanceof Boolean v) return v.toString();
        return "null";
    }

    // ---------------------------------------------------------------- 字面量转义
    private static String scalarLit(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean b) return b ? "true" : "false";
        if (v instanceof Character c) return charLit(c);
        if (v instanceof Byte b) return b.toString();
        if (v instanceof Short s) return s.toString();
        if (v instanceof Integer i) return i.toString();
        if (v instanceof Long l) return l + "L";
        if (v instanceof Float f) return floatLit(f);
        if (v instanceof Double d) return doubleLit(d);
        if (v instanceof String s) return strLit(s);
        if (v instanceof Type t) return typeToSource(t) + ".class";
        return "null";
    }

    private static String enumLit(String desc, String value) {
        String cls = desc.substring(1, desc.length() - 1).replace('/', '.').replace('$', '.');
        return cls + "." + value;
    }

    private static String typeToSource(Type t) {
        if (t.getSort() == Type.ARRAY) {
            return typeToSource(t.getElementType()) + "[]".repeat(t.getDimensions());
        }
        return t.getClassName().replace('$', '.');
    }

    private static String floatLit(float f) {
        if (Float.isNaN(f)) return "java.lang.Float.NaN";
        if (f == Float.POSITIVE_INFINITY) return "java.lang.Float.POSITIVE_INFINITY";
        if (f == Float.NEGATIVE_INFINITY) return "java.lang.Float.NEGATIVE_INFINITY";
        return Float.toString(f) + "f";
    }

    private static String doubleLit(double d) {
        if (Double.isNaN(d)) return "java.lang.Double.NaN";
        if (d == Double.POSITIVE_INFINITY) return "java.lang.Double.POSITIVE_INFINITY";
        if (d == Double.NEGATIVE_INFINITY) return "java.lang.Double.NEGATIVE_INFINITY";
        return Double.toString(d) + "d";
    }

    private static String strLit(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"'  -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7e) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    private static String charLit(char c) {
        if (c == '\'') return "'\\''";
        if (c == '\\') return "'\\\\'";
        if (c < 0x20 || c > 0x7e) return String.format("'\\u%04x'", (int) c);
        return "'" + c + "'";
    }

    /** 收集 @interface 元素的默认值并渲染为 Java 源码字面量。 */
    private static final class DefaultVisitor extends AnnotationVisitor {
        final Consumer<String> sink;
        String out;
        DefaultVisitor(Consumer<String> sink) { super(Opcodes.ASM9); this.sink = sink; }

        @Override public void visit(String name, Object value) { out = scalarLit(value); }
        @Override public void visitEnum(String name, String desc, String value) { out = enumLit(desc, value); }
        @Override public AnnotationVisitor visitArray(String name) {
            final List<String> items = new ArrayList<>();
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override public void visit(String n, Object v) { items.add(scalarLit(v)); }
                @Override public void visitEnum(String n, String d, String v) { items.add(enumLit(d, v)); }
                @Override public void visitEnd() { out = "{" + String.join(", ", items) + "}"; }
            };
        }
        @Override public void visitEnd() { if (out != null) sink.accept(out); }
    }

    // ---------------------------------------------------------------- 生成接口壳（保留原逻辑，保证 858 接口不回归）
    private static String emitInterface(ClassInfo c, int indent) {
        if (c.isAnnotation()) return null;
        int dot = c.name().lastIndexOf('.');
        String pkg = indent == 0 && dot > 0 ? c.name().substring(0, dot) : "";
        String simple = dot > 0 ? c.name().substring(dot + 1) : c.name();
        int dollar = simple.lastIndexOf('$');
        if (dollar >= 0) simple = simple.substring(dollar + 1);

        String typeParams = "";
        String ext = "";
        if (c.sig() != null) {
            int[] pos = {0};
            typeParams = readTypeParams(c.sig(), pos);
            List<String> supers = new ArrayList<>();
            while (pos[0] < c.sig().length()) supers.add(readType(c.sig(), pos));
            if (!supers.isEmpty() && "java.lang.Object".equals(supers.get(0))) supers.remove(0);
            if (!supers.isEmpty()) ext = " extends " + String.join(", ", supers);
        } else {
            List<String> all = new ArrayList<>();
            if (c.superName() != null && !"java.lang.Object".equals(c.superName())) all.add(c.superName().replace('$', '.'));
            for (String itf : c.interfaces()) all.add(itf.replace('$', '.'));
            if (!all.isEmpty()) ext = " extends " + String.join(", ", all);
        }

        String pad = "    ".repeat(indent);
        String member = pad + "    ";
        StringBuilder sb = new StringBuilder();
        if (indent == 0 && !pkg.isEmpty()) sb.append("package ").append(pkg).append(";\n\n");
        sb.append(pad).append("public interface ").append(simple).append(typeParams).append(ext).append(" {\n");

        for (FieldInfo f : c.fields()) {
            if ((f.access() & Opcodes.ACC_ENUM) != 0) continue;
            sb.append(member).append(typeOf(f.sig(), f.desc())).append(' ').append(f.name())
              .append(" = ").append(defaultValue(f.desc())).append(";\n");
        }
        for (MethodInfo m : c.methods()) {
            String decl = methodDecl(m);
            if (decl == null) continue;
            boolean isStatic = (m.access() & Opcodes.ACC_STATIC) != 0;
            boolean hasBody = isStatic || (m.access() & Opcodes.ACC_ABSTRACT) == 0;
            if (hasBody) {
                sb.append(member).append(isStatic ? "static " : "default ").append(decl)
                  .append(" { throw new UnsupportedOperationException(\"stub\"); }\n");
            } else {
                sb.append(member).append(decl).append(";\n");
            }
        }

        for (String[] ic : c.inners()) {
            if (!ic[1].equals(c.name())) continue;
            ClassInfo nested = BY_NAME.get(ic[0]);
            if (nested == null || (nested.access() & Opcodes.ACC_SYNTHETIC) != 0) continue;
            if (nested.isAnnotation()) continue;
            if (nested.isInterface()) {
                String txt = emitInterface(nested, indent + 1);
                if (txt != null) sb.append(txt);
            } else if (nested.isEnum()) {
                sb.append(emitEnum(nested, indent + 1));
            } else {
                sb.append(emitNestedClass(nested, indent + 1));
            }
        }

        sb.append(pad).append("}\n");
        return sb.toString();
    }

    private static String shortName(String n) {
        int d = n.lastIndexOf('.');
        String x = d >= 0 ? n.substring(d + 1) : n;
        int dd = x.lastIndexOf('$');
        return dd >= 0 ? x.substring(dd + 1) : x;
    }

    private static String emitNestedClass(ClassInfo c, int indent) {
        String pad = "    ".repeat(indent);
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append("public class ").append(shortName(c.name()));
        String sup = c.superName();
        if (sup != null && sup.indexOf('$') >= 0 && !"java.lang.Record".equals(sup)) {
            sb.append(" extends ").append(sup.replace('$', '.'));
        }
        sb.append(" { }").append('\n');
        return sb.toString();
    }

    private static String emitEnum(ClassInfo c, int indent) {
        String pad = "    ".repeat(indent);
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append("enum ").append(shortName(c.name())).append(" {\n");
        List<String> consts = new ArrayList<>();
        for (FieldInfo f : c.fields()) if ((f.access() & Opcodes.ACC_ENUM) != 0) consts.add(f.name());
        sb.append(pad).append("    ").append(consts.isEmpty() ? "" : String.join(", ", consts));
        sb.append(consts.isEmpty() ? "" : ";").append("\n");
        sb.append(pad).append("}\n");
        return sb.toString();
    }

    private static String methodDecl(MethodInfo m) {
        try {
            if (m.sig() != null) {
                int[] pos = {0};
                String tp = readTypeParams(m.sig(), pos);
                expect(m.sig(), pos, '(');
                List<String> params = new ArrayList<>();
                while (pos[0] < m.sig().length() && m.sig().charAt(pos[0]) != ')') params.add(readType(m.sig(), pos));
                expect(m.sig(), pos, ')');
                String ret = readType(m.sig(), pos);
                StringBuilder sb = new StringBuilder();
                if (!tp.isEmpty()) sb.append(tp).append(' ');
                sb.append(ret).append(' ').append(m.name()).append('(');
                for (int i = 0; i < params.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(params.get(i)).append(" p").append(i);
                }
                sb.append(')');
                appendThrows(sb, m);
                return sb.toString();
            }
        } catch (RuntimeException ex) {
            // 回退到描述符
        }
        List<String> params = descriptorParams(m.desc());
        String ret = descAt(m.desc(), m.desc().indexOf(')') + 1);
        StringBuilder sb = new StringBuilder(ret).append(' ').append(m.name()).append('(');
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(params.get(i)).append(" p").append(i);
        }
        sb.append(')');
        appendThrows(sb, m);
        return sb.toString();
    }

    private static void appendThrows(StringBuilder sb, MethodInfo m) {
        if (m.exceptions() == null || m.exceptions().length == 0) return;
        sb.append(" throws ");
        for (int i = 0; i < m.exceptions().length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(m.exceptions()[i].replace('/', '.'));
        }
    }

    // ---------------------------------------------------------------- 描述符
    private static List<String> descriptorParams(String desc) {
        List<String> out = new ArrayList<>();
        int i = 1;
        while (desc.charAt(i) != ')') {
            int start = i;
            while (desc.charAt(i) == '[') i++;
            if (desc.charAt(i) == 'L') i = desc.indexOf(';', i) + 1;
            else i++;
            out.add(descAt(desc, start));
        }
        return out;
    }

    private static String descAt(String desc, int idx) {
        int i = idx, dims = 0;
        while (desc.charAt(i) == '[') { i++; dims++; }
        char ch = desc.charAt(i);
        String base = switch (ch) {
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'D' -> "double";
            case 'F' -> "float";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'S' -> "short";
            case 'Z' -> "boolean";
            case 'V' -> "void";
            case 'L' -> desc.substring(i + 1, desc.indexOf(';', i)).replace('/', '.').replace('$', '.');
            default  -> "java.lang.Object";
        };
        return base + "[]".repeat(dims);
    }

    private static String defaultValue(String desc) {
        return switch (desc.charAt(0)) {
            case 'Z' -> "false";
            case 'B', 'S', 'I' -> "0";
            case 'J' -> "0L";
            case 'F' -> "0f";
            case 'D' -> "0d";
            case 'C' -> "'\\0'";
            default -> "null";
        };
    }

    // ---------------------------------------------------------------- 泛型签名
    static String readTypeParams(String sig, int[] pos) {
        if (pos[0] >= sig.length() || sig.charAt(pos[0]) != '<') return "";
        pos[0]++;
        List<String> decls = new ArrayList<>();
        while (pos[0] < sig.length() && sig.charAt(pos[0]) != '>') {
            int nameStart = pos[0];
            while (pos[0] < sig.length() && sig.charAt(pos[0]) != ':') pos[0]++;
            String name = sig.substring(nameStart, pos[0]);
            List<String> bounds = new ArrayList<>();
            if (pos[0] < sig.length() && sig.charAt(pos[0]) == ':') {
                pos[0]++;
                if (pos[0] < sig.length() && sig.charAt(pos[0]) != ':' && sig.charAt(pos[0]) != '>') {
                    bounds.add(readType(sig, pos));
                }
                while (pos[0] < sig.length() && sig.charAt(pos[0]) == ':') {
                    pos[0]++;
                    bounds.add(readType(sig, pos));
                }
            }
            decls.add(bounds.isEmpty() ? name : name + " extends " + String.join(" & ", bounds));
        }
        if (pos[0] < sig.length()) pos[0]++;
        return decls.isEmpty() ? "" : "<" + String.join(", ", decls) + ">";
    }

    static String readType(String sig, int[] pos) {
        int dims = 0;
        while (sig.charAt(pos[0]) == '[') { pos[0]++; dims++; }
        char ch = sig.charAt(pos[0]++);
        String base;
        switch (ch) {
            case 'B' -> base = "byte";
            case 'C' -> base = "char";
            case 'D' -> base = "double";
            case 'F' -> base = "float";
            case 'I' -> base = "int";
            case 'J' -> base = "long";
            case 'S' -> base = "short";
            case 'Z' -> base = "boolean";
            case 'V' -> base = "void";
            case 'T' -> {
                int semi = sig.indexOf(';', pos[0]);
                base = sig.substring(pos[0], semi);
                pos[0] = semi + 1;
            }
            case 'L' -> base = readClassType(sig, pos);
            default -> base = "java.lang.Object";
        }
        return base + "[]".repeat(dims);
    }

    private static String readClassType(String sig, int[] pos) {
        StringBuilder sb = new StringBuilder();
        while (pos[0] < sig.length()) {
            char ch = sig.charAt(pos[0]);
            if (ch == ';') { pos[0]++; break; }
            if (ch == '<') {
                pos[0]++;
                sb.append('<');
                boolean first = true;
                while (true) {
                    char c2 = sig.charAt(pos[0]);
                    if (c2 == '>') { pos[0]++; sb.append('>'); break; }
                    if (c2 == '+' || c2 == '-' || c2 == '*') {
                        if (!first) sb.append(", ");
                        first = false;
                        pos[0]++;
                        if (c2 == '+') sb.append("? extends ");
                        else if (c2 == '-') sb.append("? super ");
                        else { sb.append('?'); continue; }
                        sb.append(readType(sig, pos));
                        continue;
                    }
                    if (!first) sb.append(", ");
                    first = false;
                    sb.append(readType(sig, pos));
                }
                continue;
            }
            if (ch == '.' || ch == '$') { sb.append('.'); pos[0]++; continue; }
            sb.append(ch);
            pos[0]++;
        }
        return sb.toString().replace('/', '.');
    }

    private static String typeOf(String sig, String desc) {
        if (sig != null) {
            try {
                int[] pos = {0};
                return readType(sig, pos);
            } catch (RuntimeException ignored) { /* fall through */ }
        }
        return descAt(desc, 0);
    }

    private static void expect(String s, int[] pos, char c) {
        if (pos[0] < s.length() && s.charAt(pos[0]) == c) pos[0]++;
    }
}
