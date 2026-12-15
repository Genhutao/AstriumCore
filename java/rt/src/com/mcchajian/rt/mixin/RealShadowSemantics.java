package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * <b>真实 Java 值语义改写器</b>：在影子类 {@code defineClass} 之前，把 1.21.11 Fabric intermediary
 * 树里少量最高频、语义可如实实现的方法体，从生成器的
 * {@code ShadowDispatch.cannotDispatch(...)} / 未实现 native handler 替换为对
 * {@link RealShadowRuntime} 的调用（真实值语义；不是 init-safe 占位）。
 *
 * <p>改写只发生在以下类（内部名，intermediary 命名空间）：</p>
 * <ul>
 *   <li>{@code net/minecraft/class_2960} Identifier</li>
 *   <li>{@code net/minecraft/class_2561} Component / {@code class_5250} MutableComponent</li>
 *   <li>{@code net/minecraft/class_2378} Registry / {@code class_7923} BuiltInRegistries /
 *       {@code class_7924} Registries / {@code class_5321} ResourceKey</li>
 *   <li>{@code net/minecraft/class_151} IdentifierException（改成真正继承 RuntimeException 的
 *       异常类，模组的 {@code catch (IdentifierException)} 才能通过校验器/被捕获）</li>
 * </ul>
 *
 * <p>每个被改写的方法都变成<b>无分支直线代码</b>（参数原样压栈 → 调 runtime 帮助方法 →
 * checkcast 返回），所以不需要重算栈图；{@link ShadowClassLoader} 用 {@code ClassWriter(COMPUTE_MAXS)}
 * 只补 max_stack/max_locals，其余方法原有 StackMapTable 逐字节保留。改写不触碰生成器、映射或
 * native 分发表；未列入的方法保持生成器原行为（strict 模式下仍按真实失败原因报错）。</p>
 */
public final class RealShadowSemantics {

    private static final String RT = "com/mcchajian/rt/mixin/RealShadowRuntime";

    private static final String IDENTIFIER = "net/minecraft/class_2960";
    private static final String COMPONENT = "net/minecraft/class_2561";
    private static final String MUTABLE = "net/minecraft/class_5250";
    private static final String REGISTRY = "net/minecraft/class_2378";
    private static final String BUILTIN = "net/minecraft/class_7923";
    private static final String REGISTRIES = "net/minecraft/class_7924";
    private static final String RESOURCE_KEY = "net/minecraft/class_5321";
    private static final String IDENTIFIER_EXCEPTION = "net/minecraft/class_151";

    private static final Set<String> TARGETS = new LinkedHashSet<String>();
    /** Runtime.registerClass 需要的类（值对象/异常）。 */
    private static final Set<String> TRACKED = new LinkedHashSet<String>();

    static {
        TARGETS.add(IDENTIFIER);
        TARGETS.add(COMPONENT);
        TARGETS.add(MUTABLE);
        TARGETS.add(REGISTRY);
        TARGETS.add(BUILTIN);
        TARGETS.add(REGISTRIES);
        TARGETS.add(RESOURCE_KEY);
        TARGETS.add(IDENTIFIER_EXCEPTION);
        TRACKED.addAll(TARGETS);
    }

    private static final List<String> REWRITTEN = new ArrayList<String>();
    private static int rewrittenMethods;
    private static int rewrittenClasses;
    private static final Map<String, Integer> BY_CLASS = new LinkedHashMap<String, Integer>();

    private RealShadowSemantics() {
    }

    public static synchronized void reset() {
        REWRITTEN.clear();
        BY_CLASS.clear();
        rewrittenMethods = 0;
        rewrittenClasses = 0;
    }

    public static synchronized int rewrittenMethods() {
        return rewrittenMethods;
    }

    public static synchronized int rewrittenClasses() {
        return rewrittenClasses;
    }

    public static synchronized List<String> rewritten() {
        return new ArrayList<String>(REWRITTEN);
    }

    public static synchronized Map<String, Integer> rewrittenByClass() {
        return new LinkedHashMap<String, Integer>(BY_CLASS);
    }

    /** Generated exception classes (real superclass is a JDK Throwable); populated by ShadowClassLoader. */
    private static volatile java.util.Set<String> THROWABLE_CLASSES = java.util.Collections.emptySet();

    public static void setThrowableClasses(final java.util.Set<String> names) {
        THROWABLE_CLASSES = names == null ? java.util.Collections.<String>emptySet()
                : java.util.Collections.unmodifiableSet(new java.util.HashSet<String>(names));
    }

    /** 是否是我们会做真实语义改写的影子类（供 ShadowClassLoader 快速跳过）。 */
    public static boolean isTarget(final String internalName) {
        return TARGETS.contains(internalName) || THROWABLE_CLASSES.contains(internalName);
    }

    /**
     * 仅在<b>真实 Fabric intermediary 1.21.11 树</b>上启用真实语义改写：旧"派生 intermediary"树
     * 里 class_XXXX 是另一套编号（可能同名不同类，例如旧树的 class_5250 不是 MutableComponent），
     * 若按名字改写会破坏旧树行为。真实树同时具备这些关键类（旧树缺 class_2960）。
     */
    public static boolean looksLikeRealIntermediary(final ShadowSource source) {
        return source != null
                && source.has("net/minecraft/class_2960")
                && source.has("net/minecraft/class_2561")
                && source.has("net/minecraft/class_5250")
                && source.has("net/minecraft/class_2378")
                && source.has("net/minecraft/class_7923")
                && source.has("net/minecraft/class_7924")
                && source.has("net/minecraft/class_5321")
                && source.has("net/minecraft/class_151");
    }

    /** 是否需要把定义出来的 Class 登记给 RealShadowRuntime（反射构造/异常类型）。 */
    public static boolean tracks(final String internalName) {
        return TRACKED.contains(internalName);
    }

    /**
     * 放宽影子类字段可见性：private/protected 实例/静态字段一律改 public（只放宽访问标志，不改
     * 字段语义/存储/是否 final）。真实 Fabric 模组字节码直接 getstatic 这些字段；即使生成器尚未
     * 改成 public，或字段没有 getField_ 访问器，也能通过 JVM 访问检查。
     */
    public static byte[] widenFields(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassWriter writer = new ClassWriter(reader, 0);
        final boolean[] dirty = new boolean[1];
        final ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public FieldVisitor visitField(final int access, final String name, final String desc,
                                           final String signature, final Object value) {
                int flags = access;
                if ((flags & (Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) != 0) {
                    flags = (flags & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED))
                            | Opcodes.ACC_PUBLIC;
                    dirty[0] = true;
                }
                return super.visitField(flags, name, desc, signature, value);
            }
        };
        reader.accept(visitor, 0);
        return dirty[0] ? writer.toByteArray() : bytes;
    }

    /**
     * 对目标影子类做真实语义改写；非目标类返回原数组（零拷贝）。
     */
    public static synchronized byte[] rewrite(final String internalName, final byte[] bytes) {
        if (!isTarget(internalName)) {
            return bytes;
        }
        if (IDENTIFIER_EXCEPTION.equals(internalName) || THROWABLE_CLASSES.contains(internalName)) {
            final byte[] out = throwableExceptionClass(internalName, bytes);
            if (out != null) {
                record(internalName, 4);
                return out;
            }
            return bytes;
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        final int changed;
        if (IDENTIFIER.equals(internalName)) {
            changed = rewriteIdentifier(cn);
        } else if (COMPONENT.equals(internalName)) {
            changed = rewriteComponentInterface(cn);
        } else if (MUTABLE.equals(internalName)) {
            changed = rewriteMutableComponent(cn);
        } else if (REGISTRY.equals(internalName)) {
            changed = rewriteRegistry(cn);
        } else if (BUILTIN.equals(internalName)) {
            changed = rewriteBuiltinRegistries(cn);
        } else if (REGISTRIES.equals(internalName)) {
            changed = rewriteRegistries(cn);
        } else if (RESOURCE_KEY.equals(internalName)) {
            changed = rewriteResourceKey(cn);
        } else {
            changed = 0;
        }
        if (changed == 0) {
            return bytes;
        }
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        final byte[] out = writer.toByteArray();
        record(internalName, changed);
        return out;
    }

    private static void record(final String internalName, final int count) {
        rewrittenClasses++;
        rewrittenMethods += count;
        BY_CLASS.put(internalName, Integer.valueOf(BY_CLASS.getOrDefault(internalName, 0) + count));
        if (REWRITTEN.size() < 512) {
            REWRITTEN.add(internalName + " (+" + count + " methods)");
        }
    }

    // ------------------------------------------------------------------ class_151 Throwable 化

    /**
     * 真实 {@code IdentifierException extends RuntimeException}；生成器版本派生自 ShadowBase
     * 而不是 Throwable（模组 catch 它会导致 VerifyError / 无法捕获）。这里重建为真实异常类：
     * 构造器 {@code ()V}、{@code (String)V}、{@code (String, Throwable)V}。
     */
    private static byte[] throwableExceptionClass(final String internalName, final byte[] original) {
        final java.util.Set<String> ctors = new java.util.LinkedHashSet<String>();
        try {
            final ClassNode orig = new ClassNode();
            new ClassReader(original).accept(orig, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
            for (MethodNode m : orig.methods) {
                if ("<init>".equals(m.name) && (m.access & Opcodes.ACC_PRIVATE) == 0
                        && !"(I)V".equals(m.desc) && !"(J)V".equals(m.desc)) {
                    ctors.add(m.desc);
                }
            }
        } catch (Throwable ignored) {
            // fall through to standard ctors
        }
        ctors.add("()V");
        ctors.add("(Ljava/lang/String;)V");
        ctors.add("(Ljava/lang/String;Ljava/lang/Throwable;)V");
        final ClassNode cn = new ClassNode();
        cn.version = Opcodes.V21;
        cn.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        cn.name = internalName;
        cn.superName = "java/lang/RuntimeException";
        for (String desc : ctors) {
            final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
            final InsnList list = new InsnList();
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            final boolean strThrowable = "(Ljava/lang/String;Ljava/lang/Throwable;)V".equals(desc);
            final boolean strOnly = "(Ljava/lang/String;)V".equals(desc);
            if (strThrowable || strOnly) {
                list.add(new VarInsnNode(Opcodes.ALOAD, 1));
                if (strThrowable) {
                    list.add(new VarInsnNode(Opcodes.ALOAD, 2));
                }
                list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                        "<init>", desc, false));
            } else {
                list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                        "<init>", "()V", false));
            }
            list.add(new InsnNode(Opcodes.RETURN));
            m.instructions = list;
            m.maxStack = 4;
            m.maxLocals = 4;
            cn.methods.add(m);
        }
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        return writer.toByteArray();
    }

    private static void addExceptionCtor(final ClassNode cn, final String desc,
                                         final String superDesc, final boolean hasArgs) {
        final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
        final InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        if (hasArgs) {
            list.add(new VarInsnNode(Opcodes.ALOAD, 1));
            if (superDesc.contains("Throwable")) {
                list.add(new VarInsnNode(Opcodes.ALOAD, 2));
            }
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                "<init>", superDesc, false));
        list.add(new InsnNode(Opcodes.RETURN));
        m.instructions = list;
        m.maxStack = 4;
        m.maxLocals = 4;
        cn.methods.add(m);
    }

    // ------------------------------------------------------------------ generic rewriting helpers

    private static MethodNode find(final ClassNode cn, final String name, final String desc) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                return m;
            }
        }
        return null;
    }

    /** retKind: "Z" boolean, "I" int, "S" String, "O" Object (no cast), or internal name to cast. */
    private static int toHelper(final ClassNode cn, final String name, final String desc,
                                final String helper, final String retKind) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        final Type[] args = Type.getArgumentTypes(m.desc);
        final String helperRet;
        final String cast;
        if ("Z".equals(retKind)) {
            helperRet = "Z";
            cast = null;
        } else if ("I".equals(retKind)) {
            helperRet = "I";
            cast = null;
        } else if ("S".equals(retKind)) {
            helperRet = "Ljava/lang/String;";
            cast = null;
        } else if ("O".equals(retKind)) {
            helperRet = "Ljava/lang/Object;";
            cast = null;
        } else {
            helperRet = "Ljava/lang/Object;";
            cast = retKind;
        }
        final StringBuilder helperDesc = new StringBuilder("(");
        if (!isStatic) {
            helperDesc.append("Ljava/lang/Object;");
        }
        final int close = m.desc.indexOf(')');
        // 参数归一化：影子类参数（net/minecraft/*）按 Object 传给 runtime；数组按 Object[] 传
        // （如 class_124[] -> Object[]；数组协变，校验器接受）；String/UnaryOperator/基本类型保持。
        final String argsDesc = m.desc.substring(1, close)
                .replaceAll("\\[Lnet/minecraft/[^;]+;", "[Ljava/lang/Object;")
                .replaceAll("Lnet/minecraft/[^;]+;", "Ljava/lang/Object;");
        helperDesc.append(argsDesc);
        helperDesc.append(')').append(helperRet);

        final InsnList list = new InsnList();
        int slot = 0;
        if (!isStatic) {
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            slot = 1;
        }
        for (Type t : args) {
            list.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            slot += t.getSize();
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper, helperDesc.toString(), false));
        if (cast != null) {
            list.add(new TypeInsnNode(Opcodes.CHECKCAST, cast));
        }
        final int retOp;
        if ("Z".equals(retKind) || "I".equals(retKind)) {
            retOp = Opcodes.IRETURN;
        } else {
            retOp = Opcodes.ARETURN;
        }
        list.add(new InsnNode(retOp));
        install(m, list, slot);
        return 1;
    }

    private static void install(final MethodNode m, final InsnList list, final int locals) {
        m.instructions = list;
        m.tryCatchBlocks = new ArrayList<org.objectweb.asm.tree.TryCatchBlockNode>();
        m.localVariables = null;
        m.visibleLocalVariableAnnotations = null;
        m.invisibleLocalVariableAnnotations = null;
        m.maxStack = 16;
        m.maxLocals = Math.max(m.maxLocals, locals + 4);
    }

    /** 用于 getter 形态：{@code ldc Type; ldc field; invokestatic helper(Class,String)Object; checkcast; areturn}。 */
    private static int replaceWithClassFieldHelper(final ClassNode cn, final String name,
                                                   final String desc, final String field,
                                                   final String helper, final String castTo) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final InsnList list = new InsnList();
        list.add(new LdcInsnNode(Type.getObjectType(castTo)));
        list.add(new LdcInsnNode(field));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper,
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;", false));
        list.add(new TypeInsnNode(Opcodes.CHECKCAST, castTo));
        list.add(new InsnNode(Opcodes.ARETURN));
        install(m, list, 0);
        return 1;
    }

    // ------------------------------------------------------------------ Identifier (class_2960)

    private static int rewriteIdentifier(final ClassNode cn) {
        final String id = "L" + IDENTIFIER + ";";
        int n = 0;
        n += toHelper(cn, "method_60655", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierFromNamespaceAndPath", IDENTIFIER);
        n += toHelper(cn, "method_60936", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierCreateUntrusted", IDENTIFIER);
        n += toHelper(cn, "method_60656", "(Ljava/lang/String;)" + id,
                "identifierWithDefaultNamespace", IDENTIFIER);
        n += toHelper(cn, "method_12838", "(Ljava/lang/String;C)" + id,
                "identifierBySeparator", IDENTIFIER);
        n += toHelper(cn, "method_60654", "(Ljava/lang/String;)" + id,
                "identifierParse", IDENTIFIER);
        n += toHelper(cn, "method_60935", "(Ljava/lang/String;C)" + id,
                "identifierTryBySeparator", IDENTIFIER);
        n += toHelper(cn, "method_12829", "(Ljava/lang/String;)" + id,
                "identifierTryParse", IDENTIFIER);
        n += toHelper(cn, "method_43902", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierTryBuild", IDENTIFIER);
        n += toHelper(cn, "method_12831", "(C)Z", "isAllowedInIdentifier", "Z");
        n += toHelper(cn, "method_29185", "(C)Z", "validNamespaceChar", "Z");
        n += toHelper(cn, "method_29184", "(C)Z", "validPathChar", "Z");
        n += toHelper(cn, "method_20209", "(Ljava/lang/String;)Z", "isValidNamespace", "Z");
        n += toHelper(cn, "method_20208", "(Ljava/lang/String;)Z", "isValidPath", "Z");
        n += toHelper(cn, "method_45135", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "assertValidNamespace", "S");
        n += toHelper(cn, "method_45137", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "assertValidPath", "S");
        // 实例方法
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "identifierToString", "S");
        n += toHelper(cn, "hashCode", "()I", "identifierHashCode", "I");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "identifierEquals", "Z");
        n += toHelper(cn, "method_12833", "(" + id + ")I", "identifierCompareTo", "I");
        n += toHelper(cn, "method_45136", "(Ljava/lang/String;)" + id,
                "identifierWithPath", IDENTIFIER);
        n += toHelper(cn, "method_45134", "(Ljava/util/function/UnaryOperator;)" + id,
                "identifierWithPathOperator", IDENTIFIER);
        n += toHelper(cn, "method_45138", "(Ljava/lang/String;)" + id,
                "identifierWithPrefix", IDENTIFIER);
        n += toHelper(cn, "method_48331", "(Ljava/lang/String;)" + id,
                "identifierWithSuffix", IDENTIFIER);
        n += toHelper(cn, "method_36181", "()Ljava/lang/String;", "identifierDebugFileName", "S");
        n += toHelper(cn, "method_42094", "()Ljava/lang/String;", "identifierLanguageKey", "S");
        n += toHelper(cn, "method_42093", "(Ljava/lang/String;)Ljava/lang/String;",
                "identifierLanguageKey", "S");
        n += toHelper(cn, "method_48747", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "identifierLanguageKey", "S");
        n += toHelper(cn, "method_43903", "()Ljava/lang/String;", "identifierShortLanguageKey", "S");
        n += toHelper(cn, "method_76041", "()Ljava/lang/String;", "identifierShortString", "S");
        return n;
    }

    // ------------------------------------------------------------------ Component (class_2561/class_5250)

    private static int rewriteComponentInterface(final ClassNode cn) {
        final String c700 = "L" + COMPONENT + ";";
        final String m5250 = "L" + MUTABLE + ";";
        int n = 0;
        n += toHelper(cn, "method_43470", "(Ljava/lang/String;)" + m5250, "newLiteral", MUTABLE);
        n += toHelper(cn, "method_43471", "(Ljava/lang/String;)" + m5250, "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_43469", "(Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_54159", "(Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_48321", "(Ljava/lang/String;Ljava/lang/String;)" + m5250,
                "newTranslatableFallback", MUTABLE);
        n += toHelper(cn, "method_48322",
                "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatableFallback", MUTABLE);
        n += toHelper(cn, "method_43473", "()" + m5250, "newEmpty", MUTABLE);
        n += toHelper(cn, "method_30163", "(Ljava/lang/String;)" + c700, "newNullToEmpty", COMPONENT);
        n += toHelper(cn, "method_43472", "(Ljava/lang/String;)" + m5250, "newKeybind", MUTABLE);
        // default 实例方法
        n += toHelper(cn, "getString", "()Ljava/lang/String;", "componentString", "S");
        n += toHelper(cn, "method_10858", "(I)Ljava/lang/String;", "componentString", "S");
        n += toHelper(cn, "method_54160", "()Ljava/lang/String;", "componentTryCollapse", "S");
        n += toHelper(cn, "method_10855", "()Ljava/util/List;", "componentSiblings", "java/util/List");
        n += toHelper(cn, "method_10866", "()Lnet/minecraft/class_2583;", "componentGetStyle",
                "net/minecraft/class_2583");
        n += toHelper(cn, "method_27662", "()" + m5250, "componentPlainCopy", MUTABLE);
        n += toHelper(cn, "method_27661", "()" + m5250, "componentCopy", MUTABLE);
        return n;
    }

    private static int rewriteMutableComponent(final ClassNode cn) {
        final String m5250 = "L" + MUTABLE + ";";
        final String c700 = "L" + COMPONENT + ";";
        int n = 0;
        n += toHelper(cn, "method_27693", "(Ljava/lang/String;)" + m5250,
                "componentAppendString", MUTABLE);
        n += toHelper(cn, "method_10852", "(" + c700 + ")" + m5250, "componentAppend", MUTABLE);
        n += toHelper(cn, "method_10862", "(Lnet/minecraft/class_2583;)" + m5250,
                "componentSetStyle", MUTABLE);
        n += toHelper(cn, "method_27696", "(Lnet/minecraft/class_2583;)" + m5250,
                "componentWithStyle", MUTABLE);
        n += toHelper(cn, "method_27692", "(Lnet/minecraft/class_124;)" + m5250,
                "componentWithFormat", MUTABLE);
        n += toHelper(cn, "method_27695", "([Lnet/minecraft/class_124;)" + m5250,
                "componentWithFormats", MUTABLE);
        n += toHelper(cn, "method_27694", "(Ljava/util/function/UnaryOperator;)" + m5250,
                "componentWithStyleOperator", MUTABLE);
        n += toHelper(cn, "method_54663", "(I)" + m5250, "componentWithColor", MUTABLE);
        n += toHelper(cn, "method_75860", "()" + m5250, "componentWithoutShadow", MUTABLE);
        n += toHelper(cn, "method_10866", "()Lnet/minecraft/class_2583;", "componentGetStyle",
                "net/minecraft/class_2583");
        n += toHelper(cn, "method_10855", "()Ljava/util/List;", "componentSiblings", "java/util/List");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "componentEquals", "Z");
        n += toHelper(cn, "hashCode", "()I", "componentHash", "I");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "componentToString", "S");
        return n;
    }

    // ------------------------------------------------------------------ Registry (class_2378/class_7923/class_7924)

    private static int rewriteRegistry(final ClassNode cn) {
        final String reg = "L" + REGISTRY + ";";
        final String obj = "Ljava/lang/Object;";
        int n = 0;
        n += toHelper(cn, "method_10230", "(" + reg + "L" + IDENTIFIER + ";" + obj + ")" + obj,
                "registryRegister", "O");
        n += toHelper(cn, "method_10226", "(" + reg + "Ljava/lang/String;" + obj + ")" + obj,
                "registryRegister", "O");
        n += toHelper(cn, "method_39197",
                "(" + reg + "L" + RESOURCE_KEY + ";" + obj + ")" + obj,
                "registryRegister", "O");
        return n;
    }

    private static int rewriteBuiltinRegistries(final ClassNode cn) {
        int n = 0;
        for (MethodNode m : new ArrayList<MethodNode>(cn.methods)) {
            if (!m.name.startsWith("getField_") || (m.access & Opcodes.ACC_STATIC) == 0
                    || !m.desc.startsWith("()L")) {
                continue;
            }
            final String ret = Type.getReturnType(m.desc).getInternalName();
            if (!"net/minecraft/class_2378".equals(ret) && !"net/minecraft/class_7922".equals(ret)) {
                continue;
            }
            final String field = "field_" + m.name.substring("getField_".length());
            n += replaceWithClassFieldHelper(cn, m.name, m.desc, field, "builtinRegistry", ret);
        }
        return n;
    }

    private static int rewriteRegistries(final ClassNode cn) {
        final String key = "L" + RESOURCE_KEY + ";";
        int n = 0;
        for (MethodNode m : new ArrayList<MethodNode>(cn.methods)) {
            if (!m.name.startsWith("getField_") || (m.access & Opcodes.ACC_STATIC) == 0
                    || !m.desc.startsWith("()L")) {
                continue;
            }
            final String ret = Type.getReturnType(m.desc).getInternalName();
            final String field = "field_" + m.name.substring("getField_".length());
            if (RESOURCE_KEY.equals(ret)) {
                n += replaceWithClassFieldHelper(cn, m.name, m.desc, field, "registriesKey",
                        RESOURCE_KEY);
            } else if (IDENTIFIER.equals(ret) && "field_47497".equals(field)) {
                final MethodNode mn = find(cn, m.name, m.desc);
                if (mn != null) {
                    final InsnList list = new InsnList();
                    list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "rootRegistryName",
                            "()Ljava/lang/Object;", false));
                    list.add(new TypeInsnNode(Opcodes.CHECKCAST, IDENTIFIER));
                    list.add(new InsnNode(Opcodes.ARETURN));
                    install(mn, list, 0);
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ ResourceKey (class_5321)

    private static int rewriteResourceKey(final ClassNode cn) {
        final String key = "L" + RESOURCE_KEY + ";";
        final String id = "L" + IDENTIFIER + ";";
        int n = 0;
        n += toHelper(cn, "method_29179", "(" + key + id + ")" + key,
                "resourceKeyCreateFromRegistry", RESOURCE_KEY);
        n += toHelper(cn, "method_29181", "(" + id + id + ")" + key,
                "resourceKeyCreateFromIdentifiers", RESOURCE_KEY);
        n += toHelper(cn, "method_29180", "(" + id + ")" + key,
                "resourceKeyCreateRegistryKey", RESOURCE_KEY);
        n += toHelper(cn, "method_29177", "()" + id, "resourceKeyIdentifier", IDENTIFIER);
        n += toHelper(cn, "method_41185", "()" + id, "resourceKeyRegistry", IDENTIFIER);
        n += toHelper(cn, "method_58273", "()" + key, "resourceKeyRegistryKey", RESOURCE_KEY);
        n += toHelper(cn, "method_31163", "(" + key + ")Z", "resourceKeyIsFor", "Z");
        n += toHelper(cn, "method_39752", "(" + key + ")Ljava/util/Optional;", "resourceKeyCast",
                "java/util/Optional");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "resourceKeyToString", "S");
        return n;
    }
}
