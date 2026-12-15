package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * <b>init-safe 占位构造器注入</b>（仅 {@code MCCHAJIAN_COMPAT_INITSTUBS=1} 时启用；strict 不注入）。
 *
 * <h2>为什么需要</h2>
 * 生成的影子类只有 {@code ()V}/{@code (int)V}/{@code (long)V} 三个构造器，没有真实 MC 的带参构造器；
 * 真实模组 {@code onInitialize} 里的大量 {@code new Item(Properties)} / {@code new Block(...)} /
 * {@code new ItemStack(...)} 会以 {@code NoSuchMethodError} 结束。init-safe 的语义就是"注册表/对象为
 * 占位、让 onInitialize 执行到底"：这里把模组/API 字节码实际引用、但影子类缺失的带参构造器补成
 * 占位构造器（忽略全部参数，转调本类已有的无参构造器 {@code this()}，得到一个合法 ShadowBase 占位对象）。
 *
 * <h2>诚实边界</h2>
 * <ul>
 *   <li><b>绝不用于 strict</b>：{@link #inject} 由 {@link ShadowClassLoader} 仅在
 *       {@link CompatStubs#enabled()} 为真时调用；strict 下缺失构造器仍按真实
 *       {@code NoSuchMethodError} 失败。</li>
 *   <li>占位构造器只保证对象可分配/可被注册表接收，不执行真实 MC 构造逻辑（字段/行为均为影子默认值），
 *       日志逐条输出 {@code compat-stub ... init-only}，不得当作真实玩法可用。</li>
 * </ul>
 *
 * <p>需求来源：{@code ModClassLoader} 定义模组/API 类前扫描其 {@code invokespecial <init>} 引用并调用
 * {@link #require}；影子类定义时由 {@code ShadowClassLoader} 调 {@link #inject}。</p>
 */
public final class InitSafeConstructors {

    private static final String SHADOW_PREFIX = "net/minecraft/class_";

    private static final Map<String, Set<String>> NEEDED = new LinkedHashMap<String, Set<String>>();
    private static final List<String> INJECTED = new ArrayList<String>();
    private static int injectedCount;

    private InitSafeConstructors() {
    }

    public static synchronized void reset() {
        NEEDED.clear();
        INJECTED.clear();
        injectedCount = 0;
    }

    /** 登记一个被模组/API 字节码引用、但生成影子类没有的带参构造器。 */
    public static synchronized void require(final String owner, final String desc) {
        if (owner == null || desc == null || !owner.startsWith(SHADOW_PREFIX)) {
            return;
        }
        if ("()V".equals(desc)) {
            return;
        }
        Set<String> set = NEEDED.get(owner);
        if (set == null) {
            set = new LinkedHashSet<String>();
            NEEDED.put(owner, set);
        }
        set.add(desc);
    }

    public static synchronized int injected() {
        return injectedCount;
    }

    public static synchronized List<String> injectedDetails() {
        return new ArrayList<String>(INJECTED);
    }

    /** 当前登记的构造器需求（诊断用）。 */
    public static synchronized Map<String, Set<String>> needed() {
        final Map<String, Set<String>> copy = new LinkedHashMap<String, Set<String>>();
        for (Map.Entry<String, Set<String>> e : NEEDED.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<String>(e.getValue()));
        }
        return copy;
    }

    /**
     * 若该类有登记的缺失构造器，则注入占位构造器并返回新字节；否则返回原数组。
     */
    public static byte[] inject(final byte[] bytes, final String internalName) {
        final Set<String> need;
        synchronized (InitSafeConstructors.class) {
            final Set<String> set = NEEDED.get(internalName);
            if (set == null || set.isEmpty()) {
                return bytes;
            }
            need = new LinkedHashSet<String>(set);
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        // 接口/枚举/抽象类不能被 new（真实 MC 也不允许），不注入；记录为未注入。
        if ((cn.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_ENUM)) != 0) {
            return bytes;
        }
        final boolean hasNoArg = hasCtor(cn, "()V");
        final List<String> added = new ArrayList<String>();
        for (String desc : need) {
            if (hasCtor(cn, desc)) {
                continue;
            }
            if (addPlaceholderCtor(cn, desc, hasNoArg)) {
                added.add(desc);
            }
        }
        if (added.isEmpty()) {
            return bytes;
        }
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        synchronized (InitSafeConstructors.class) {
            for (String desc : added) {
                injectedCount++;
                if (INJECTED.size() < 256) {
                    INJECTED.add(internalName + ".<init>" + desc);
                }
            }
        }
        return writer.toByteArray();
    }

    private static boolean hasCtor(final ClassNode cn, final String desc) {
        for (MethodNode m : cn.methods) {
            if ("<init>".equals(m.name) && desc.equals(m.desc)) {
                return true;
            }
        }
        return false;
    }

    private static boolean addPlaceholderCtor(final ClassNode cn, final String desc,
                                              final boolean hasNoArg) {
        final String target;
        if (hasNoArg) {
            target = cn.name;
        } else if (cn.superName != null) {
            target = cn.superName;
        } else {
            return false;
        }
        final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
        final InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, target, "<init>", "()V", false));
        list.add(new InsnNode(Opcodes.RETURN));
        m.instructions = list;
        int locals = 1;
        for (Type t : Type.getArgumentTypes(desc)) {
            locals += t.getSize();
        }
        m.maxStack = 2;
        m.maxLocals = locals;
        cn.methods.add(m);
        return true;
    }
}
