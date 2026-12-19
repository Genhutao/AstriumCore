package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Bytecode generation for {@code @Accessor} / {@code @Invoker} mixin methods
 * (Sponge {@code org.spongepowered.asm.mixin.gen.Accessor/Invoker} subset).
 *
 * <p>For every declaration the transform produces two real artifacts:</p>
 * <ol>
 *   <li><b>Target-side method</b> ({@link #applyToTarget}): the accessor method (same name
 *       and descriptor as the mixin declaration) is added to the target shadow class with
 *       a real {@code getstatic/putstatic/getfield/putfield} or
 *       {@code invokestatic/invokevirtual} body. Resolution is strict: the target field /
 *       method must exist with a matching descriptor and static-ness. Tolerant (real
 *       Sponge) mixins whose member cannot be resolved are skipped with a recorded note
 *       instead of failing the whole target.</li>
 *   <li><b>Mixin-class body rewrite</b> ({@link #rewriteClassBytes}): when the mixin class
 *       itself is loaded (it is an interface with an {@code AssertionError} stub body in
 *       real Fabric API jars), the stub is replaced by direct access to the resolved target
 *       member. This makes {@code invokestatic SomeAccessor.fabric_getX()} work without
 *       touching callers.</li>
 * </ol>
 *
 * <p>Caller rewrite ({@link #rewriteClassBytes} for non-mixin classes) handles
 * {@code checkcast MixinInterface; invokeinterface MixinInterface.m()} for instance
 * accessors/invokers by redirecting the cast and the call to the target class. Static
 * calls are already served by the rewritten mixin body; they are also redirected when the
 * mixin class cannot be loaded.</p>
 *
 * <p>Accessors prefer an exact intermediary name. For non-public fields and static collections, generated
 * intermediary classes also carry a class-retained Mojang name. Decode only that exact
 * target's metadata, never infer a field from its type or from a partial selector. This is
 * not a general Yarn refmap. @Mutable requires a writable static field and a matching slot setter.</p>
 */
public final class AccessorSupport {

    /** Registered mixin internal name -> scanned info (populated by MixinRegistry). */
    private static final Map<String, MixinInfo> MIXIN_INFOS =
            Collections.synchronizedMap(new LinkedHashMap<String, MixinInfo>());
    private static final List<String> NOTES =
            Collections.synchronizedList(new ArrayList<String>());

    private AccessorSupport() {
    }

    // ------------------------------------------------------------------ registry hooks

    static void registerMixin(String mixinInternalName, MixinInfo info) {
        if (!info.accessors().isEmpty()) {
            MIXIN_INFOS.put(mixinInternalName, info);
        }
    }

    static void clear() {
        MIXIN_INFOS.clear();
        NOTES.clear();
    }

    /** Skip notes recorded while resolving accessors (printed by ModMixinBinder). */
    public static List<String> notes() {
        synchronized (NOTES) {
            return new ArrayList<String>(NOTES);
        }
    }

    private static void note(String text) {
        NOTES.add(text);
    }

    /**
     * Records a per-declaration / per-injection skip reason. Printed by the mod mixin binder
     * as {@code [mod] mixin <note>} after registration (e.g. {@code inject skipped ...} or
     * {@code accessor skipped ...}). Shared with {@link MixinTransformer} so all tolerable
     * skip records reach the same log stream.
     */
    public static void recordSkip(String text) {
        if (text != null && !text.isEmpty()) {
            synchronized (NOTES) {
                if (!NOTES.contains(text)) {
                    NOTES.add(text);
                }
            }
        }
    }

    // ------------------------------------------------------------------ target side

    /**
     * Adds all resolvable accessor/invoker methods to the target class node. A tolerant
     * (real Sponge) mixin whose member cannot be resolved is skipped per declaration with
     * a recorded note: the remaining mixins on the same target still transform (never
     * abort the whole target just because one mod's named-name accessor has no mapping).
     */
    public static void applyToTarget(ClassNode target, List<MixinApplication> applications) {
        for (MixinApplication application : applications) {
            MixinInfo info = application.info();
            boolean needsInterfaceLink = false;
            for (MixinInfo.AccessorSpec spec : info.accessors()) {
                try {
                    Resolved resolved = resolve(target, application, spec);
                    spec.resolved(resolved);
                    addToTarget(target, application, spec, resolved);
                    // A static accessor is invoked as `invokestatic <mixin interface>.name(...)`,
                    // so the target must implement the mixin interface or the caller keeps
                    // hitting the interface's AssertionError stub.
                    if (spec.isStatic()) {
                        needsInterfaceLink = true;
                    }
                } catch (UnsupportedMixinFeatureException e) {
                    if (!info.tolerant()) {
                        throw e;
                    }
                    note("accessor skipped " + application.mixinFqn() + "#" + spec.methodName()
                            + spec.methodDesc() + " -> " + target.name + ": " + e.getMessage());
                }
            }
            if (needsInterfaceLink && info.mixinInterface()) {
                // 只有 interface mixin 才能成为目标类的接口。具体类/抽象类 mixin 的静态
                // accessor 由 rewriteStaticAccessorBodies 在 mixin 类自身改写，调用方直接
                // invokestatic <mixin>.<method> 命中改写后的方法体；把它加进 target.interfaces
                // 会让 JVM 抛 IncompatibleClassChangeError（第 66 轮 fish/frost 的
                // GameRuleRegistryFix 两次 transform 失败即此）。
                String iface = application.mixinFqn().replace('.', '/');
                if (!target.interfaces.contains(iface)) {
                    target.interfaces.add(iface);
                }
            }
        }
    }

    private static void addToTarget(ClassNode target, MixinApplication application,
                                    MixinInfo.AccessorSpec spec, Resolved resolved) {
        MethodNode existing = findMethod(target, spec.methodName(), spec.methodDesc());
        if (existing != null && !isAssertionStub(existing)
                && (existing.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
            return; // real target method already present: never overwrite
        }
        int access = Opcodes.ACC_PUBLIC | (spec.isStatic() ? Opcodes.ACC_STATIC : 0);
        if (existing == null) {
            MethodNode method = new MethodNode(Opcodes.ASM9, access, spec.methodName(),
                    spec.methodDesc(), null, null);
            method.instructions.add(bodyFor(resolved, spec));
            method.maxLocals = resolved.maxLocals;
            method.maxStack = resolved.maxStack;
            target.methods.add(method);
        } else {
            existing.instructions.clear();
            existing.tryCatchBlocks.clear();
            existing.localVariables = null;
            existing.instructions.add(bodyFor(resolved, spec));
            existing.maxLocals = resolved.maxLocals;
            existing.maxStack = resolved.maxStack;
            existing.access = access;
        }
    }

    // ------------------------------------------------------------------ class loading hooks

    /**
     * Rewrites a class being defined by a mod class loader: either a mixin class (replace
     * the untransformed AssertionError stubs with real member access) or a caller class
     * (redirect accessor/invoker references to the target class).
     */
    public static byte[] rewriteClassBytes(byte[] bytes, String internalName) {
        if (bytes == null || MIXIN_INFOS.isEmpty()) {
            return bytes;
        }
        MixinInfo own = MIXIN_INFOS.get(internalName);
        if (own == null && !mayReferenceAccessor(bytes)) {
            return bytes;
        }
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        boolean changed;
        if (own != null) {
            changed = rewriteMixinBodies(cn, own);
        } else {
            changed = rewriteCallers(cn);
        }
        if (!changed) {
            return bytes;
        }
        ClassWriter writer = new ClassWriter(0);
        cn.accept(writer);
        return writer.toByteArray();
    }

    private static boolean mayReferenceAccessor(byte[] bytes) {
        // Cheap pre-filter: caller classes name a registered mixin internal name in their
        // constant pool. Only a few mixins are registered, so scan for their simple names.
        for (String mixin : MIXIN_INFOS.keySet()) {
            int slash = mixin.lastIndexOf('/');
            String simple = slash >= 0 ? mixin.substring(slash + 1) : mixin;
            byte[] needle = simple.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            if (contains(bytes, needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** Replaces AssertionError stubs in the mixin class's own accessor/invoker methods. */
    private static boolean rewriteMixinBodies(ClassNode mixin, MixinInfo info) {
        boolean changed = false;
        for (MixinInfo.AccessorSpec spec : info.accessors()) {
            if (!(spec.resolved() instanceof Resolved r) || !r.isStatic) continue;
            MethodNode method = findMethod(mixin, spec.methodName(), spec.methodDesc());
            if (method == null || !isAssertionStub(method)) continue;
            // Static references in lambdas and classes linked before resolution do not
            // necessarily pass through rewriteCallers. Use the validated public bridge,
            // not a direct getstatic on a potentially private member of another class.
            method.instructions.clear();
            method.tryCatchBlocks.clear();
            method.localVariables = null;
            int slot = 0;
            if ("<init>".equals(r.memberName)) {
                // Static factory for a constructor: the caller writes
                // `invokestatic <interface>.create(...)` and expects the constructed instance, so
                // the interface body must allocate, construct, and return it.
                method.instructions.add(new TypeInsnNode(Opcodes.NEW, r.ownerInternal));
                method.instructions.add(new InsnNode(Opcodes.DUP));
                for (Type arg : Type.getArgumentTypes(method.desc)) {
                    method.instructions.add(new VarInsnNode(loadOpcode(arg), slot));
                    slot += arg.getSize();
                }
                method.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, r.ownerInternal,
                        r.memberName, r.memberDesc, false));
                method.instructions.add(new InsnNode(Opcodes.ARETURN));
                method.maxLocals = slot;
                method.maxStack = Math.max(slot + 2, 2);
                changed = true;
                continue;
            }
            for (Type arg : Type.getArgumentTypes(method.desc)) {
                method.instructions.add(new VarInsnNode(loadOpcode(arg), slot));
                slot += arg.getSize();
            }
            Type ret = Type.getReturnType(method.desc);
            method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, r.ownerInternal,
                    method.name, method.desc, false));
            method.instructions.add(new InsnNode(returnOpcode(ret)));
            method.maxLocals = slot;
            method.maxStack = Math.max(slot, ret.getSize());
            changed = true;
        }
        return changed;
    }

    /** Redirects accessor/invoker method references in a caller class to the target class. */
    private static boolean rewriteCallers(ClassNode cn) {
        boolean changed = false;
        for (MethodNode mn : cn.methods) {
            List<AbstractInsnNode> insns = new ArrayList<AbstractInsnNode>();
            for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                insns.add(insn);
            }
            for (int i = 0; i < insns.size(); i++) {
                AbstractInsnNode insn = insns.get(i);
                if (!(insn instanceof MethodInsnNode)) {
                    continue;
                }
                MethodInsnNode call = (MethodInsnNode) insn;
                MixinInfo info = MIXIN_INFOS.get(call.owner);
                if (info == null) {
                    continue;
                }
                MixinInfo.AccessorSpec spec = findSpec(info, call.name, call.desc);
                if (spec == null || !(spec.resolved() instanceof Resolved)) {
                    continue;
                }
                Resolved r = (Resolved) spec.resolved();
                if (r.isStatic) {
                    call.owner = r.ownerInternal;
                    call.setOpcode(Opcodes.INVOKESTATIC);
                    call.itf = false;
                    changed = true;
                } else if (call.getOpcode() == Opcodes.INVOKEINTERFACE
                        || call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                    // Find the cast that turned the target object into the mixin interface;
                    // redirect it to the target class too, when present.
                    boolean castFound = false;
                    for (int j = i - 1; j >= 0 && j >= i - 6; j--) {
                        AbstractInsnNode prev = insns.get(j);
                        if (prev instanceof TypeInsnNode && prev.getOpcode() == Opcodes.CHECKCAST) {
                            TypeInsnNode cast = (TypeInsnNode) prev;
                            if (cast.desc.equals(call.owner)) {
                                cast.desc = r.ownerInternal;
                                castFound = true;
                            }
                            break;
                        }
                    }
                    if (!castFound) {
                        continue; // avoid breaking verification when receiver type unknown
                    }
                    call.owner = r.ownerInternal;
                    call.setOpcode(Opcodes.INVOKEVIRTUAL);
                    call.itf = false;
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static MixinInfo.AccessorSpec findSpec(MixinInfo info, String name, String desc) {
        for (MixinInfo.AccessorSpec spec : info.accessors()) {
            if (spec.methodName().equals(name) && spec.methodDesc().equals(desc)) {
                return spec;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ resolution

    static final class Resolved {
        final String ownerInternal;
        final String memberName;
        final String memberDesc;
        final boolean isStatic;
        final boolean isInvoker;
        final boolean isSetter;
        final int maxLocals;
        final int maxStack;

        Resolved(String ownerInternal, String memberName, String memberDesc, boolean isStatic,
                 boolean isInvoker, boolean isSetter, int maxLocals, int maxStack) {
            this.ownerInternal = ownerInternal;
            this.memberName = memberName;
            this.memberDesc = memberDesc;
            this.isStatic = isStatic;
            this.isInvoker = isInvoker;
            this.isSetter = isSetter;
            this.maxLocals = maxLocals;
            this.maxStack = maxStack;
        }
    }

    private static Resolved resolve(ClassNode target, MixinApplication application,
                                    MixinInfo.AccessorSpec spec) {
        String location = "method " + application.mixinFqn() + "#" + spec.methodName()
                + spec.methodDesc();
        Type mt = Type.getMethodType(spec.methodDesc());
        Type[] args = mt.getArgumentTypes();
        Type ret = mt.getReturnType();
        if (spec.isInvoker()) {
            // @Invoker("<init>") names a constructor. A constructor's descriptor ends in V while
            // the mixin method returns the constructed type (e.g. (MapCodec)FoliagePlacerType vs
            // (MapCodec)V), so a verbatim descriptor match can never succeed. Compare argument
            // types for <init> and let the target's own descriptor drive the emitted call.
            final boolean constructorInvoker = "<init>".equals(spec.memberName());
            final String wantedArgs = constructorInvoker
                    ? mt.getDescriptor().substring(0, mt.getDescriptor().indexOf(')') + 1)
                    : null;
            for (MethodNode m : target.methods) {
                if (!m.name.equals(spec.memberName())) {
                    continue;
                }
                if (constructorInvoker) {
                    if (!m.desc.endsWith(")V")
                            || !m.desc.substring(0, m.desc.indexOf(')') + 1).equals(wantedArgs)) {
                        continue;
                    }
                } else if (!m.desc.equals(spec.methodDesc())) {
                    continue;
                }
                boolean targetStatic = (m.access & Opcodes.ACC_STATIC) != 0;
                if (constructorInvoker) {
                    // A static @Invoker on <init> is a factory method: the mixin method allocates
                    // and constructs, so "static mixin vs instance constructor" is expected, not an
                    // error. isStatic stays TRUE because the mixin method itself is static -
                    // rewriteMixinBodies only rewrites static accessors, and a static interface
                    // method can only be satisfied by rewriting the interface's own body. The
                    // constructor is identified by memberName == "<init>" in the emitters.
                    int locals = argSlotCount(args);
                    return new Resolved(target.name, m.name, m.desc, true, true, false,
                            locals, Math.max(locals + 1, ret.getSize()));
                }
                if (targetStatic != spec.isStatic()) {
                    throw new UnsupportedMixinFeatureException("@Invoker", location,
                            "static mismatch: mixin method is "
                                    + (spec.isStatic() ? "static" : "instance") + " but target "
                                    + target.name + "#" + m.name + m.desc + " is "
                                    + (targetStatic ? "static" : "instance"));
                }
                int locals = (targetStatic ? 0 : 1) + argSlotCount(args);
                return new Resolved(target.name, m.name, m.desc, targetStatic, true, false,
                        locals, Math.max(locals, ret.getSize()));
            }
            throw new UnsupportedMixinFeatureException("@Invoker", location,
                    "target method " + target.name + "#" + spec.memberName() + spec.methodDesc()
                            + " not found in the shadow class; skipped instead of leaving an "
                            + "untransformed stub");
        }
        boolean getter = args.length == 0 && ret.getSort() != Type.VOID;
        boolean setter = args.length == 1 && ret.getSort() == Type.VOID;
        if (!getter && !setter) {
            throw new UnsupportedMixinFeatureException("@Accessor", location,
                    "accessor must be a no-arg non-void getter or a one-arg void setter, got "
                            + spec.methodDesc());
        }
        Type wanted = getter ? ret : args[0];
        FieldNode field = null;
        for (FieldNode f : target.fields) {
            if (f.name.equals(spec.memberName())) {
                field = f;
                break;
            }
        }
        if (field == null && (getter || spec.mutable())) {
            for (FieldNode candidate : target.fields) {
                if (candidate.invisibleAnnotations == null) continue;
                for (var mapping : candidate.invisibleAnnotations) {
                    if (!"Lgen_nms/shadow/MappedName;".equals(mapping.desc) || mapping.values == null
                            || mapping.values.size() != 2 || !"value".equals(mapping.values.get(0))
                            || !spec.memberName().equals(mapping.values.get(1))) continue;
                    if (field != null) throw new UnsupportedMixinFeatureException("@Accessor", location,
                            "ambiguous mapped field " + target.name + "#" + spec.memberName());
                    field = candidate;
                }
            }
        }
        if (field == null) {
            throw new UnsupportedMixinFeatureException("@Accessor", location,
                    "target field " + target.name + "#" + spec.memberName()
                            + " not found in the shadow class; skipped instead of leaving an "
                            + "untransformed stub");
        }
        boolean fieldStatic = (field.access & Opcodes.ACC_STATIC) != 0;
        if (fieldStatic != spec.isStatic()) {
            throw new UnsupportedMixinFeatureException("@Accessor", location,
                    "static mismatch on " + target.name + "#" + field.name + ": mixin method is "
                            + (spec.isStatic() ? "static" : "instance") + " but target field is "
                            + (fieldStatic ? "static" : "instance"));
        }
        if (!field.desc.equals(wanted.getDescriptor())) {
            throw new UnsupportedMixinFeatureException("@Accessor", location,
                    "field type mismatch on " + target.name + "#" + field.name + ": target is "
                            + field.desc + " but accessor uses " + wanted.getDescriptor());
        }
        if (spec.mutable() && !setter) {
            throw new UnsupportedMixinFeatureException("@Mutable", location,
                    "@Mutable requires an accessor setter on " + target.name + "#" + field.name);
        }
        if (setter && (field.access & Opcodes.ACC_FINAL) != 0) {
            if (spec.mutable() && !fieldStatic) {
                // 第 65 轮：实例 @Mutable setter —— 与真实 Mixin 一致去掉目标字段的 final 修饰，
                // 生成代码直接 putfield（shadow 类实例字段均为公开可写字段）。
                field.access &= ~Opcodes.ACC_FINAL;
            } else if (!spec.mutable()) {
                throw new UnsupportedMixinFeatureException("@Accessor", location, "cannot write a final field " + field.name);
            }
        }
        if (spec.mutable() && fieldStatic) {
            MethodNode mirror = findMethod(target, "setField_" + field.name.substring(field.name.indexOf('_') + 1), spec.methodDesc());
            if (!setter || !target.name.startsWith("net/minecraft/class_")
                    || !field.name.startsWith("field_") || mirror == null || mirror.name.equals(spec.methodName())
                    || (mirror.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != Opcodes.ACC_STATIC) {
                throw new UnsupportedMixinFeatureException("@Mutable", location,
                        "no generated static setter for " + target.name + "#" + field.name);
            }
        }
        int locals = (fieldStatic ? 0 : 1) + argSlotCount(args);
        return new Resolved(target.name, field.name, field.desc, fieldStatic, false, setter,
                locals, Math.max(locals, ret.getSize()));
    }

    private static int argSlotCount(Type[] args) {
        int slots = 0;
        for (Type a : args) {
            slots += a.getSize();
        }
        return slots;
    }

    // ------------------------------------------------------------------ bodies

    /**
     * Rewrites the static accessor methods declared by an accessor mixin interface so they call the
     * resolved target member instead of the {@code throw new AssertionError()} stub.
     *
     * <p>A caller of a static interface method compiles to
     * {@code invokestatic <interface>.name(desc)}, which binds to the interface's own bytecode. The
     * target-side transplant in {@link #applyToTarget} therefore cannot satisfy it - the stub keeps
     * running. This walks the interface's static accessors, resolves each against the target class
     * node, and replaces the body.</p>
     *
     * @return number of rewritten methods
     */
    public static int rewriteStaticAccessorBodies(ClassNode ifaceNode, ClassNode target,
                                                  List<MixinApplication> applications) {
        int rewritten = 0;
        for (MixinApplication application : applications) {
            for (MixinInfo.AccessorSpec spec : application.info().accessors()) {
                if (!spec.isStatic()) {
                    continue;
                }
                MethodNode method = null;
                for (MethodNode m : ifaceNode.methods) {
                    if (m.name.equals(spec.methodName()) && m.desc.equals(spec.methodDesc())) {
                        method = m;
                        break;
                    }
                }
                if (method == null) {
                    continue;
                }
                try {
                    Resolved resolved = resolve(target, application, spec);
                    method.instructions.clear();
                    method.tryCatchBlocks.clear();
                    method.localVariables = null;
                    method.instructions.add(bodyFor(resolved, spec));
                    method.maxLocals = resolved.maxLocals;
                    method.maxStack = resolved.maxStack;
                    ++rewritten;
                } catch (UnsupportedMixinFeatureException e) {
                    note("static accessor body skipped " + application.mixinFqn() + "#"
                            + spec.methodName() + spec.methodDesc() + ": " + e.getMessage());
                }
            }
        }
        return rewritten;
    }

    private static InsnList bodyFor(Resolved r, MixinInfo.AccessorSpec spec) {
        InsnList code = new InsnList();
        Type[] args = Type.getArgumentTypes(spec.methodDesc());
        Type ret = Type.getReturnType(spec.methodDesc());
        if (r.isInvoker) {
            if ("<init>".equals(r.memberName)) {
                // Factory form: new owner(arg0, arg1, ...). The mixin method is static and returns
                // the constructed type; the constructor descriptor itself ends in V.
                code.add(new TypeInsnNode(Opcodes.NEW, r.ownerInternal));
                code.add(new InsnNode(Opcodes.DUP));
                int slot = 0;
                for (Type a : args) {
                    code.add(new VarInsnNode(loadOpcode(a), slot));
                    slot += a.getSize();
                }
                code.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, r.ownerInternal, r.memberName,
                        r.memberDesc, false));
                code.add(new InsnNode(Opcodes.ARETURN));
                return code;
            }
            if (!r.isStatic) {
                code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            }
            int slot = r.isStatic ? 0 : 1;
            for (Type a : args) {
                code.add(new VarInsnNode(loadOpcode(a), slot));
                slot += a.getSize();
            }
            code.add(new MethodInsnNode(r.isStatic ? Opcodes.INVOKESTATIC : Opcodes.INVOKEVIRTUAL,
                    r.ownerInternal, r.memberName, r.memberDesc, false));
            code.add(new InsnNode(returnOpcode(ret)));
            return code;
        }
        if (r.isSetter) {
            if (!r.isStatic) {
                code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            }
            code.add(new VarInsnNode(loadOpcode(args[0]), r.isStatic ? 0 : 1));
            if (spec.mutable() && r.isStatic) {
                // Generated fields are already widened and non-final. Publish to the slot
                // before the plain field, just as both representations were initialized.
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, r.ownerInternal,
                        "setField_" + r.memberName.substring("field_".length()), spec.methodDesc(), false));
                code.add(new VarInsnNode(loadOpcode(args[0]), 0));
            }
            code.add(new FieldInsnNode(r.isStatic ? Opcodes.PUTSTATIC : Opcodes.PUTFIELD,
                    r.ownerInternal, r.memberName, r.memberDesc));
            code.add(new InsnNode(Opcodes.RETURN));
            return code;
        }
        if (!r.isStatic) {
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        }
        code.add(new FieldInsnNode(r.isStatic ? Opcodes.GETSTATIC : Opcodes.GETFIELD,
                r.ownerInternal, r.memberName, r.memberDesc));
        code.add(new InsnNode(returnOpcode(ret)));
        return code;
    }

    static int loadOpcode(Type type) {
        switch (type.getSort()) {
            case Type.LONG:
                return Opcodes.LLOAD;
            case Type.FLOAT:
                return Opcodes.FLOAD;
            case Type.DOUBLE:
                return Opcodes.DLOAD;
            case Type.OBJECT:
            case Type.ARRAY:
                return Opcodes.ALOAD;
            default:
                return Opcodes.ILOAD;
        }
    }

    static int returnOpcode(Type type) {
        switch (type.getSort()) {
            case Type.VOID:
                return Opcodes.RETURN;
            case Type.BOOLEAN:
            case Type.BYTE:
            case Type.CHAR:
            case Type.SHORT:
            case Type.INT:
                return Opcodes.IRETURN;
            case Type.LONG:
                return Opcodes.LRETURN;
            case Type.FLOAT:
                return Opcodes.FRETURN;
            case Type.DOUBLE:
                return Opcodes.DRETURN;
            default:
                return Opcodes.ARETURN;
        }
    }

    static MethodNode findMethod(ClassNode owner, String name, String desc) {
        for (MethodNode m : owner.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                return m;
            }
        }
        return null;
    }

    /** True when the method body is the Sponge "untransformed @Accessor" AssertionError stub. */
    static boolean isAssertionStub(MethodNode method) {
        // Do not replace real code that happens to contain an assertion on one branch.
        int step = 0;
        for (AbstractInsnNode insn : method.instructions) {
            int op = insn.getOpcode();
            if (op < 0) continue;
            if (step == 0 && op == Opcodes.NEW && insn instanceof TypeInsnNode t
                    && "java/lang/AssertionError".equals(t.desc)) step = 1;
            else if (step == 1 && op == Opcodes.DUP) step = 2;
            else if (step == 2 && op == Opcodes.LDC) step = 3;
            else if ((step == 2 || step == 3) && op == Opcodes.INVOKESPECIAL && insn instanceof MethodInsnNode m
                    && "java/lang/AssertionError".equals(m.owner) && "<init>".equals(m.name)) step = 4;
            else if (step == 4 && op == Opcodes.ATHROW) step = 5;
            else return false;
        }
        return step == 5;
    }

    /** Derives a member name from the method name when the annotation value is empty. */
    public static String deriveMemberName(String explicit, String methodName, boolean invoker,
                                          boolean getter) {
        if (explicit != null && !explicit.isEmpty()) {
            return explicit;
        }
        if (invoker) {
            for (String prefix : new String[] {"call", "invoke"}) {
                if (methodName.startsWith(prefix) && methodName.length() > prefix.length()) {
                    String rest = methodName.substring(prefix.length());
                    return Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
                }
            }
            return methodName;
        }
        if (!getter && methodName.startsWith("set") && methodName.length() > 3) {
            String rest = methodName.substring(3);
            return Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
        }
        for (String prefix : new String[] {"get", "is"}) {
            if (methodName.startsWith(prefix) && methodName.length() > prefix.length()) {
                String rest = methodName.substring(prefix.length());
                return Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
            }
        }
        return methodName;
    }
}
