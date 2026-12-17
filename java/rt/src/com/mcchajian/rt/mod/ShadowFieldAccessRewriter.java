package com.mcchajian.rt.mod;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import com.mcchajian.rt.mixin.CompatStubs;
import com.mcchajian.rt.mixin.InitSafeConstructors;
import com.mcchajian.rt.mixin.RealShadowRuntime;

/**
 * 模组字节码的<b>影子字段访问</b>改写（在 {@link ModClassLoader} 定义模组/API 类之前执行）。
 *
 * <p><b>为什么需要：</b>真实 Fabric 模组直接 {@code getstatic net/minecraft/class_XXXX.field_YYYY}
 * 访问 Minecraft 的公开静态字段（如 {@code BuiltInRegistries.BLOCK}、{@code Blocks.STONE}、
 * {@code Registries.ITEM}）。生成的影子树把这些字段建成影子存储格 + {@code getField_YYYY()} /
 * {@code setField_YYYY(...)} 访问器；直接 getstatic 要么撞 private（IllegalAccessError），要么读
 * 到从未初始化的 JVM 静态字段（恒 null/0），绕过值语义（例如 BuiltInRegistries 的惰性真实注册表）。
 * 这里把 {@code getstatic/putstatic/getfield/putfield} 改成调用对应访问器（栈形状/类型完全一致，
 * 不需要重算栈图；访问器不存在时保持原样，由 ShadowClassLoader 的字段 public 放宽保证可访问）。</p>
 *
 * <p>只改写 {@code net/minecraft/class_*} 所有者的 {@code field_<数字>} 字段引用；其它字段/方法
 * 原样保留。改写是纯机械的访问路径替换，不改变任何业务语义。</p>
 */
final class ShadowFieldAccessRewriter {

    private static final String SHADOW_PREFIX = "net/minecraft/class_";
    /**
     * 只有这些类的静态字段需要走 getField_ 访问器（惰性真实值）：BuiltInRegistries / Registries。
     * 其它影子字段由生成器直接生成 public 字段（或由 ShadowClassLoader 放宽为 public），直接
     * getstatic 即可；避免在扫描模组类时提前触发大量影子类 define（影响占位构造器登记顺序）。
     */
    private static final java.util.Set<String> LAZY_FIELD_OWNERS = new java.util.HashSet<String>(
            java.util.Arrays.asList("net/minecraft/class_7923", "net/minecraft/class_7924"));
    private static final Map<String, String> RESOLVE_CACHE = new ConcurrentHashMap<String, String>();
    private static final Map<String, Boolean> INTERFACE_CACHE = new ConcurrentHashMap<String, Boolean>();
    private static final String NONE = "";

    private ShadowFieldAccessRewriter() {
    }

    /** 统计（诊断/审计用）。 */
    private static volatile long rewrittenRefs;

    static long rewrittenRefs() {
        return rewrittenRefs;
    }

    /**
     * 改写一个类文件的影子字段访问；没有可改写引用时返回原数组。
     *
     * @param shadowParent 模组共享 classloader 的父链（能解析影子树里的 {@code net/minecraft/*}）
     */
    static byte[] rewrite(final byte[] bytes, final ClassLoader shadowParent) {
        if (shadowParent == null || (!contains(bytes, SHADOW_PREFIX) && !contains(bytes, ENVIRONMENT)
                && !contains(bytes, ENVIRONMENT_INTERFACE))) {
            return bytes;
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        // Fabric's dedicated server strips @Environment(CLIENT) members before verification:
        // even an uncalled method returning a client-only subtype may trigger class resolution.
        if (clientOnly(cn.invisibleAnnotations) || clientOnly(cn.visibleAnnotations)) {
            throw new NoClassDefFoundError(cn.name + " is marked @Environment(CLIENT) on the server");
        }
        boolean stripped = stripClientInterfaces(cn);
        stripped |= cn.fields.removeIf(f -> clientOnly(f.invisibleAnnotations) || clientOnly(f.visibleAnnotations));
        stripped |= cn.methods.removeIf(m -> clientOnly(m.invisibleAnnotations) || clientOnly(m.visibleAnnotations));
        int changed = 0;
        // Fabric Item API's only dependency here on a Sponge Mixin service is reading
        // the *original* ItemStack class. Our compiler has already scanned that exact
        // method from the server jar. Do not install a fake service for unrelated mods,
        // alter the Fabric registry, or guess the order for a different API version.
        if (cn.name.equals("net/fabricmc/fabric/impl/item/VanillaTooltipAppenderOrder")) {
            try {
                String digest = java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                if (digest.equals("42cb127efcbc10201d635148d19499b7c3c13ebf62cbb26dbea53c89b47df588")) {
                    Class.forName("net.minecraft.ShadowTooltipOrder", false, shadowParent);
                    for (MethodNode m : cn.methods) {
                        if (!m.name.equals("scrapeVanillaOrder") || !m.desc.equals("()Ljava/util/List;")) continue;
                        m.instructions.clear();
                        m.tryCatchBlocks.clear();
                        m.localVariables = null;
                        m.visibleLocalVariableAnnotations = m.invisibleLocalVariableAnnotations = null;
                        m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "net/minecraft/ShadowTooltipOrder",
                                "scrape", m.desc, false));
                        m.instructions.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ARETURN));
                        ++changed;
                    }
                }
            } catch (ClassNotFoundException legacyShadow) {
                // Without a build-time scan leave the original service lookup intact.
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }
        for (MethodNode mn : cn.methods) {
            if (mn.desc.endsWith(")Lnet/minecraft/class_1269;")) {
                changed += fixInteractionReturnFrames(mn);
            }
            final java.util.List<AbstractInsnNode> all = new java.util.ArrayList<AbstractInsnNode>();
            for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                all.add(insn);
            }
            for (AbstractInsnNode insn : all) {
                // init-safe：把模组/API 对"影子类不存在的带参构造器"的 new 调用改写成
                // "丢弃实参（保留实参求值副作用）→ 调该类的无参影子构造器"：
                //   NEW X; DUP; <args...>; INVOKESPECIAL X.<init>(desc)V
                //   ⇒ NEW X; DUP; <args...>; POP...; INVOKESPECIAL X.<init>()V
                // 这样不依赖构造器注入时机/加载顺序（类被提前 define 也能工作）；strict 下不做
                // 任何改写，缺失构造器保持真实 NoSuchMethodError。若目标类连 ()V 都没有（极少），
                // 退回 InitSafeConstructors 的占位构造器注入。
                if (CompatStubs.enabled() && insn instanceof MethodInsnNode) {
                    final MethodInsnNode call = (MethodInsnNode) insn;
                    if (call.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(call.name)
                            && call.owner.startsWith(SHADOW_PREFIX)
                            && !"()V".equals(call.desc)) {
                        final boolean hasNoArg = hasUsableNoArgCtor(call.owner, shadowParent);
                        if (hasNoArg) {
                            final InsnList pops = new InsnList();
                            final org.objectweb.asm.Type[] args =
                                    org.objectweb.asm.Type.getArgumentTypes(call.desc);
                            for (int i = args.length - 1; i >= 0; i--) {
                                pops.add(new org.objectweb.asm.tree.InsnNode(
                                        args[i].getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
                            }
                            mn.instructions.insertBefore(call, pops);
                            call.desc = "()V";
                            changed++;
                            continue;
                        }
                        InitSafeConstructors.require(call.owner, call.desc);
                    }
                }
                if (!(insn instanceof FieldInsnNode)) {
                    continue;
                }
                final FieldInsnNode field = (FieldInsnNode) insn;
                if (!field.owner.startsWith(SHADOW_PREFIX)) {
                    continue;
                }
                // Codec 静态常量：
                //  - Identifier.CODEC（class_2960.field_25139）在 strict 与 init-safe 都替换为
                //    真实 DFU Codec（Codec.STRING.comapFlatMap，真实序列化/解析语义）；
                //  - 其余 Codec/MapCodec 常量只在 init-safe 替换为 DFU unit(null) 占位（构造期
                //    可链式调用、编解码只产生 null 占位；strict 保持 null 的真实失败）。
                if (field.getOpcode() == Opcodes.GETSTATIC) {
                    final boolean isCodec = "Lcom/mojang/serialization/Codec;".equals(field.desc);
                    final boolean isMapCodec =
                            "Lcom/mojang/serialization/MapCodec;".equals(field.desc);
                    if (isCodec || isMapCodec) {
                        final boolean identifierCodec = "net/minecraft/class_2960".equals(field.owner)
                                && "field_25139".equals(field.name);
                        if (identifierCodec || CompatStubs.enabled()) {
                            final String typeInternal = isCodec
                                    ? "com/mojang/serialization/Codec"
                                    : "com/mojang/serialization/MapCodec";
                            final InsnList list = new InsnList();
                            if (identifierCodec) {
                                list.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                                        "com/mcchajian/rt/mixin/RealShadowRuntime",
                                        "identifierCodec", "()Ljava/lang/Object;", false));
                            } else {
                                list.add(new LdcInsnNode(field.owner));
                                list.add(new LdcInsnNode(field.name));
                                list.add(new LdcInsnNode(field.desc));
                                list.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                                        "com/mcchajian/rt/mixin/RealShadowRuntime",
                                        "codecPlaceholder",
                                        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)"
                                                + "Ljava/lang/Object;", false));
                            }
                            list.add(new TypeInsnNode(Opcodes.CHECKCAST, typeInternal));
                            mn.instructions.insertBefore(field, list);
                            mn.instructions.remove(field);
                            changed++;
                            continue;
                        }
                    }
                }
                // init-safe：影子类静态常量字段（Blocks/Items/SoundEvents/... 的对象）恒为 null；
                // 读处按字段声明类型返回占位对象（枚举取 values()[0]、具体类用无参构造器 new、
                // Identifier 用 minecraft:placeholder），避免模组调用其方法时 NPE。
                // strict 下不改写（保持 null 的真实失败）；枚举类自身的常量字段不替换。
                if (CompatStubs.enabled() && field.getOpcode() == Opcodes.GETSTATIC
                        && field.desc.startsWith("Lnet/minecraft/class_") && field.desc.endsWith(";")
                        && !LAZY_FIELD_OWNERS.contains(field.owner)) {
                    final String target = field.desc.substring(1, field.desc.length() - 1);
                    if (placeholderable(field.owner, target, shadowParent)) {
                        final InsnList list = new InsnList();
                        list.add(new LdcInsnNode(field.owner));
                        list.add(new LdcInsnNode(field.name));
                        list.add(new LdcInsnNode(org.objectweb.asm.Type.getObjectType(target)));
                        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/mcchajian/rt/mixin/RealShadowRuntime", "placeholderField",
                                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;)"
                                        + "Ljava/lang/Object;", false));
                        list.add(new TypeInsnNode(Opcodes.CHECKCAST, target));
                        mn.instructions.insertBefore(field, list);
                        mn.instructions.remove(field);
                        changed++;
                        continue;
                    }
                }
                if (!isFieldName(field.name) || !LAZY_FIELD_OWNERS.contains(field.owner)) {
                    continue;
                }
                final int op = field.getOpcode();
                final boolean put = op == Opcodes.PUTSTATIC || op == Opcodes.PUTFIELD;
                final boolean stat = op == Opcodes.GETSTATIC || op == Opcodes.PUTSTATIC;
                final String accessor = resolve(field.owner, field.name, put, stat, shadowParent);
                if (accessor == null) {
                    continue;
                }
                final boolean iface = isInterface(field.owner, shadowParent);
                final int newOp;
                if (stat) {
                    newOp = Opcodes.INVOKESTATIC;
                } else {
                    newOp = iface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL;
                }
                final String newDesc = put ? "(" + field.desc + ")V" : "()" + field.desc;
                mn.instructions.set(field, new org.objectweb.asm.tree.MethodInsnNode(
                        newOp, field.owner, accessor, newDesc, iface));
                changed++;
            }
        }
        if (!stripped && changed == 0) {
            return bytes;
        }
        rewrittenRefs += changed;
        // COMPUTE_MAXS（不重算栈图）：Codec 常量改写会改变 max stack，帧形状不变。
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        return writer.toByteArray();
    }

    private static final String ENVIRONMENT = "Lnet/fabricmc/api/Environment;";
    private static final String ENVIRONMENT_INTERFACE = "Lnet/fabricmc/api/EnvironmentInterface;";
    private static final String ENVIRONMENT_INTERFACES = "Lnet/fabricmc/api/EnvironmentInterfaces;";

    /**
     * Drops interface edges that only exist on the client from a class the dedicated server is
     * about to define.
     *
     * <p>{@code @EnvironmentInterface(value=CLIENT, itf=...)} marks an implemented interface as
     * client-only (e.g. bigglobe's BigGlobeNetwork implements both ClientPlayNetworking and
     * ServerPlayNetworking payload handlers; the client receive method is @Environment(CLIENT) and
     * stripped above, but the interface edge itself would still make defineClass resolve the
     * client-only interface). Fabric's dedicated server removes those edges. Any interface in
     * {@code net/fabricmc/fabric/api/client/} is also absent on a server, so such edges are
     * removed even without the annotation.
     *
     * @return true when the interface list changed (the class must be rewritten)
     */
    private static boolean stripClientInterfaces(ClassNode cn) {
        boolean changed = false;
        final java.util.List<AnnotationNode> annotations = new java.util.ArrayList<AnnotationNode>();
        if (cn.invisibleAnnotations != null) {
            annotations.addAll(cn.invisibleAnnotations);
        }
        if (cn.visibleAnnotations != null) {
            annotations.addAll(cn.visibleAnnotations);
        }
        for (AnnotationNode a : annotations) {
            final java.util.List<AnnotationNode> entries = new java.util.ArrayList<AnnotationNode>();
            if (ENVIRONMENT_INTERFACE.equals(a.desc)) {
                entries.add(a);
            } else if (ENVIRONMENT_INTERFACES.equals(a.desc) && a.values != null) {
                for (Object value : a.values) {
                    if (value instanceof AnnotationNode nested) {
                        entries.add(nested);
                    } else if (value instanceof java.util.List<?> list) {
                        for (Object item : list) {
                            if (item instanceof AnnotationNode nested) {
                                entries.add(nested);
                            }
                        }
                    }
                }
            }
            for (AnnotationNode entry : entries) {
                if (entry.values == null) {
                    continue;
                }
                String env = null;
                org.objectweb.asm.Type itf = null;
                for (int i = 0; i + 1 < entry.values.size(); i += 2) {
                    final String key = String.valueOf(entry.values.get(i));
                    final Object value = entry.values.get(i + 1);
                    if ("value".equals(key) && value instanceof String[] enumValue
                            && enumValue.length == 2) {
                        env = enumValue[1];
                    } else if ("itf".equals(key) && value instanceof org.objectweb.asm.Type type) {
                        itf = type;
                    }
                }
                if ("CLIENT".equals(env) && itf != null && cn.interfaces.remove(itf.getInternalName())) {
                    changed = true;
                }
            }
        }
        for (int i = cn.interfaces.size() - 1; i >= 0; i--) {
            if (cn.interfaces.get(i).startsWith("net/fabricmc/fabric/api/client/")) {
                cn.interfaces.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean clientOnly(java.util.List<AnnotationNode> annotations) {
        if (annotations == null) return false;
        for (AnnotationNode a : annotations) {
            if (ENVIRONMENT.equals(a.desc) && a.values != null && a.values.size() == 2
                    && "value".equals(a.values.get(0)) && a.values.get(1) instanceof String[] value
                    && value.length == 2 && "Lnet/fabricmc/api/EnvType;".equals(value[0])
                    && "CLIENT".equals(value[1])) return true;
        }
        return false;
    }

    // Vanilla InteractionResult.Success/Pass/etc. are records; their shadow counterparts
    // extend ShadowBase but still implement InteractionResult. javac's ternary merges them
    // as Record. Fix only that exact GETSTATIC/GOTO/GETSTATIC/ARETURN shape (e.g. RopeFenceBlock).
    private static int fixInteractionReturnFrames(MethodNode method) {
        int count = 0;
        for (AbstractInsnNode insn : method.instructions) {
            if (!(insn instanceof JumpInsnNode jump) || jump.getOpcode() != Opcodes.GOTO
                    || !interactionConstant(jump.getPrevious())) continue;
            AbstractInsnNode other = jump.getNext();
            while (other != null && other.getOpcode() < 0) other = other.getNext();
            if (!interactionConstant(other) || other.getNext() != jump.label) continue;
            if (jump.label.getNext() instanceof FrameNode frame && frame.stack != null
                    && frame.stack.size() == 1 && "java/lang/Record".equals(frame.stack.getFirst())
                    && frame.getNext() != null && frame.getNext().getOpcode() == Opcodes.ARETURN) {
                frame.stack.set(0, "net/minecraft/class_1269");
                count++;
            }
        }
        return count;
    }

    private static boolean interactionConstant(AbstractInsnNode insn) {
        return insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                && "net/minecraft/class_1269".equals(field.owner)
                && switch (field.desc) {
                    case "Lnet/minecraft/class_1269$class_9857;", "Lnet/minecraft/class_1269$class_9859;",
                            "Lnet/minecraft/class_1269$class_9860;", "Lnet/minecraft/class_1269$class_9862;" -> true;
                    default -> false;
                };
    }

    private static final Map<String, Boolean> NO_ARG_CTOR_CACHE = new ConcurrentHashMap<String, Boolean>();

    /** 目标影子类可被 {@code new} 且有无参构造器 {@code ()V}（init-safe 占位分配前提）。 */
    private static boolean hasUsableNoArgCtor(final String owner, final ClassLoader loader) {
        final Boolean cached = NO_ARG_CTOR_CACHE.get(owner);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean ok = false;
        try {
            final Class<?> type = Class.forName(owner.replace('/', '.'), false, loader);
            if (!type.isInterface() && !java.lang.reflect.Modifier.isAbstract(type.getModifiers())
                    && !type.isEnum()) {
                type.getDeclaredConstructor();
                ok = true;
            }
        } catch (Throwable ignored) {
            ok = false;
        }
        NO_ARG_CTOR_CACHE.put(owner, Boolean.valueOf(ok));
        return ok;
    }

    private static final Map<String, Boolean> PLACEHOLDERABLE_CACHE =
            new ConcurrentHashMap<String, Boolean>();

    private static boolean placeholderable(final String owner, final String target,
                                           final ClassLoader loader) {
        final String key = owner + "->" + target;
        final Boolean cached = PLACEHOLDERABLE_CACHE.get(key);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean ok = false;
        try {
            final Class<?> type = Class.forName(target.replace('/', '.'), false, loader);
            if (type.isEnum()) {
                // 枚举类自身的常量字段已由 Java enum 初始化（非 null），不替换；其它类上
                // 声明为枚举类型的静态字段（影子树里为 null）用 values()[0] 占位。
                ok = !owner.equals(target);
            } else if (!type.isInterface()
                    && !java.lang.reflect.Modifier.isAbstract(type.getModifiers())) {
                type.getDeclaredConstructor();
                ok = true;
            }
        } catch (Throwable ignored) {
            ok = false;
        }
        PLACEHOLDERABLE_CACHE.put(key, Boolean.valueOf(ok));
        return ok;
    }

    private static boolean isFieldName(final String name) {
        if (!name.startsWith("field_") || name.length() <= 6) {
            return false;
        }
        for (int i = 6; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean contains(final byte[] haystack, final String needle) {
        final byte[] n = needle.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= haystack.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static String resolve(final String owner, final String field, final boolean put,
                                  final boolean stat, final ClassLoader loader) {
        final String key = owner + "#" + field + "#" + (put ? "S" : "G");
        final String cached = RESOLVE_CACHE.get(key);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String result = NONE;
        try {
            final Class<?> type = Class.forName(owner.replace('/', '.'), false, loader);
            final String wantedName = (put ? "setField_" : "getField_")
                    + field.substring("field_".length());
            final int wantedParams = put ? 1 : 0;
            for (Method method : type.getDeclaredMethods()) {
                if (!method.getName().equals(wantedName)
                        || method.getParameterCount() != wantedParams) {
                    continue;
                }
                if (Modifier.isStatic(method.getModifiers()) != stat) {
                    continue;
                }
                result = method.getName();
                break;
            }
        } catch (Throwable ignored) {
            // 影子类缺失/无法解析：保持原字段访问，由 JVM 报真实缺类/访问错误。
        }
        RESOLVE_CACHE.put(key, result);
        return result.isEmpty() ? null : result;
    }

    private static boolean isInterface(final String owner, final ClassLoader loader) {
        Boolean cached = INTERFACE_CACHE.get(owner);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean iface = false;
        try {
            iface = Class.forName(owner.replace('/', '.'), false, loader).isInterface();
        } catch (Throwable ignored) {
            // treat as class
        }
        INTERFACE_CACHE.put(owner, Boolean.valueOf(iface));
        return iface;
    }
}
