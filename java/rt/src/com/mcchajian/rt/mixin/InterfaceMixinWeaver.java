package com.mcchajian.rt.mixin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Adds the interfaces a mixin declares to its target, together with exactly the mixin members
 * those interfaces need.
 *
 * <p>Real Mixin adds every interface a mixin class implements to the target, so
 * {@code target instanceof ThatInterface} holds. Two earlier attempts here failed and are
 * documented in docs/audits/2026-12-17-shadow-mod-type-visibility.md:
 *
 * <ul>
 *   <li>adding only the interface edge turned ClassCastException into AbstractMethodError -
 *       the interface has abstract methods the target does not implement;</li>
 *   <li>copying the whole mixin (every field, every method) regressed the pack from
 *       initialized=87 to 74, because @Inject handlers and @Unique helpers brought their own
 *       mod-private state machine into a vanilla class.</li>
 * </ul>
 *
 * <p>The difference here is scope. Only methods that actually implement an interface method are
 * transplanted, and only the fields and helper methods they transitively reference. A mixin's
 * @Inject/@ModifyVariable handlers, @Unique helpers and anything else the interfaces do not need
 * stay out of the target. This is what makes the transplant link-closed without dragging a
 * private state machine along.
 *
 * <p>Everything is refused rather than half-applied: if any interface method cannot be resolved
 * or its dependency set cannot be satisfied, the caller records an explicit skip and the target
 * is left byte-identical.
 */
final class InterfaceMixinWeaver implements Opcodes {

    /** Result of one attempt, so the caller can log a precise reason instead of guessing. */
    static final class Outcome {
        final List<String> addedInterfaces = new ArrayList<String>();
        final List<String> addedMethods = new ArrayList<String>();
        final List<String> addedFields = new ArrayList<String>();
        final List<String> refused = new ArrayList<String>();
        /** 第 83 轮：本混入自有字段 → 目标类字段名（当前同名；供 direct handler 复制复用同一字段）。 */
        final Map<String, String> ownFieldAliases = new LinkedHashMap<String, String>();

        boolean changed() {
            // 第 92 轮：接口边可能已由同目标兄弟混入先加入（如 AttachmentTargetImpl 由
            // AttachmentTargetsMixin 先加，EntityMixin 随后只补方法/字段）；此时 addedMethods/
            // addedFields 仍代表真实织入，必须算 changed 以记录日志并传递 ownFieldAliases。
            return !addedInterfaces.isEmpty() || !addedMethods.isEmpty()
                    || !addedFields.isEmpty();
        }

        String summary() {
            return "interfaces=" + addedInterfaces.size()
                    + " methods=" + addedMethods.size()
                    + " fields=" + addedFields.size();
        }
    }

    private InterfaceMixinWeaver() {}

    /**
     * Weaves {@code mixinBytes} (the mixin class file) into {@code target}.
     *
     * @param resolver loader used to read interface method lists; must see the mod classes
     */
    static Outcome apply(ClassNode target, byte[] mixinBytes, MixinInfo info, ClassLoader resolver) {
        return apply(target, mixinBytes, info, resolver,
                java.util.Collections.<String>emptySet());
    }

    /**
     * 第 92 轮：{@code siblingMethods} 为同一目标上其它混入将提供的方法签名（{@code name+desc}，
     * 非 abstract/static）。真实 Mixin 合并同一目标全部混入后统一实现接口；Fabric attachment
     * 的 {@code AttachmentTargetsMixin} 依赖同目标上的 {@code EntityMixin}/{@code LevelMixin}/
     * {@code BlockEntityMixin}/{@code ChunkAccessMixin} 提供 {@code fabric_getDynamicRegistryManager}
     * 与 {@code fabric_shouldTryToSync}，因此接口抽象方法与 helper 只要由兄弟混入提供就
     * 允许本混入只加接口边/移植自己声明的方法。
     */
    static Outcome apply(ClassNode target, byte[] mixinBytes, MixinInfo info, ClassLoader resolver,
                         Set<String> siblingMethods) {
        return apply(target, mixinBytes, info, resolver, siblingMethods,
                java.util.Collections.<String>emptySet());
    }

    /**
     * 第 94 轮：{@code descendantMethods} 为同目标**子类目标**上的混入将提供的方法签名。
     * 当前目标为真实 abstract 但 shadow 树丢失 ACC_ABSTRACT 时（如 class_8609），其接口
     * 抽象方法（NetworkHandlerExtensions.getAddon）可由子类目标混入实现，允许当前目标只
     * 加接口边、不移植/不拒绝抽象方法。
     */
    static Outcome apply(ClassNode target, byte[] mixinBytes, MixinInfo info, ClassLoader resolver,
                         Set<String> siblingMethods, Set<String> descendantMethods) {
        Outcome outcome = new Outcome();
        final List<String> allDeclared = info.interfaces();
        // 第 74 轮：接口混入自身可以 extends 目标接口（如 Fabric transfer 的
        // ListBackedContainerMixin extends class_11596）。真实 Mixin 会把这类混入接口
        // 中的「目标接口」从待加边里剔除，只合并方法与其它接口；若原样 target.interfaces.add
        // 自身会形成 class_11596 -> ListBackedContainerMixin -> class_11596 循环，
        // JVM 抛 ClassCircularityError，连目标接口的普通加载都失败（并连带
        // ChiseledBookShelfBlockEntityMixin 目标 class_7716 加载失败）。这里过滤掉目标自身
        // 以及传递 extends 目标的接口；混入的接口方法仍按既有逻辑合并，其它接口边照加。
        final List<String> declared = new ArrayList<String>();
        for (String iface : allDeclared) {
            if (iface == null || iface.isEmpty()) {
                continue;
            }
            if (extendsInterface(iface, target.name, resolver)) {
                continue;
            }
            declared.add(iface);
        }
        if (mixinBytes == null) {
            return outcome;
        }
        if (declared.isEmpty()) {
            if (!allDeclared.isEmpty()) {
                outcome.refused.add("mixin interface only extends the target itself ("
                        + String.join(", ", allDeclared) + "); self-edge omitted");
            }
            return outcome;
        }
        ClassNode mixin = new ClassNode();
        new ClassReader(mixinBytes).accept(mixin, ClassReader.SKIP_FRAMES);

        // 1. Which interface methods does the target not already implement?
        //    A mixin method overrides an interface method - including a DEFAULT method, e.g.
        //    Architectury's InjectedItemPropertiesExtension.arch$tab(...) default throws
        //    UnsupportedOperationException - only when the mixin declares it. Abstract interface
        //    methods the mixin does not declare are refusals; default methods the mixin does not
        //    declare are inherited from the interface and need no transplant.
        Map<String, Boolean> ifaceMethods = new LinkedHashMap<String, Boolean>();
        for (String iface : declared) {
            ifaceMethods.putAll(interfaceMethods(iface, resolver));
        }
        // 第 91 轮：目标类可能通过已变换的父目标（如 class_2818 的父类 class_2791
        // 由 MixinChunk 织入 getComponentContainer）或原始父类链（class_1545 -> ... ->
        // class_1297 的 method_73183）已经满足接口方法；abstract/interface 目标允许留下
        // 抽象接口方法由子类实现（如 class_5217 是接口、CCA MixinWorldProperties 只是给
        // 接口加 ComponentProvider 边）。
        final boolean targetAbstract = (target.access & (ACC_ABSTRACT | ACC_INTERFACE)) != 0;
        Set<String> wanted = new LinkedHashSet<String>();
        for (Map.Entry<String, Boolean> entry : ifaceMethods.entrySet()) {
            final String sig = entry.getKey();
            if (implementsMethodInHierarchy(target, sig, resolver)
                    || siblingMethods.contains(sig)) {
                continue;
            }
            final MethodNode impl = findMethod(mixin, sig);
            if (impl == null) {
                if (entry.getValue()) {
                    if (targetAbstract || descendantMethods.contains(sig)) {
                        continue;
                    }
                    wanted.add(sig);
                }
                continue;
            }
            if ((impl.access & ACC_ABSTRACT) != 0) {
                if (targetAbstract) {
                    continue;
                }
                outcome.refused.add("interface method " + sig
                        + " is abstract in the mixin but target is concrete");
                return outcome;
            }
            if (!isShadowMethod(info, sig)) {
                wanted.add(sig);
            }
        }
        if (wanted.isEmpty()) {
            // The target already satisfies every interface method; only the edges are needed.
            for (String iface : declared) {
                addInterface(target, iface, outcome);
            }
            return outcome;
        }

        // 2. Find the mixin methods that implement them, plus the helpers/fields they use.
        Map<String, MethodNode> transplants = new LinkedHashMap<String, MethodNode>();
        Set<String> fields = new LinkedHashSet<String>();
        Set<String> visited = new LinkedHashSet<String>();
        Deque<String> pending = new ArrayDeque<String>(wanted);
        while (!pending.isEmpty()) {
            String sig = pending.removeFirst();
            if (!visited.add(sig)) {
                continue;
            }
            MethodNode impl = findMethod(mixin, sig);
            if (impl == null) {
                outcome.refused.add("interface method " + sig + " is not implemented by the mixin");
                return outcome;
            }
            if (isShadowMethod(info, sig)) {
                // A @Shadow method is the target's own method (the mixin only declares it to
                // refer to it); copying it in would duplicate the target member.
                outcome.refused.add("interface method " + sig + " is a @Shadow: not implemented by the mixin");
                return outcome;
            }
            transplants.put(sig, impl);
            for (String ref : references(impl, mixin.name)) {
                if (ref.startsWith("M:")) {
                    String callee = ref.substring(2);
                    if (isShadowMethod(info, callee)) {
                        // Calls to the target's own method: retarget() rewrites the owner, so
                        // the method must NOT be copied from the mixin (it is a @Shadow
                        // declaration, e.g. MappedRegistryMixin#method_40562).
                        continue;
                    }
                    if (visited.add(callee)) {
                        MethodNode helper = findMethod(mixin, callee);
                        // 第 91 轮：helper 引用可能是：
                        //  1) 目标类/父目标链已有方法（如 class_1937.method_30349、
                        //     class_1297.method_73183、父目标变换后的 getComponentContainer）；
                        //  2) 即将加入接口的 default 方法（如 AttachmentTargetImpl.
                        //     fabric_shouldTryToSync），加入接口边后 invokevirtual 可在运行期
                        //     解析到 default 实现；
                        //  3) abstract/interface 目标上的抽象接口方法，留给子类实现。
                        // retarget() 会把 mixin owner 改成目标 owner，调用无需复制 helper。
                        final Boolean ifaceAbstract = ifaceMethods.get(callee);
                        if (helper == null) {
                            if (implementsMethodInHierarchy(target, callee, resolver)
                                    || siblingMethods.contains(callee)) {
                                continue;
                            }
                            if (ifaceAbstract != null
                                    && (!ifaceAbstract.booleanValue() || targetAbstract)) {
                                continue;
                            }
                            if (ifaceAbstract != null && ifaceAbstract.booleanValue()
                                    && descendantMethods.contains(callee)) {
                                continue;
                            }
                            outcome.refused.add("helper " + callee + " is missing from the mixin");
                            return outcome;
                        }
                        if ((helper.access & ACC_ABSTRACT) != 0) {
                            if (implementsMethodInHierarchy(target, callee, resolver)
                                    || siblingMethods.contains(callee)) {
                                continue;
                            }
                            if (ifaceAbstract != null
                                    && (!ifaceAbstract.booleanValue() || targetAbstract)) {
                                continue;
                            }
                            if (ifaceAbstract != null && ifaceAbstract.booleanValue()
                                    && descendantMethods.contains(callee)) {
                                continue;
                            }
                            outcome.refused.add("abstract helper " + callee
                                    + " is not implemented by the target");
                            return outcome;
                        }
                        transplants.put(callee, helper);
                        pending.add(callee);
                    }
                } else {
                    fields.add(ref.substring(2));
                }
            }
        }

        // 3. Fields must not collide with the target; refuse rather than overwrite vanilla state.
        //    A @Shadow field is the target's own field (the mixin only declares it to refer to
        //    it): the references are retargeted, the field is neither copied nor a collision.
        for (String fieldSig : fields) {
            String name = fieldSig.substring(0, fieldSig.indexOf(':'));
            if (isShadowField(info, name)) {
                continue;
            }
            final String desc = fieldSig.substring(fieldSig.indexOf(':') + 1);
            for (FieldNode existing : target.fields) {
                if (existing.name.equals(name)) {
                    // 第 93 轮：同名同描述符的自有字段可复用（如 ohthetreesyoullgrow 与
                    // corgilib 的 MixinChunkAccess 都向 class_2791 添加
                    // private final List<class_2338> scheduledRandomTick；真实 Mixin 合并场景
                    // 下两者共用同一存储）；同名不同描述符仍拒绝。
                    if (existing.desc.equals(desc)) {
                        continue;
                    }
                    outcome.refused.add("field " + name
                            + " already exists on the target with descriptor " + existing.desc
                            + " (mixin declares " + desc + ")");
                    return outcome;
                }
            }
        }

        // 4. Commit: edges, fields, then methods (with owners retargeted to the target class).
        for (String iface : declared) {
            addInterface(target, iface, outcome);
        }
        for (String fieldSig : fields) {
            final int colon = fieldSig.indexOf(':');
            final String fieldName = fieldSig.substring(0, colon);
            final String fieldDesc = fieldSig.substring(colon + 1);
            if (isShadowField(info, fieldName)) {
                continue;
            }
            boolean reused = false;
            for (FieldNode existing : target.fields) {
                if (existing.name.equals(fieldName) && existing.desc.equals(fieldDesc)) {
                    reused = true;
                    break;
                }
            }
            if (reused) {
                outcome.ownFieldAliases.put(fieldName, fieldName);
                continue;
            }
            FieldNode field = findField(mixin, fieldSig);
            if (field == null) {
                outcome.refused.add("field " + fieldSig + " is missing from the mixin");
                return outcome;
            }
            target.fields.add(field);
            outcome.addedFields.add(field.name);
            outcome.ownFieldAliases.put(field.name, field.name);
        }
        for (Map.Entry<String, MethodNode> entry : transplants.entrySet()) {
            if (implementsMethodInHierarchy(target, entry.getKey(), resolver)) {
                // 同目标先前应用（如兄弟混入）已把该方法合并进目标：不重复添加，避免
                // 重复 name+desc 触发 ClassFormatError / 覆盖顺序歧义。
                continue;
            }
            MethodNode method = entry.getValue();
            retarget(method, mixin.name, target.name);
            target.methods.add(method);
            outcome.addedMethods.add(entry.getKey());
        }
        return outcome;
    }

    /**
     * 第 91 轮：目标类自身或父类链是否已实现 {@code name+desc}。父类优先读已变换字节
     * （{@link ShadowClassLoader#transformedBytes(String)}，父目标先于子目标变换），否则读原始
     * 影子/模组字节；不加载类、不触发验证。
     */
    private static boolean implementsMethodInHierarchy(ClassNode target, String sig,
                                                       ClassLoader resolver) {
        if (implementsMethod(target, sig)) {
            return true;
        }
        String sup = target.superName;
        int guard = 0;
        while (sup != null && !"java/lang/Object".equals(sup) && guard++ < 64) {
            final byte[] bytes = targetHierarchyBytes(sup, resolver);
            if (bytes == null) {
                break;
            }
            final ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
            if (implementsMethod(node, sig)) {
                return true;
            }
            sup = node.superName;
        }
        return false;
    }

    private static byte[] targetHierarchyBytes(String internalName, ClassLoader resolver) {
        if (resolver instanceof ShadowClassLoader) {
            final ShadowClassLoader shadow = (ShadowClassLoader) resolver;
            final byte[] transformed = shadow.transformedBytes(internalName);
            if (transformed != null) {
                return transformed;
            }
            final byte[] raw = shadow.rawClassBytes(internalName);
            if (raw != null) {
                return raw;
            }
        }
        return readInterfaceBytes(internalName, resolver);
    }

    private static void addInterface(ClassNode target, String iface, Outcome outcome) {
        if (!target.interfaces.contains(iface)) {
            target.interfaces.add(iface);
            outcome.addedInterfaces.add(iface);
        }
    }

    /**
     * Abstract method signatures ({@code name+descriptor}) declared by an interface and its
     * parents, read from bytecode.
     *
     * <p>Reflection ({@code getDeclaredMethods}) was the wrong tool here: resolving a method
     * signature loads its parameter/return types. FabricBlockState has a default method
     * returning BlockState, so scanning it while class_2680 was being transformed re-entered
     * ShadowClassLoader, whose recursion guard threw CNFE; ClassLoader.loadClass treats a
     * parent's CNFE as "not found" and the child loaders then synthesized a stub copy of
     * class_2680, producing loader-constraint LinkageErrors across the pack. ASM keeps
     * everything as descriptor strings and never loads a type.
     */
    /** 第 74 轮：接口 {@code iface} 是否就是 {@code targetName} 或经 superinterface 传递到达它。 */
    private static boolean extendsInterface(final String iface, final String targetName,
                                            final ClassLoader resolver) {
        if (iface.equals(targetName)) {
            return true;
        }
        final Deque<String> queue = new ArrayDeque<String>();
        final Set<String> seen = new LinkedHashSet<String>();
        queue.add(iface);
        while (!queue.isEmpty()) {
            final String current = queue.removeFirst();
            if (!seen.add(current)) {
                continue;
            }
            if (current.equals(targetName)) {
                return true;
            }
            final byte[] bytes = readInterfaceBytes(current, resolver);
            if (bytes == null) {
                continue;
            }
            final ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE
                    | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            queue.addAll(node.interfaces);
        }
        return false;
    }

    private static Map<String, Boolean> interfaceMethods(String iface, ClassLoader resolver) {
        // signature -> abstract (true) or default (false); instance methods only
        Map<String, Boolean> result = new LinkedHashMap<String, Boolean>();
        Deque<String> queue = new ArrayDeque<String>();
        Set<String> seen = new LinkedHashSet<String>();
        queue.add(iface);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!seen.add(current)) {
                continue;
            }
            final byte[] bytes = readInterfaceBytes(current, resolver);
            if (bytes == null) {
                throw new MixinException("interface " + current + " cannot be read by the "
                        + "mixin class loader");
            }
            final ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE
                    | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if ((node.access & Opcodes.ACC_INTERFACE) == 0) {
                throw new MixinException(current + " is declared as an interface edge but is not an interface");
            }
            for (MethodNode method : node.methods) {
                if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) != 0) {
                    continue; // static/private interface methods are not inherited
                }
                result.putIfAbsent(method.name + method.desc,
                        (method.access & Opcodes.ACC_ABSTRACT) != 0);
            }
            queue.addAll(node.interfaces);
        }
        return result;
    }

    static byte[] readInterfaceBytes(String internalName, ClassLoader resolver) {
        if (resolver instanceof ShadowClassLoader) {
            final byte[] bytes = ((ShadowClassLoader) resolver).rawClassBytes(internalName);
            if (bytes != null) {
                return bytes;
            }
        }
        if (resolver != null) {
            final byte[] bytes = readResource(resolver, internalName + ".class");
            if (bytes != null) {
                return bytes;
            }
        }
        // Last resort: resolve the interface without touching its method signatures, then ask
        // the defining loader for the resource.
        try {
            final Class<?> type = Class.forName(internalName.replace('/', '.'), false, resolver);
            return readResource(type.getClassLoader(), internalName + ".class");
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static byte[] readResource(ClassLoader loader, String path) {
        if (loader == null) {
            return null;
        }
        try (java.io.InputStream in = loader.getResourceAsStream(path)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** A @Shadow method belongs to the target (the mixin only declares it to refer to it). */
    private static boolean isShadowMethod(MixinInfo info, String sig) {
        if (info == null || info.shadows() == null) {
            return false;
        }
        final int colon = sig.indexOf('(');
        final String name = sig.substring(0, colon);
        final String desc = sig.substring(colon);
        for (MixinInfo.ShadowMember shadow : info.shadows()) {
            if (!shadow.isField() && shadow.name().equals(name) && shadow.desc().equals(desc)) {
                return true;
            }
        }
        return false;
    }

    /** A @Shadow field already exists on the target: not a collision and not to be copied in. */
    private static boolean isShadowField(MixinInfo info, String name) {
        if (info == null || info.shadows() == null) {
            return false;
        }
        for (MixinInfo.ShadowMember shadow : info.shadows()) {
            if (shadow.isField() && shadow.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsMethod(ClassNode target, String sig) {
        int colon = sig.indexOf('(');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon);
        for (MethodNode method : target.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)
                    && (method.access & ACC_ABSTRACT) == 0) {
                return true;
            }
        }
        return false;
    }

    private static MethodNode findMethod(ClassNode node, String sig) {
        int colon = sig.indexOf('(');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon);
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    private static FieldNode findField(ClassNode node, String sig) {
        int colon = sig.indexOf(':');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon + 1);
        for (FieldNode field : node.fields) {
            if (field.name.equals(name) && field.desc.equals(desc)) {
                return field;
            }
        }
        return null;
    }

    /**
     * Members a method touches on its own class, as {@code M:name+desc} or {@code F:name:desc}.
     * References to other classes are not followed: those resolve through the class loader.
     */
    private static List<String> references(MethodNode method, String owner) {
        List<String> result = new ArrayList<String>();
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(owner) && call.getOpcode() != INVOKESPECIAL) {
                    result.add("M:" + call.name + call.desc);
                }
            } else if (insn instanceof FieldInsnNode field) {
                if (field.owner.equals(owner)) {
                    result.add("F:" + field.name + ":" + field.desc);
                }
            } else if (insn instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode indy) {
                // Lambdas in a transplanted method body: the bootstrap handle references the
                // mixin's synthetic lambda$ method, which must be transplanted too.
                addHandleReference(result, indy.bsm, owner);
                if (indy.bsmArgs != null) {
                    for (Object arg : indy.bsmArgs) {
                        if (arg instanceof org.objectweb.asm.Handle handle) {
                            addHandleReference(result, handle, owner);
                        }
                    }
                }
            } else if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc
                    && ldc.cst instanceof org.objectweb.asm.Handle handle) {
                addHandleReference(result, handle, owner);
            }
        }
        return result;
    }

    private static void addHandleReference(List<String> result, org.objectweb.asm.Handle handle,
                                           String owner) {
        if (handle != null && owner.equals(handle.getOwner())
                && !"<init>".equals(handle.getName())) {
            result.add("M:" + handle.getName() + handle.getDesc());
        }
    }

    /** Point the copied members' own-class references at the target class. */
    private static void retarget(MethodNode method, String from, String to) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(from)) {
                    call.owner = to;
                }
            } else if (insn instanceof FieldInsnNode field) {
                if (field.owner.equals(from)) {
                    field.owner = to;
                }
            } else if (insn instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode indy) {
                // Capture descriptor / bootstrap handle / Handle constants must name the target.
                MixinTransformer.rewriteOwnIndy(indy, from, to);
            } else if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc) {
                ldc.cst = MixinTransformer.rewriteOwnConstant(ldc.cst, from, to);
            } else if (insn instanceof org.objectweb.asm.tree.TypeInsnNode type
                    && from.equals(type.desc)) {
                type.desc = to;
            }
        }
    }
}
