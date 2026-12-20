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
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * 第 77 轮（B4-21）：target-merged 直接派发的 {@code @Inject} 子集。
 *
 * <p>此前 abstract/interface 与无无参构造混入只要存在读写 {@code this}/{@code @Shadow} 状态
 * 的实例 handler，就在注册期被整条跳过（125 个 `uses this` 相关混入），因为 v1 的独立 mixin
 * holder 不是目标实例。真实 Mixin 的做法是把 handler 合并进目标类，让 {@code this} 就是目标
 * 对象。本轮把该语义从 {@code @Inject} 推广到全部已支持注入器（{@code @Inject/@ModifyVariable/
 * @ModifyArg/@Redirect/@ModifyConstant/@ModifyReturnValue}），并对 concrete no-arg-ctor 混入中
 * 使用目标状态的可复制 handler 同样改走直接派发（避免 holder 上的 `this` 强转/字段访问在
 * 运行期抛 ClassCastException）。对满足下列条件的实例 handler 实现该语义：</p>
 * <ul>
 *   <li>handler 与它递归调用的本类 helper 的字节码只访问 {@code @Shadow} 字段/方法（复制到目标
 *       后 owner 重定向到目标类，即访问目标状态）、外部类/目标类型（含 {@code (Target)this}
 *       强转）、以及自身静态/私有 helper（递归复制）；</li>
 *   <li>没有本类自有静态字段、内部类、{@code invokedynamic}/方法句柄、非 @Shadow 的
 *       本类方法调用、其它 Sponge API 类型；本类自有实例字段会被合并进目标类（第 83 轮，
 *       若该混入已因接口织入把同名同描述字段加入目标则复用同一字段）；</li>
 *   <li>Sponge {@code CallbackInfo}/{@code CallbackInfoReturnable} 引用整体改写为自研
 *       {@code CallbackInfo}/{@code CallbackInfoReturnable}（handler 与 helper 的描述符、方法
 *       owner、类型指令、try-catch、局部变量表一致改写）。</li>
 * </ul>
 *
 * <p>复制后的 handler 以 {@code public synthetic} 唯一方法名放进目标类；{@code @Inject} hook
 * 在目标方法内直接 {@code ALOAD 0 + handler 形参 → INVOKEVIRTUAL target.handler}，不再经
 * {@code MixinDispatch} 反射/holder。回调对象仍是同一个自研 CallbackInfo/CIR，cancel/返回值
 * 语义不变。不满足条件的 handler 仍走既有安全门控跳过（绝不半应用）。</p>
 */
final class DirectInjectSupport {

    static final String SPONGE_CI = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    static final String SPONGE_CIR =
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    static final String OUR_CI = "com/mcchajian/rt/mixin/CallbackInfo";
    static final String OUR_CIR = "com/mcchajian/rt/mixin/CallbackInfoReturnable";
    private static final String SPONGE_PREFIX = "org/spongepowered/";

    private DirectInjectSupport() {
    }

    /** 复制到目标类后的 handler 调用信息。 */
    static final class Copy {
        final String owner;
        final String name;
        final String desc;

        Copy(final String owner, final String name, final String desc) {
            this.owner = owner;
            this.name = name;
            this.desc = desc;
        }
    }

    private static ClassNode parse(final byte[] bytes, final int flags) {
        final ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, flags);
        return node;
    }

    private static String handlerKey(final MixinInfo.InjectSpec spec) {
        return spec.handlerName() + spec.handlerDesc();
    }

    /**
     * 混入是否至少有一个**实例** handler（六类注入器）。用于决定 abstract/interface 与
     * 无无参构造安全门控是否生效：只有静态 handler 的混入不需要 holder，也不应被
     * "this/@Shadow 状态" 门控误伤（静态 handler 的局部槽 0 是第一个实参，不是 this）。
     * 字节码里找不到的 handler（继承/解析失败）保守按实例处理，仍由既有流程报错。
     */
    /**
     * 混入是否声明了任意实例 handler（六类注入器，含无无参构造时会被单独跳过的 MRV）。
     * 用于懒探测无参构造：只有确实存在实例 handler 时才调用 {@code getDeclaredConstructors}
     * （对无任何已识别 handler 的混入，如 friendsandfoes DataFixersMixin，提前反射构造器会
     * 触发其 MixinExtras 字节码 VerifyError，而旧行为是应用但不处理其 WrapOperation）。
     */
    static boolean hasAnyInstanceHandler(final byte[] bytes, final MixinInfo info) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        final ClassNode mixin;
        try {
            mixin = parse(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return true;
        }
        final java.util.Map<String, MethodNode> methods = new LinkedHashMap<String, MethodNode>();
        for (MethodNode m : mixin.methods) {
            methods.put(m.name + m.desc, m);
        }
        final java.util.List<String> keys = new java.util.ArrayList<String>();
        for (MixinInfo.InjectSpec spec : info.injects()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyVariableSpec spec : info.modifyVariables()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (String key : keys) {
            final MethodNode m = methods.get(key);
            if (m == null || (m.access & Opcodes.ACC_STATIC) == 0) {
                return true;
            }
        }
        return false;
    }

    static boolean hasInstanceHandler(final byte[] bytes, final MixinInfo info,
                                      final boolean hasNoArgCtor) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        final ClassNode mixin;
        try {
            mixin = parse(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return true;
        }
        final java.util.Map<String, MethodNode> methods = new LinkedHashMap<String, MethodNode>();
        for (MethodNode m : mixin.methods) {
            methods.put(m.name + m.desc, m);
        }
        final java.util.List<String> alwaysKeys = new java.util.ArrayList<String>();
        for (MixinInfo.InjectSpec spec : info.injects()) {
            alwaysKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyVariableSpec spec : info.modifyVariables()) {
            alwaysKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            alwaysKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            alwaysKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            alwaysKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (String key : alwaysKeys) {
            final MethodNode m = methods.get(key);
            if (m == null || (m.access & Opcodes.ACC_STATIC) == 0) {
                return true;
            }
        }
        // 第 70 轮语义：无无参构造混入的实例 @ModifyReturnValue handler 本来就只跳过该 MRV
        // 规格（recordSkip），不进入 needsInstance；门控不应因它误伤整个混入。
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            if (!hasNoArgCtor) {
                continue;
            }
            final MethodNode m = methods.get(spec.handlerName() + spec.handlerDesc());
            if (m == null || (m.access & Opcodes.ACC_STATIC) == 0) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> shadowFieldNames(final MixinInfo info) {
        final Set<String> out = new LinkedHashSet<String>();
        for (MixinInfo.ShadowMember s : info.shadows()) {
            if (s.isField()) {
                out.add(s.name());
            }
        }
        return out;
    }

    private static Set<String> shadowMethodKeys(final MixinInfo info) {
        final Set<String> out = new LinkedHashSet<String>();
        for (MixinInfo.ShadowMember s : info.shadows()) {
            if (!s.isField()) {
                out.add(s.name() + s.desc());
            }
        }
        return out;
    }

    /** 全部已支持注入器规格的 handler key -> handlerDesc（同名同描述符合并）。 */
    static Map<String, String> handlerDescriptions(final MixinInfo info) {
        final Map<String, String> out = new LinkedHashMap<String, String>();
        for (MixinInfo.InjectSpec spec : info.injects()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        for (MixinInfo.ModifyVariableSpec spec : info.modifyVariables()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            out.putIfAbsent(spec.handlerName() + spec.handlerDesc(), spec.handlerDesc());
        }
        return out;
    }

    /**
     * 分析混入类字节码，返回可安全直接复制进目标类的实例 handler key（{@code handlerName +
     * handlerDesc}）集合（覆盖全部已支持注入器种类）。不修改任何状态；纯字节码判定。
     */
    static Set<String> eligibleDirectHandlers(final byte[] bytes, final MixinInfo info) {
        final Set<String> eligible = new LinkedHashSet<String>();
        final Map<String, String> keys = handlerDescriptions(info);
        if (bytes == null || bytes.length == 0 || keys.isEmpty()) {
            return eligible;
        }
        final ClassNode mixin;
        try {
            mixin = parse(bytes, 0);
        } catch (RuntimeException e) {
            return eligible;
        }
        final Set<String> shadowFields = shadowFieldNames(info);
        final Set<String> shadowMethods = shadowMethodKeys(info);
        final Map<String, FieldNode> ownFields = ownInstanceFields(mixin, shadowFields);
        final Map<String, MethodNode> allMethods = new LinkedHashMap<String, MethodNode>();
        final Map<String, MethodNode> ownMethods = new LinkedHashMap<String, MethodNode>();
        for (MethodNode m : mixin.methods) {
            final String key = m.name + m.desc;
            allMethods.put(key, m);
            if (!"<init>".equals(m.name) && !"<clinit>".equals(m.name)
                    && !shadowMethods.contains(key)) {
                ownMethods.put(key, m);
            }
        }
        for (String key : keys.keySet()) {
            final MethodNode handler = allMethods.get(key);
            if (handler == null || (handler.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            final String reason = copyBlockReason(mixin.name, handler, shadowFields, shadowMethods,
                    ownFields, ownMethods, new LinkedHashSet<String>());
            if (reason == null) {
                eligible.add(key);
            }
        }
        return eligible;
    }

    private static String copyBlockReason(final String mixinInternal, final MethodNode method,
                                          final Set<String> shadowFields,
                                          final Set<String> shadowMethods,
                                          final Map<String, FieldNode> ownFields,
                                          final Map<String, MethodNode> ownMethods,
                                          final Set<String> visiting) {
        final String key = method.name + method.desc;
        if (!visiting.add(key)) {
            return null;
        }
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            return "helper " + key + " is abstract/native";
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
             insn = insn.getNext()) {
            if (insn instanceof FieldInsnNode) {
                final FieldInsnNode field = (FieldInsnNode) insn;
                if (field.owner.equals(mixinInternal)) {
                    if (!shadowFields.contains(field.name)) {
                        final FieldNode own = ownFields.get(field.name);
                        if (own == null || !own.desc.equals(field.desc)) {
                            return "own static/unknown field " + field.name + " in " + key;
                        }
                        if (containsSpongeType(field.desc)
                                || containsMixinType(field.desc, mixinInternal)) {
                            return "own field " + field.name + " has unsupported descriptor "
                                    + field.desc;
                        }
                    } else if (containsSpongeType(field.desc)
                            || containsMixinType(field.desc, mixinInternal)) {
                        return "shadow field " + field.name + " has unsupported descriptor "
                                + field.desc;
                    }
                } else if (field.owner.startsWith(mixinInternal + "$")) {
                    return "inner-class field " + field.owner + "." + field.name;
                } else if (containsSpongeType(field.desc)) {
                    return "external field " + field.owner + "." + field.name
                            + " uses Sponge type " + field.desc;
                } else if (containsMixinType(field.desc, mixinInternal)) {
                    return "external field " + field.owner + "." + field.name
                            + " uses mixin type " + field.desc;
                }
            } else if (insn instanceof MethodInsnNode) {
                final MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals(mixinInternal)) {
                    final String callee = call.name + call.desc;
                    if (shadowMethods.contains(callee)) {
                        if (containsSpongeType(call.desc)
                                || containsMixinType(call.desc, mixinInternal)) {
                            return "shadow method call " + callee + " has unsupported descriptor";
                        }
                        continue;
                    }
                    if ("<init>".equals(call.name)) {
                        return "constructs mixin class in " + key;
                    }
                    final MethodNode helper = ownMethods.get(callee);
                    if (helper == null) {
                        return "own method unresolved " + callee + " in " + key;
                    }
                    if (containsMixinType(call.desc, mixinInternal)) {
                        return "helper call " + callee + " passes mixin type in descriptor";
                    }
                    final String nested = copyBlockReason(mixinInternal, helper, shadowFields,
                            shadowMethods, ownFields, ownMethods, visiting);
                    if (nested != null) {
                        return nested;
                    }
                } else if (call.owner.startsWith(mixinInternal + "$")) {
                    return "inner-class method " + call.owner + "." + call.name;
                } else if (call.owner.equals(SPONGE_CI) || call.owner.equals(SPONGE_CIR)) {
                    if (!allowedCallbackCall(call.owner, call.name, call.desc)) {
                        return "unsupported CallbackInfo call " + call.name + call.desc
                                + " in " + key;
                    }
                    // rewritten to our CallbackInfo/CallbackInfoReturnable on copy
                } else if (call.owner.startsWith(SPONGE_PREFIX)) {
                    return "unsupported Sponge API " + call.owner + "." + call.name;
                } else {
                    // 外部/目标方法：若其签名要求 Sponge 类型或本 mixin 类型，复制后的 handler
                    // 传 self（目标实例）/自研 CallbackInfo 会触发 VerifyError，明确不复制。
                    if (containsSpongeType(call.desc)) {
                        return "external call " + call.owner + "." + call.name
                                + " requires Sponge type in " + call.desc;
                    }
                    if (containsMixinType(call.desc, mixinInternal)) {
                        return "external call " + call.owner + "." + call.name
                                + " requires mixin type in " + call.desc;
                    }
                }
            } else if (insn instanceof TypeInsnNode) {
                final String desc = ((TypeInsnNode) insn).desc;
                if (desc.equals(mixinInternal) || desc.startsWith(mixinInternal + "$")) {
                    return "mixin/inner type " + desc + " in " + key;
                }
                if (desc.equals(SPONGE_CI) || desc.equals(SPONGE_CIR)) {
                    if (insn.getOpcode() == Opcodes.NEW) {
                        return "constructs Sponge callback type " + desc;
                    }
                    // rewritten
                } else if (desc.startsWith(SPONGE_PREFIX)) {
                    return "unsupported Sponge type " + desc;
                }
            } else if (insn instanceof InvokeDynamicInsnNode) {
                return "invokedynamic in " + key;
            } else if (insn instanceof LdcInsnNode) {
                final Object cst = ((LdcInsnNode) insn).cst;
                if (cst instanceof Type) {
                    final Type type = (Type) cst;
                    final String internal = type.getSort() == Type.ARRAY
                            ? type.getDescriptor() : type.getInternalName();
                    if (internal.equals(mixinInternal) || internal.startsWith(mixinInternal + "$")
                            || internal.contains("L" + mixinInternal + ";")
                            || internal.contains("L" + mixinInternal + "$")) {
                        return "mixin/inner type constant " + internal + " in " + key;
                    }
                    if (containsSpongeType(internal)
                            && !internal.equals(SPONGE_CI) && !internal.equals(SPONGE_CIR)
                            && !internal.equals("[" + "L" + SPONGE_CI + ";")
                            && !internal.equals("[" + "L" + SPONGE_CIR + ";")) {
                        return "unsupported Sponge type constant " + internal;
                    }
                } else if (cst instanceof org.objectweb.asm.Handle
                        || cst instanceof org.objectweb.asm.ConstantDynamic) {
                    return "method handle/dynamic constant in " + key;
                }
            }
        }
        if (method.tryCatchBlocks != null) {
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                final String type = block.type;
                if (type == null) {
                    continue;
                }
                if (type.equals(mixinInternal) || type.startsWith(mixinInternal + "$")) {
                    return "catch mixin/inner type " + type + " in " + key;
                }
                if (type.startsWith(SPONGE_PREFIX) && !type.equals(SPONGE_CI)
                        && !type.equals(SPONGE_CIR)) {
                    return "unsupported Sponge catch type " + type;
                }
            }
        }
        return null;
    }

    private static String rewriteSpongeDescriptor(final String desc) {
        if (desc == null) {
            return null;
        }
        if (desc.indexOf("org/spongepowered/asm/mixin/injection/callback/") < 0) {
            return desc;
        }
        return desc.replace("L" + SPONGE_CIR + ";", "L" + OUR_CIR + ";")
                .replace("L" + SPONGE_CI + ";", "L" + OUR_CI + ";");
    }

    private static String rewriteClassType(final String internal) {
        if (SPONGE_CIR.equals(internal)) {
            return OUR_CIR;
        }
        if (SPONGE_CI.equals(internal)) {
            return OUR_CI;
        }
        return internal;
    }

    private static boolean containsSpongeType(final String desc) {
        return desc != null && desc.contains("org/spongepowered/");
    }

    private static boolean containsMixinType(final String desc, final String mixinInternal) {
        if (desc == null) {
            return false;
        }
        return desc.contains("L" + mixinInternal + ";")
                || desc.contains("L" + mixinInternal + "$");
    }

    /** 允许 handler 正文直接调用的 Sponge CallbackInfo/CIR 方法（复制后改指自研类）。 */
    private static boolean allowedCallbackCall(final String owner, final String name,
                                               final String desc) {
        final boolean cir = SPONGE_CIR.equals(owner);
        if ("cancel".equals(name)) {
            return "()V".equals(desc);
        }
        if ("isCancelled".equals(name)) {
            return "()Z".equals(desc);
        }
        if ("getTarget".equals(name) || "getMethodName".equals(name)
                || "getMethodDesc".equals(name)) {
            return "()Ljava/lang/Object;".equals(desc)
                    || "()Ljava/lang/String;".equals(desc);
        }
        if (!cir) {
            return false;
        }
        if ("getReturnValue".equals(name)) {
            return "()Ljava/lang/Object;".equals(desc);
        }
        if ("getReturnValueZ".equals(name)) {
            return "()Z".equals(desc);
        }
        if ("getReturnValueB".equals(name)) {
            return "()B".equals(desc);
        }
        if ("getReturnValueC".equals(name)) {
            return "()C".equals(desc);
        }
        if ("getReturnValueS".equals(name)) {
            return "()S".equals(desc);
        }
        if ("getReturnValueI".equals(name)) {
            return "()I".equals(desc);
        }
        if ("getReturnValueJ".equals(name)) {
            return "()J".equals(desc);
        }
        if ("getReturnValueF".equals(name)) {
            return "()F".equals(desc);
        }
        if ("getReturnValueD".equals(name)) {
            return "()D".equals(desc);
        }
        if ("isReturned".equals(name)) {
            return "()Z".equals(desc);
        }
        if ("setReturnValue".equals(name)) {
            return "(Ljava/lang/Object;)V".equals(desc) || "(Z)V".equals(desc)
                    || "(B)V".equals(desc) || "(C)V".equals(desc)
                    || "(S)V".equals(desc) || "(I)V".equals(desc)
                    || "(J)V".equals(desc) || "(F)V".equals(desc)
                    || "(D)V".equals(desc);
        }
        return false;
    }

    private static String uniqueMethodName(final String base, final Set<String> usedNames) {
        String name = base;
        int n = 2;
        while (usedNames.contains(name)) {
            name = base + "$" + (n++);
        }
        usedNames.add(name);
        return name;
    }

    /**
     * 把 {@code wantedKeys} 中可复制的 handler（及其 helper）复制进目标 {@code target}，返回
     * handlerKey -> 目标类中已改写方法信息。目标为接口/字节码缺失/分析失败时返回空表（调用方
     * 对 direct-only 注入点明确跳过）。
     */
    static Map<String, Copy> prepare(final byte[] mixinBytes, final MixinInfo info,
                                     final ClassNode target, final String mixinFqn,
                                     final Set<String> wantedKeys,
                                     final Map<String, String> ownFieldAliases) {
        final Map<String, Copy> out = new LinkedHashMap<String, Copy>();
        if (mixinBytes == null || mixinBytes.length == 0 || wantedKeys == null
                || wantedKeys.isEmpty() || (target.access & Opcodes.ACC_INTERFACE) != 0) {
            return out;
        }
        final ClassNode mixin;
        try {
            mixin = parse(mixinBytes, 0);
        } catch (RuntimeException e) {
            return out;
        }
        final Set<String> shadowFields = shadowFieldNames(info);
        final Set<String> shadowMethods = shadowMethodKeys(info);
        final Map<String, FieldNode> ownFields = ownInstanceFields(mixin, shadowFields);
        final Map<String, String> aliases = ownFieldAliases == null
                ? java.util.Collections.<String, String>emptyMap() : ownFieldAliases;
        final Map<String, String> mappedOwnFields = new LinkedHashMap<String, String>();
        final Set<String> usedFieldNames = new LinkedHashSet<String>();
        for (FieldNode existing : target.fields) {
            usedFieldNames.add(existing.name);
        }
        final Map<String, MethodNode> allMethods = new LinkedHashMap<String, MethodNode>();
        final Map<String, MethodNode> ownMethods = new LinkedHashMap<String, MethodNode>();
        for (MethodNode m : mixin.methods) {
            final String key = m.name + m.desc;
            allMethods.put(key, m);
            if (!"<init>".equals(m.name) && !"<clinit>".equals(m.name)
                    && !shadowMethods.contains(key)) {
                ownMethods.put(key, m);
            }
        }
        // 同一混入的多个 handler 可能调用同一个 helper，多个混入也可能各自带同名 helper；
        // 目标类里每个 helper 只复制一次，且所有新方法名在当前目标类全局唯一。
        final Map<String, String> preparedHelpers = new LinkedHashMap<String, String>();
        final Set<String> usedNames = new LinkedHashSet<String>();
        for (MethodNode existing : target.methods) {
            usedNames.add(existing.name);
        }
        final Map<String, String> wanted = handlerDescriptions(info);
        for (Map.Entry<String, String> wantedEntry : wanted.entrySet()) {
            final String key = wantedEntry.getKey();
            if (!wantedKeys.contains(key) || out.containsKey(key)) {
                continue;
            }
            final MethodNode handler = allMethods.get(key);
            if (handler == null || (handler.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            try {
                final Map<String, MethodNode> helpers = new LinkedHashMap<String, MethodNode>();
                collectHelpers(mixin.name, handler, shadowMethods, ownMethods, helpers,
                        new LinkedHashSet<String>());
                final Map<String, String> helperNames = new LinkedHashMap<String, String>();
                for (String helperKey : helpers.keySet()) {
                    String name = preparedHelpers.get(helperKey);
                    if (name == null) {
                        name = uniqueMethodName("mcchajian$direct$h$"
                                + Integer.toHexString(helperKey.hashCode()), usedNames);
                    }
                    helperNames.put(helperKey, name);
                }
                for (Map.Entry<String, MethodNode> entry : helpers.entrySet()) {
                    final String helperKey = entry.getKey();
                    if (preparedHelpers.containsKey(helperKey)) {
                        continue;
                    }
                    final MethodNode helper = entry.getValue();
                    final String helperName = helperNames.get(helperKey);
                    rewriteMethod(mixin.name, target.name, helper, helperName,
                            shadowFields, shadowMethods, helperNames, ownFields, aliases,
                            mappedOwnFields, usedFieldNames, target, info, mixinFqn);
                    target.methods.add(helper);
                    preparedHelpers.put(helperKey, helperName);
                }
                final String handlerName = uniqueMethodName(
                        "mcchajian$direct$" + Integer.toHexString(key.hashCode()), usedNames);
                rewriteMethod(mixin.name, target.name, handler, handlerName, shadowFields,
                        shadowMethods, helperNames, ownFields, aliases, mappedOwnFields,
                        usedFieldNames, target, info, mixinFqn);
                target.methods.add(handler);
                out.put(key, new Copy(target.name, handlerName,
                        rewriteSpongeDescriptor(wantedEntry.getValue())));
            } catch (RuntimeException e) {
                // 单个 handler 复制失败不影响其它 handler；其 direct-only 注入点在
                // MixinTransformer 中会因缺 Copy 而明确跳过。
            }
        }
        return out;
    }

    private static void collectHelpers(final String mixinInternal, final MethodNode method,
                                       final Set<String> shadowMethods,
                                       final Map<String, MethodNode> ownMethods,
                                       final Map<String, MethodNode> out,
                                       final Set<String> visiting) {
        if (!visiting.add(method.name + method.desc)) {
            return;
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
             insn = insn.getNext()) {
            if (!(insn instanceof MethodInsnNode)) {
                continue;
            }
            final MethodInsnNode call = (MethodInsnNode) insn;
            if (!call.owner.equals(mixinInternal)) {
                continue;
            }
            final String callee = call.name + call.desc;
            if (shadowMethods.contains(callee) || ownMethods.get(callee) == null) {
                continue;
            }
            final MethodNode helper = ownMethods.get(callee);
            if ((helper.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                throw new MixinException("direct-dispatch helper is abstract/native: " + callee);
            }
            out.put(callee, helper);
            collectHelpers(mixinInternal, helper, shadowMethods, ownMethods, out, visiting);
        }
    }

    /** 混入类声明的非 {@code @Shadow} 实例字段（可随 direct handler 复制合并进目标类）。 */
    private static Map<String, FieldNode> ownInstanceFields(final ClassNode mixin,
                                                             final Set<String> shadowFields) {
        final Map<String, FieldNode> out = new LinkedHashMap<String, FieldNode>();
        for (FieldNode field : mixin.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0 || shadowFields.contains(field.name)) {
                continue;
            }
            out.put(field.name, field);
        }
        return out;
    }

    private static boolean hasField(final ClassNode target, final String name,
                                    final String desc) {
        for (FieldNode field : target.fields) {
            if (field.name.equals(name) && field.desc.equals(desc)) {
                return true;
            }
        }
        return false;
    }

    private static void rewriteMethod(final String mixinInternal, final String targetInternal,
                                      final MethodNode method, final String newName,
                                      final Set<String> shadowFields,
                                      final Set<String> shadowMethods,
                                      final Map<String, String> helperNames,
                                      final Map<String, FieldNode> ownFields,
                                      final Map<String, String> ownFieldAliases,
                                      final Map<String, String> mappedOwnFields,
                                      final Set<String> usedFieldNames,
                                      final ClassNode target,
                                      final MixinInfo info, final String mixinFqn) {
        final boolean wasStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        method.name = newName;
        method.desc = rewriteSpongeDescriptor(method.desc);
        // 保留静态性：handler 调用静态 helper 的字节码仍是 INVOKESTATIC；若把 helper 误改成
        // 实例方法，目标类加载时会出现 "Bad type on operand stack"/NoSuchMethodError。
        method.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC
                | (wasStatic ? Opcodes.ACC_STATIC : 0);
        method.signature = null;
        method.visibleAnnotations = null;
        method.invisibleAnnotations = null;
        method.visibleTypeAnnotations = null;
        method.invisibleTypeAnnotations = null;
        method.visibleParameterAnnotations = null;
        method.invisibleParameterAnnotations = null;
        method.visibleLocalVariableAnnotations = null;
        method.invisibleLocalVariableAnnotations = null;
        method.annotationDefault = null;
        method.parameters = null;
        method.localVariables = null;
        method.attrs = null;
        method.maxStack = 0;
        method.maxLocals = 0;
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; ) {
            final AbstractInsnNode next = insn.getNext();
            if (insn instanceof FrameNode) {
                method.instructions.remove(insn);
                insn = next;
                continue;
            }
            if (insn instanceof FieldInsnNode) {
                final FieldInsnNode field = (FieldInsnNode) insn;
                if (field.owner.equals(mixinInternal)) {
                    if (shadowFields.contains(field.name)) {
                        field.owner = targetInternal;
                    } else {
                        final FieldNode own = ownFields.get(field.name);
                        if (own == null || !own.desc.equals(field.desc)) {
                            throw new MixinException("direct-dispatch reference to own "
                                    + "static/unknown field " + field.name + " in " + mixinFqn);
                        }
                        String mapped = mappedOwnFields.get(field.name);
                        if (mapped == null) {
                            final String alias = ownFieldAliases.get(field.name);
                            if (alias != null && hasField(target, alias, field.desc)) {
                                mapped = alias;
                            } else {
                                final String base = "mcchajian$direct$f$"
                                        + Integer.toHexString((field.name + ":" + field.desc)
                                        .hashCode());
                                mapped = base;
                                int n = 2;
                                while (usedFieldNames.contains(mapped)) {
                                    mapped = base + "$" + (n++);
                                }
                                usedFieldNames.add(mapped);
                                target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE
                                        | Opcodes.ACC_SYNTHETIC, mapped, field.desc, null,
                                        null));
                            }
                            mappedOwnFields.put(field.name, mapped);
                        }
                        field.owner = targetInternal;
                        field.name = mapped;
                    }
                }
            } else if (insn instanceof MethodInsnNode) {
                final MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals(mixinInternal)) {
                    final String callee = call.name + call.desc;
                    if (shadowMethods.contains(callee)) {
                        call.owner = targetInternal;
                        call.desc = rewriteSpongeDescriptor(call.desc);
                        if (call.getOpcode() == Opcodes.INVOKESPECIAL) {
                            call.setOpcode(Opcodes.INVOKEVIRTUAL);
                        }
                    } else {
                        final String mapped = helperNames.get(callee);
                        if (mapped == null) {
                            throw new MixinException("direct-dispatch unresolved helper "
                                    + callee + " in " + mixinFqn);
                        }
                        call.owner = targetInternal;
                        call.name = mapped;
                        call.desc = rewriteSpongeDescriptor(call.desc);
                        call.setOpcode(call.getOpcode() == Opcodes.INVOKESTATIC
                                ? Opcodes.INVOKESTATIC : Opcodes.INVOKEVIRTUAL);
                    }
                } else if (call.owner.equals(SPONGE_CI) || call.owner.equals(SPONGE_CIR)) {
                    call.owner = rewriteClassType(call.owner);
                    call.desc = rewriteSpongeDescriptor(call.desc);
                }
            } else if (insn instanceof TypeInsnNode) {
                final TypeInsnNode type = (TypeInsnNode) insn;
                type.desc = type.desc.startsWith("[")
                        ? rewriteSpongeDescriptor(type.desc)
                        : rewriteClassType(type.desc);
            } else if (insn instanceof LdcInsnNode) {
                final LdcInsnNode ldc = (LdcInsnNode) insn;
                if (ldc.cst instanceof Type) {
                    final Type t = (Type) ldc.cst;
                    if (t.getSort() == Type.OBJECT) {
                        final String internal = rewriteClassType(t.getInternalName());
                        if (!internal.equals(t.getInternalName())) {
                            ldc.cst = Type.getObjectType(internal);
                        }
                    } else if (t.getSort() == Type.ARRAY && containsSpongeType(t.getDescriptor())) {
                        ldc.cst = Type.getType(rewriteSpongeDescriptor(t.getDescriptor()));
                    }
                }
            }
            insn = next;
        }
        if (method.tryCatchBlocks != null) {
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                if (block.type != null) {
                    block.type = rewriteClassType(block.type);
                }
            }
        }
    }
}
