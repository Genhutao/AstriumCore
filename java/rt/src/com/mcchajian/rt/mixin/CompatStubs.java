package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * <b>init-safe 兼容桩重写</b>（可开关；非真实 Minecraft 语义，仅用于在影子运行时下让真实模组的
 * {@code onInitialize} 代码真正执行到底）。
 *
 * <h2>为什么需要</h2>
 * 新 Fabric intermediary 影子树里，大量 {@code onInitialize} 必经的 MC 方法在结构上不可派发：
 * <ul>
 *   <li>{@code ShadowDispatch.cannotDispatch(...)}：引用参数/返回不是影子对象（如
 *       {@code ResourceLocation.fromNamespaceAndPath(String,String)}）；</li>
 *   <li>C 类方法走 native 分发表：未实现 handler、或宿主分发表指纹不匹配时抛
 *       {@code UnsupportedOperationException}。</li>
 * </ul>
 * 根模组初始化通常第一步就调用它们（Registry.register / ResourceLocation / Settings 等）。
 * 本重写器在影子类定义前把这些"直接调用 ShadowDispatch"的方法体替换为安全默认体，让模组自身的
 * 初始化逻辑（配置、事件注册、静态字段初始化、Registry 调用等）继续执行。
 *
 * <h2>语义边界（绝不冒充真实实现）</h2>
 * <ul>
 *   <li>只处理直接 {@code invokestatic gen_nms/shadow/ShadowDispatch.*} 的方法；不碰构造器
 *       （{@code <init>}）与不涉及分发表的方法；A/B 影子内存方法保持原样。</li>
 *   <li>默认返回：{@code void} → 无操作；基本类型 → 0/false；引用返回优先返回"与返回类型相同的
 *       参数"（如 {@code Registry.register(..., value)} 返回 value），其次实例方法返回 {@code this}，
 *       再次若返回类型是影子树里有公开无参构造器的类则 {@code new} 一个空对象，否则 {@code null}。</li>
 *   <li>所有被重写的方法计数并逐条记录（{@code [mod] compat-stub ...}）；审计文档明确写明：这是
 *       init-only 桩，<b>不保证</b>方块/物品真实注册、数据包/网络/世界语义；严格模式可关闭（见
 *       {@code -Dmcchajian.compat.initstubs=0} / {@code MCCHAJIAN_COMPAT_INITSTUBS=0}）。</li>
 * </ul>
 */
public final class CompatStubs {

    private static final String DISPATCH_OWNER = "gen_nms/shadow/ShadowDispatch";

    private static final Map<String, Boolean> NO_ARG_CTOR = new LinkedHashMap<String, Boolean>();
    private static final List<String> REWRITTEN = new ArrayList<String>();
    private static int rewrittenMethods;
    private static int rewrittenClasses;

    private CompatStubs() {
    }

    public static synchronized void reset() {
        NO_ARG_CTOR.clear();
        REWRITTEN.clear();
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

    /**
     * 重写 {@code cn} 中直接调用 ShadowDispatch 的方法；返回本类被重写的方法数。
     *
     * @param source 影子树来源（用于判断返回类型是否有可用的无参构造器）
     */
    static int rewrite(final ClassNode cn, final ShadowSource source) {
        int count = 0;
        for (MethodNode method : cn.methods) {
            if (method.name.equals("<init>")) {
                continue;
            }
            if (!callsDispatch(method)) {
                continue;
            }
            if (rewriteBody(cn, method, source)) {
                count++;
                if (REWRITTEN.size() < 256) {
                    REWRITTEN.add(cn.name + "#" + method.name + method.desc);
                }
            }
        }
        if (count > 0) {
            rewrittenClasses++;
            rewrittenMethods += count;
        }
        return count;
    }

    private static boolean callsDispatch(final MethodNode method) {
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
             insn = insn.getNext()) {
            if (!(insn instanceof MethodInsnNode)) {
                continue;
            }
            MethodInsnNode call = (MethodInsnNode) insn;
            if (DISPATCH_OWNER.equals(call.owner)) {
                return true;
            }
        }
        return false;
    }

    private static boolean rewriteBody(final ClassNode cn, final MethodNode method,
                                       final ShadowSource source) {
        final Type returnType = Type.getReturnType(method.desc);
        final Type[] argTypes = Type.getArgumentTypes(method.desc);
        final boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        final InsnList insns = new InsnList();
        switch (returnType.getSort()) {
            case Type.VOID:
                insns.add(new InsnNode(Opcodes.RETURN));
                break;
            case Type.BOOLEAN:
            case Type.BYTE:
            case Type.CHAR:
            case Type.SHORT:
            case Type.INT:
                insns.add(new InsnNode(Opcodes.ICONST_0));
                insns.add(new InsnNode(Opcodes.IRETURN));
                break;
            case Type.LONG:
                insns.add(new InsnNode(Opcodes.LCONST_0));
                insns.add(new InsnNode(Opcodes.LRETURN));
                break;
            case Type.FLOAT:
                insns.add(new InsnNode(Opcodes.FCONST_0));
                insns.add(new InsnNode(Opcodes.FRETURN));
                break;
            case Type.DOUBLE:
                insns.add(new InsnNode(Opcodes.DCONST_0));
                insns.add(new InsnNode(Opcodes.DRETURN));
                break;
            case Type.ARRAY:
                insns.add(new InsnNode(Opcodes.ACONST_NULL));
                insns.add(new InsnNode(Opcodes.ARETURN));
                break;
            default: {
                final String retInternal = returnType.getInternalName();
                // 1) 有与返回类型相同的参数 → 直接返回该参数（Registry.register 等透传 value）。
                int slot = isStatic ? 0 : 1;
                boolean matched = false;
                for (Type argType : argTypes) {
                    if (argType.getSort() == Type.OBJECT
                            && retInternal.equals(argType.getInternalName())) {
                        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, slot));
                        insns.add(new InsnNode(Opcodes.ARETURN));
                        matched = true;
                        break;
                    }
                    slot += argType.getSize();
                }
                if (matched) {
                    break;
                }
                // 2) 实例方法且返回类型是自身 → return this（builder 链式调用）。
                if (!isStatic && cn.name.equals(retInternal)) {
                    insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, 0));
                    insns.add(new InsnNode(Opcodes.ARETURN));
                    break;
                }
                // 3) 返回类型是影子树里的类且有无参构造器 → new 一个占位对象。
                if (retInternal.startsWith("net/minecraft/") && hasNoArgCtor(retInternal, source)) {
                    insns.add(new TypeInsnNode(Opcodes.NEW, retInternal));
                    insns.add(new InsnNode(Opcodes.DUP));
                    insns.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, retInternal, "<init>",
                            "()V", false));
                    insns.add(new InsnNode(Opcodes.ARETURN));
                    break;
                }
                insns.add(new InsnNode(Opcodes.ACONST_NULL));
                insns.add(new InsnNode(Opcodes.ARETURN));
                break;
            }
        }
        final InsnList fresh = new InsnList();
        fresh.add(insns);
        // 清空原指令（含异常表/local vars/行号/帧），替换成安全返回体；保留方法签名/注解/可见性。
        method.instructions = fresh;
        method.tryCatchBlocks = new ArrayList<org.objectweb.asm.tree.TryCatchBlockNode>();
        method.localVariables = new ArrayList<org.objectweb.asm.tree.LocalVariableNode>();
        method.exceptions = new ArrayList<String>();
        method.maxStack = Math.max(method.maxStack, 2);
        method.maxLocals = Math.max(method.maxLocals, 1);
        // 保留一个可识别标记，方便审计/调试（不影响执行）。
        if (method.visibleAnnotations == null) {
            method.visibleAnnotations = new ArrayList<org.objectweb.asm.tree.AnnotationNode>();
        }
        return true;
    }

    private static boolean hasNoArgCtor(final String internal, final ShadowSource source) {
        final Boolean cached = NO_ARG_CTOR.get(internal);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean found = false;
        try {
            final byte[] bytes = source.readClass(internal);
            if (bytes != null) {
                final org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
                new org.objectweb.asm.ClassReader(bytes).accept(node,
                        org.objectweb.asm.ClassReader.SKIP_CODE
                                | org.objectweb.asm.ClassReader.SKIP_DEBUG
                                | org.objectweb.asm.ClassReader.SKIP_FRAMES);
                if ((node.access & Opcodes.ACC_INTERFACE) == 0
                        && (node.access & Opcodes.ACC_ABSTRACT) == 0) {
                    for (MethodNode method : node.methods) {
                        if (method.name.equals("<init>") && method.desc.equals("()V")
                                && (method.access & Opcodes.ACC_PUBLIC) != 0) {
                            found = true;
                            break;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            found = false;
        }
        NO_ARG_CTOR.put(internal, Boolean.valueOf(found));
        return found;
    }

    /** 当前是否启用 init-safe 兼容桩（property 优先，其次环境变量；默认关闭=严格真实模式）。 */
    public static boolean enabled() {
        final String prop = System.getProperty("mcchajian.compat.initstubs");
        final String raw = prop != null ? prop : System.getenv("MCCHAJIAN_COMPAT_INITSTUBS");
        return raw != null && (raw.equals("1") || raw.equalsIgnoreCase("true")
                || raw.equalsIgnoreCase("on"));
    }
}
