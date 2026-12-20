package com.mcchajian.rt.mixin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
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
        /** 第 95 轮：目标为接口（handler 作为 default 方法复制）时 hook 用 INVOKEINTERFACE。 */
        final boolean interfaceOwner;

        Copy(final String owner, final String name, final String desc) {
            this(owner, name, desc, false);
        }

        Copy(final String owner, final String name, final String desc,
             final boolean interfaceOwner) {
            this.owner = owner;
            this.name = name;
            this.desc = desc;
            this.interfaceOwner = interfaceOwner;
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
        // 自有实例字段合并的构造器边界：有真实无参构造器时完整允许；abstract/interface 且
        // 没有无参构造器时只允许非 final 字段（默认值语义，如 Fabric transfer 的
        // AbstractFurnaceBlockEntityMixin 的 boolean/计数缓存）；final 字段通常依赖混入构造器
        // 参数（如 MixinNoCtorThis 的 seed），拒绝合并；具体类无无参构造器时整类拒绝。
        final Map<String, FieldNode> ownFields = ownInstanceFields(mixin, shadowFields);
        if (!hasMethod(mixin, "<init>", "()V")) {
            if ((mixin.access & Opcodes.ACC_ABSTRACT) != 0) {
                ownFields.entrySet().removeIf(e -> (e.getValue().access & Opcodes.ACC_FINAL) != 0);
            } else {
                ownFields.clear();
            }
        }
        // 第 97 轮：自有实例字段若在混入构造器里被写入（如 MappedRegistry aliases/事件字段、
        // ChunkHolder fabric_currentEventLevelType），直接复制 handler 无法复制该构造器初始化，
        // 继续禁止连静态 <clinit> 一起合并；若构造器不写任何自有实例字段（字段仅惰性赋值/
        // 默认值，如 CarvedPumpkinBlockMixin 的 pattern 缓存），则允许 <clinit> 静态字段 +
        // handler + 惰性字段一起复制。
        final boolean ownFieldsCtorInit = ownFieldsInitializedInCtor(mixin, ownFields);
        // 第 99 轮：若混入构造器对自有字段的初始化可安全抽取（仅 ALOAD0/NEW/DUP/外部
        // <init>/外部 GETSTATIC/常量/自有字段 PUTFIELD），prepare 会把初始化合并进目标
        // 构造器；此时允许连静态 <clinit> 一起直接复制（MappedRegistry / ChunkHolder）。
        final boolean ctorInitSupported = !ownFieldsCtorInit
                || extractCtorOwnFieldInit(mixin, ownFields) != null;
        final Set<String> declaredMixinFields = new LinkedHashSet<String>();
        for (FieldNode declaredField : mixin.fields) {
            declaredMixinFields.add(declaredField.name);
        }
        final Map<String, FieldNode> ownStaticConstants = ownStaticConstantFields(mixin,
                shadowFields);
        final Map<String, FieldNode> ownStaticFields = ownStaticFields(mixin, shadowFields,
                ownStaticConstants);
        final Map<String, MethodNode> allMethods = new LinkedHashMap<String, MethodNode>();
        final Map<String, MethodNode> ownMethods = new LinkedHashMap<String, MethodNode>();
        final MethodNode mixinClinit = findDeclaredMethod(mixin, "<clinit>", "()V");
        for (MethodNode m : mixin.methods) {
            final String key = m.name + m.desc;
            allMethods.put(key, m);
            if (!"<init>".equals(m.name) && !"<clinit>".equals(m.name)
                    && !shadowMethods.contains(key)) {
                ownMethods.put(key, m);
            }
        }
        // 第 86 轮：混入 <clinit> 静态初始化是否可随 direct 复制并入目标；若不可（含未支持
        // 特性），引用非编译期静态字段的 handler 仍被 copyBlockReason 拒绝，其它 handler 不受影响。
        // 第 86/88 轮安全边界：
        // 1) 混入没有自有实例字段——自有实例字段的构造器初始化不会被复制（如
        //    MappedRegistryMixin 的 fabric 事件/缓存字段），静态字段放行后这些 handler
        //    被启用会在真实运行时读 null 字段；
        // 2) 第 88 轮起不再一律拒绝“继承模组父混入”的静态字段：父混入现在可正常应用
        //    （如 CCA MixinScoreboard -> class_269 织入 components/getComponentContainer），
        //    子目标通过父目标变换后字节的继承链解析父混入字段/方法（MixinServerScoreboard
        //    -> class_2995 extends class_269）。父混入自身未应用/无法解析时，prepare 仍按
        //    handler 记 direct dispatch unavailable，不会崩溃。
        final boolean staticInitAllowed = (ownStaticFields.isEmpty() || !ownFieldsCtorInit
                || ctorInitSupported)
                && (ownStaticFields.isEmpty() || mixinClinit == null
                || copyBlockReason(mixin.name, mixinClinit, shadowFields, shadowMethods,
                ownFields, ownStaticConstants, ownStaticFields, true, ownMethods,
                declaredMixinFields, new LinkedHashSet<String>()) == null);
        for (String key : keys.keySet()) {
            final MethodNode handler = allMethods.get(key);
            if (handler == null || (handler.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            final String reason = copyBlockReason(mixin.name, handler, shadowFields, shadowMethods,
                    ownFields, ownStaticConstants, ownStaticFields, staticInitAllowed,
                    ownMethods, declaredMixinFields, new LinkedHashSet<String>());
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
                                          final Map<String, FieldNode> ownStaticConstants,
                                          final Map<String, FieldNode> ownStaticFields,
                                          final boolean staticFieldsAllowed,
                                          final Map<String, MethodNode> ownMethods,
                                          final Set<String> declaredMixinFields,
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
                        if (own != null) {
                            if (!own.desc.equals(field.desc)) {
                                return "own field " + field.name + " descriptor mismatch in "
                                        + key;
                            }
                            if (containsSpongeType(field.desc)
                                    || containsMixinType(field.desc, mixinInternal)) {
                                return "own field " + field.name + " has unsupported descriptor "
                                        + field.desc;
                            }
                        } else {
                            final FieldNode constant = ownStaticConstants.get(field.name);
                            if (constant != null) {
                                if (!constant.desc.equals(field.desc)) {
                                    return "own static field " + field.name
                                            + " descriptor mismatch in " + key;
                                }
                                if (field.getOpcode() != Opcodes.GETSTATIC) {
                                    return "write to own static constant field " + field.name
                                            + " in " + key;
                                }
                                if (containsSpongeType(field.desc)
                                        || containsMixinType(field.desc, mixinInternal)) {
                                    return "own constant field " + field.name
                                            + " has unsupported descriptor " + field.desc;
                                }
                            } else if (ownStaticFields.containsKey(field.name)) {
                                if (!staticFieldsAllowed) {
                                    return "own static field " + field.name
                                            + " (mixin <clinit> not direct-copyable) in " + key;
                                }
                                final FieldNode staticField = ownStaticFields.get(field.name);
                                if (!staticField.desc.equals(field.desc)) {
                                    return "own static field " + field.name
                                            + " descriptor mismatch in " + key;
                                }
                                if (containsSpongeType(field.desc)
                                        || containsMixinInnerType(field.desc, mixinInternal)) {
                                    return "own static field " + field.name
                                            + " has unsupported descriptor " + field.desc;
                                }
                            } else if (declaredMixinFields.contains(field.name)) {
                                return "own static field " + field.name + " in " + key;
                            } else if (containsSpongeType(field.desc)
                                    || containsMixinInnerType(field.desc, mixinInternal)) {
                                return "inherited target field " + field.name
                                        + " has unsupported descriptor " + field.desc;
                            }
                            // 其余：混入 extends 目标父类时未加 @Shadow 直接引用的继承目标字段
                            // （如 field_6660、field_6201），prepare()/rewriteMethod 解析到目标
                            // 继承链后改写 owner；不在此处凭混入局部声明拒绝。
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
                    if (helper == null
                            || (helper.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        // 第 84 轮：未在混入类声明（继承自目标父类）或声明为 abstract 的
                        // “目标方法”调用；在 prepare() 时按目标类/接口解析并重定向，不在此
                        // 处凭混入类局部信息拒绝。
                        if (containsSpongeType(call.desc)
                                || containsMixinType(call.desc, mixinInternal)) {
                            return "inherited target call " + callee
                                    + " has unsupported descriptor";
                        }
                        // 第 85 轮：影子树实际保留原版父类链（如 class_1309 extends
                        // class_1297）；此处放行，prepare()/rewriteMethod 沿目标继承链解析。
                        continue;
                    }
                    if (containsSpongeType(call.desc)
                            || containsMixinInnerType(call.desc, mixinInternal)) {
                        return "helper call " + callee + " passes unsupported type in descriptor";
                    }
                    final String nested = copyBlockReason(mixinInternal, helper, shadowFields,
                            shadowMethods, ownFields, ownStaticConstants, ownStaticFields,
                            staticFieldsAllowed, ownMethods, declaredMixinFields, visiting);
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
                    if (containsSpongeType(call.desc)
                            && !externalCallWrappableCallback(call.desc)) {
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
                if (desc.startsWith(mixinInternal + "$")
                        || (desc.contains("L" + mixinInternal + "$"))) {
                    return "mixin inner type " + desc + " in " + key;
                }
                if (desc.equals(mixinInternal)) {
                    // 第 84 轮：从 clean mixin 类强转/检查自身类型可改写为目标类型。
                    continue;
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
                final InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                if (isSafeStringConcat(indy, mixinInternal)) {
                    continue;
                }
                final String lambdaReason = lambdaBlockReason(mixinInternal, indy, shadowFields,
                        shadowMethods, ownFields, ownStaticConstants, ownStaticFields,
                        staticFieldsAllowed, ownMethods, declaredMixinFields, visiting, key);
                if (lambdaReason == null) {
                    continue;
                }
                return lambdaReason;
            } else if (insn instanceof LdcInsnNode) {
                final Object cst = ((LdcInsnNode) insn).cst;
                if (cst instanceof Type) {
                    final Type type = (Type) cst;
                    final String internal = type.getSort() == Type.ARRAY
                            ? type.getDescriptor() : type.getInternalName();
                    if (internal.startsWith(mixinInternal + "$")
                            || internal.contains("L" + mixinInternal + "$")) {
                        return "mixin inner type constant " + internal + " in " + key;
                    }
                    if (internal.contains("L" + mixinInternal + ";")
                            && !internal.equals(mixinInternal)) {
                        return "mixin array/type descriptor constant " + internal + " in " + key;
                    }
                    // internal.equals(mixinInternal)：第 86 轮支持 class literal（如
                    // LoggerFactory.getLogger(MappedRegistryMixin.class)）在 rewrite 改目标类。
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

    private static boolean containsMixinInnerType(final String desc, final String mixinInternal) {
        return desc != null && desc.contains("L" + mixinInternal + "$");
    }

    /** 把描述符中的 Sponge callback 类型替换为自研类型，并把本混入类型替换为目标类型。 */
    private static String rewriteMixinDescriptor(final String desc, final String mixinInternal,
                                                 final String targetInternal) {
        if (desc == null) {
            return null;
        }
        String out = rewriteSpongeDescriptor(desc);
        if (out.contains("L" + mixinInternal + ";")) {
            out = out.replace("L" + mixinInternal + ";", "L" + targetInternal + ";");
        }
        return out;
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

    private static void injectStaticInitCall(final ClassNode target, final String initName) {
        MethodNode clinit = findDeclaredMethod(target, "<clinit>", "()V");
        if (clinit == null) {
            clinit = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            clinit.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, target.name,
                    initName, "()V", false));
            clinit.instructions.add(new InsnNode(Opcodes.RETURN));
            target.methods.add(clinit);
            return;
        }
        int returns = 0;
        for (AbstractInsnNode insn = clinit.instructions.getFirst(); insn != null;
             insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                clinit.instructions.insertBefore(insn, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        target.name, initName, "()V", false));
                returns++;
            }
        }
        if (returns == 0) {
            clinit.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, target.name,
                    initName, "()V", false));
        }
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
                                     final Map<String, String> ownFieldAliases,
                                     final ClassLoader typeResolver) {
        final Map<String, Copy> out = new LinkedHashMap<String, Copy>();
        if (mixinBytes == null || mixinBytes.length == 0 || wantedKeys == null
                || wantedKeys.isEmpty()) {
            return out;
        }
        final boolean interfaceTarget = (target.access & Opcodes.ACC_INTERFACE) != 0;
        final ClassNode mixin;
        try {
            mixin = parse(mixinBytes, 0);
        } catch (RuntimeException e) {
            return out;
        }
        final Set<String> shadowFields = shadowFieldNames(info);
        final Set<String> shadowMethods = shadowMethodKeys(info);
        // 自有实例字段合并的构造器边界：有真实无参构造器时完整允许；abstract/interface 且
        // 没有无参构造器时只允许非 final 字段（默认值语义，如 Fabric transfer 的
        // AbstractFurnaceBlockEntityMixin 的 boolean/计数缓存）；final 字段通常依赖混入构造器
        // 参数（如 MixinNoCtorThis 的 seed），拒绝合并；具体类无无参构造器时整类拒绝。
        final Map<String, FieldNode> ownFields = ownInstanceFields(mixin, shadowFields);
        if (!hasMethod(mixin, "<init>", "()V")) {
            if ((mixin.access & Opcodes.ACC_ABSTRACT) != 0) {
                ownFields.entrySet().removeIf(e -> (e.getValue().access & Opcodes.ACC_FINAL) != 0);
            } else {
                ownFields.clear();
            }
        }
        // 第 97 轮：自有实例字段若在混入构造器里被写入（如 MappedRegistry aliases/事件字段、
        // ChunkHolder fabric_currentEventLevelType），直接复制 handler 无法复制该构造器初始化，
        // 继续禁止连静态 <clinit> 一起合并；若构造器不写任何自有实例字段（字段仅惰性赋值/
        // 默认值，如 CarvedPumpkinBlockMixin 的 pattern 缓存），则允许 <clinit> 静态字段 +
        // handler + 惰性字段一起复制。
        final boolean ownFieldsCtorInit = ownFieldsInitializedInCtor(mixin, ownFields);
        // 第 99 轮：若混入构造器对自有字段的初始化可安全抽取（仅 ALOAD0/NEW/DUP/外部
        // <init>/外部 GETSTATIC/常量/自有字段 PUTFIELD），prepare 会把初始化合并进目标
        // 构造器；此时允许连静态 <clinit> 一起直接复制（MappedRegistry / ChunkHolder）。
        final boolean ctorInitSupported = !ownFieldsCtorInit
                || extractCtorOwnFieldInit(mixin, ownFields) != null;
        final Map<String, FieldNode> ownStaticConstants = ownStaticConstantFields(mixin,
                shadowFields);
        final Map<String, FieldNode> ownStaticFields = ownStaticFields(mixin, shadowFields,
                ownStaticConstants);
        if (interfaceTarget && (!ownFields.isEmpty() || !ownStaticFields.isEmpty()
                || !ownStaticConstants.isEmpty())) {
            // 接口字段必须 public static final；带任何自有字段的混入不在接口目标上直接复制。
            return out;
        }
        final Set<String> declaredMixinFields = new LinkedHashSet<String>();
        for (FieldNode declaredField : mixin.fields) {
            declaredMixinFields.add(declaredField.name);
        }
        final Map<String, String> aliases = ownFieldAliases == null
                ? java.util.Collections.<String, String>emptyMap() : ownFieldAliases;
        final Map<String, String> mappedOwnFields = new LinkedHashMap<String, String>();
        final Map<String, String> mappedStaticConstants = new LinkedHashMap<String, String>();
        final Map<String, String> mappedStaticFields = new LinkedHashMap<String, String>();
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
        final MethodNode mixinClinit = findDeclaredMethod(mixin, "<clinit>", "()V");
        // 第 86/88 轮安全边界：
        // 1) 混入没有自有实例字段——自有实例字段的构造器初始化不会被复制（如
        //    MappedRegistryMixin 的 fabric 事件/缓存字段），静态字段放行后这些 handler
        //    被启用会在真实运行时读 null 字段；
        // 2) 第 88 轮起不再一律拒绝“继承模组父混入”的静态字段：父混入现在可正常应用
        //    （如 CCA MixinScoreboard -> class_269 织入 components/getComponentContainer），
        //    子目标通过父目标变换后字节的继承链解析父混入字段/方法（MixinServerScoreboard
        //    -> class_2995 extends class_269）。父混入自身未应用/无法解析时，prepare 仍按
        //    handler 记 direct dispatch unavailable，不会崩溃。
        final boolean staticInitAllowed = (ownStaticFields.isEmpty() || !ownFieldsCtorInit
                || ctorInitSupported)
                && (ownStaticFields.isEmpty() || mixinClinit == null
                || copyBlockReason(mixin.name, mixinClinit, shadowFields, shadowMethods,
                ownFields, ownStaticConstants, ownStaticFields, true, ownMethods,
                declaredMixinFields, new LinkedHashSet<String>()) == null);
        // 同一混入的多个 handler 可能调用同一个 helper，多个混入也可能各自带同名 helper；
        // 目标类里每个 helper 只复制一次，且所有新方法名在当前目标类全局唯一。
        final Map<String, String> preparedHelpers = new LinkedHashMap<String, String>();
        final Set<String> usedNames = new LinkedHashSet<String>();
        for (MethodNode existing : target.methods) {
            usedNames.add(existing.name);
        }
        // 第 99 轮：混入构造器对自有实例字段的初始化（如 MappedRegistry aliases=new HashMap、
        // ChunkHolder fabric_currentEventLevelType=field_19334）合并进目标类全部构造器：
        // 先映射/声明自有字段，再把抽取的初始化序列作为 synthetic 实例方法 ctorInit 并在
        // 每个目标构造器 super() 调用之后调用之。初始化必须在 handler 注入前生效。
        if (ownFieldsCtorInit && ctorInitSupported) {
            final java.util.List<CtorInitOp> ctorInitOps =
                    extractCtorOwnFieldInit(mixin, ownFields);
            if (ctorInitOps != null && !ctorInitOps.isEmpty()) {
                for (FieldNode own : ownFields.values()) {
                    if (mappedOwnFields.containsKey(own.name)) {
                        continue;
                    }
                    final String alias = aliases.get(own.name);
                    String mapped = alias != null && hasField(target, alias, own.desc)
                            ? alias : null;
                    if (mapped == null) {
                        final String base = "mcchajian$direct$f$"
                                + Integer.toHexString((own.name + ":" + own.desc).hashCode());
                        mapped = base;
                        int n = 2;
                        while (usedFieldNames.contains(mapped)) {
                            mapped = base + "$" + (n++);
                        }
                        usedFieldNames.add(mapped);
                        target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE
                                | Opcodes.ACC_SYNTHETIC, mapped, own.desc, null, null));
                    }
                    mappedOwnFields.put(own.name, mapped);
                }
                emitCtorOwnFieldInit(target, mixin.name, ctorInitOps, ownFields,
                        mappedOwnFields);
            }
        }
        // 第 86 轮：把混入 <clinit> 的静态字段初始化复制进目标类。先声明目标静态字段并登记映射，
        // 再复制 <clinit> 可达 helper/lambda，同步重写 <clinit> 为合成静态方法，并在目标
        // <clinit> 的每个 RETURN 前调用它（无 <clinit> 时创建）。
        if (staticInitAllowed && (!ownStaticFields.isEmpty() || mixinClinit != null)) {
            try {
                for (FieldNode staticField : ownStaticFields.values()) {
                    // 第 99 轮：接口织入已复制过同名同描述符的静态字段（如
                    // MappedRegistryMixin FABRIC_LOGGER，供 addAlias/remap 等非 handler 方法
                    // 直接读取）时复用原字段：clinit 复制写入同一字段，避免出现“映射副本已
                    // 初始化、原字段仍为 null”的双份状态。
                    FieldNode reusable = null;
                    for (FieldNode existing : target.fields) {
                        if (existing.name.equals(staticField.name)
                                && existing.desc.equals(staticField.desc)) {
                            reusable = existing;
                            break;
                        }
                    }
                    if (reusable != null) {
                        // 接口织入复制过来的静态字段可能仍是 final；静态初始化由目标类内的
                        // synthetic <clinit> helper 方法写入（JVM 只允许 <clinit> 本身写
                        // final static），必须去掉 ACC_FINAL 才能复用同一字段。
                        reusable.access &= ~Opcodes.ACC_FINAL;
                        mappedStaticFields.put(staticField.name, staticField.name);
                        continue;
                    }
                    final String base = "mcchajian$direct$s$"
                            + Integer.toHexString((staticField.name + ":" + staticField.desc)
                            .hashCode());
                    String mapped = base;
                    int n = 2;
                    while (usedFieldNames.contains(mapped)) {
                        mapped = base + "$" + (n++);
                    }
                    usedFieldNames.add(mapped);
                    target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
                            | Opcodes.ACC_SYNTHETIC, mapped, staticField.desc, null, null));
                    mappedStaticFields.put(staticField.name, mapped);
                }
                if (mixinClinit != null) {
                    final Map<String, MethodNode> clinitHelpers =
                            new LinkedHashMap<String, MethodNode>();
                    collectHelpers(mixin.name, mixinClinit, shadowMethods, ownMethods,
                            clinitHelpers, new LinkedHashSet<String>());
                    final Map<String, String> clinitHelperNames =
                            new LinkedHashMap<String, String>();
                    for (String helperKey : clinitHelpers.keySet()) {
                        String name = preparedHelpers.get(helperKey);
                        if (name == null) {
                            name = uniqueMethodName("mcchajian$direct$h$"
                                    + Integer.toHexString(helperKey.hashCode()), usedNames);
                        }
                        clinitHelperNames.put(helperKey, name);
                    }
                    for (Map.Entry<String, MethodNode> entry : clinitHelpers.entrySet()) {
                        final String helperKey = entry.getKey();
                        if (preparedHelpers.containsKey(helperKey)) {
                            continue;
                        }
                        final MethodNode helper = entry.getValue();
                        final String helperName = clinitHelperNames.get(helperKey);
                        rewriteMethod(mixin.name, target.name, helper, helperName,
                                shadowFields, shadowMethods, clinitHelperNames, ownFields,
                                ownStaticConstants, ownStaticFields, aliases, mappedOwnFields,
                                mappedStaticConstants, mappedStaticFields, usedFieldNames,
                                target, mixin, typeResolver, ownMethods, info, mixinFqn);
                        target.methods.add(helper);
                        preparedHelpers.put(helperKey, helperName);
                    }
                    final String clinitName = uniqueMethodName("mcchajian$direct$clinit$"
                            + Integer.toHexString("clinit".hashCode()), usedNames);
                    rewriteMethod(mixin.name, target.name, mixinClinit, clinitName,
                            shadowFields, shadowMethods, clinitHelperNames, ownFields,
                            ownStaticConstants, ownStaticFields, aliases, mappedOwnFields,
                            mappedStaticConstants, mappedStaticFields, usedFieldNames,
                            target, mixin, typeResolver, ownMethods, info, mixinFqn);
                    mixinClinit.access = Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
                            | Opcodes.ACC_SYNTHETIC;
                    target.methods.add(mixinClinit);
                    injectStaticInitCall(target, clinitName);
                }
            } catch (RuntimeException e) {
                // 静态初始化复制失败时放弃本混入全部 direct handler，避免留下未初始化静态状态。
                out.clear();
                return out;
            }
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
                            shadowFields, shadowMethods, helperNames, ownFields,
                            ownStaticConstants, ownStaticFields, aliases, mappedOwnFields,
                            mappedStaticConstants, mappedStaticFields, usedFieldNames, target,
                            mixin, typeResolver, ownMethods, info, mixinFqn);
                    target.methods.add(helper);
                    preparedHelpers.put(helperKey, helperName);
                }
                final String handlerName = uniqueMethodName(
                        "mcchajian$direct$" + Integer.toHexString(key.hashCode()), usedNames);
                rewriteMethod(mixin.name, target.name, handler, handlerName, shadowFields,
                        shadowMethods, helperNames, ownFields, ownStaticConstants,
                        ownStaticFields, aliases, mappedOwnFields, mappedStaticConstants,
                        mappedStaticFields, usedFieldNames, target, mixin, typeResolver,
                        ownMethods, info, mixinFqn);
                target.methods.add(handler);
                out.put(key, new Copy(target.name, handlerName,
                        rewriteSpongeDescriptor(wantedEntry.getValue()), interfaceTarget));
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
            String callee = null;
            if (insn instanceof MethodInsnNode) {
                final MethodInsnNode call = (MethodInsnNode) insn;
                if (!call.owner.equals(mixinInternal)) {
                    continue;
                }
                callee = call.name + call.desc;
            } else if (insn instanceof InvokeDynamicInsnNode) {
                final Handle impl = lambdaImplHandle((InvokeDynamicInsnNode) insn);
                if (impl == null || !impl.getOwner().equals(mixinInternal)) {
                    continue;
                }
                callee = impl.getName() + impl.getDesc();
            } else {
                continue;
            }
            if (shadowMethods.contains(callee)) {
                continue;
            }
            final MethodNode helper = ownMethods.get(callee);
            if (helper == null
                    || (helper.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                // 声明为 abstract 的混入方法代表目标方法（如 Fabric attachment 的
                // method_73183）；不是需复制的 helper，交给 rewriteMethod 重定向到目标。
                continue;
            }
            if (out.containsKey(callee)) {
                continue;
            }
            out.put(callee, helper);
            collectHelpers(mixinInternal, helper, shadowMethods, ownMethods, out, visiting);
        }
    }

    /** 编译期常量（ConstantValue）自有静态字段：可直接以字段/常量形式合并进目标。 */
    private static Map<String, FieldNode> ownStaticConstantFields(final ClassNode mixin,
                                                                    final Set<String> shadowFields) {
        final Map<String, FieldNode> out = new LinkedHashMap<String, FieldNode>();
        for (FieldNode field : mixin.fields) {
            if ((field.access & Opcodes.ACC_STATIC) == 0 || shadowFields.contains(field.name)
                    || field.value == null) {
                continue;
            }
            final String desc = field.desc;
            final boolean safe = "I".equals(desc) || "J".equals(desc) || "F".equals(desc)
                    || "D".equals(desc) || "S".equals(desc) || "B".equals(desc)
                    || "C".equals(desc) || "Z".equals(desc)
                    || "Ljava/lang/String;".equals(desc);
            if (safe) {
                out.put(field.name, field);
            }
        }
        return out;
    }

    private static boolean isSafeStringConcat(final InvokeDynamicInsnNode indy,
                                              final String mixinInternal) {
        if (indy.bsm == null
                || !"java/lang/invoke/StringConcatFactory".equals(indy.bsm.getOwner())) {
            return false;
        }
        if (!"makeConcat".equals(indy.bsm.getName())
                && !"makeConcatWithConstants".equals(indy.bsm.getName())) {
            return false;
        }
        if (containsSpongeType(indy.desc) || containsMixinType(indy.desc, mixinInternal)) {
            return false;
        }
        if (indy.bsmArgs != null) {
            for (Object arg : indy.bsmArgs) {
                if (arg instanceof String || arg instanceof Number || arg == null) {
                    continue;
                }
                return false;
            }
        }
        return true;
    }

    private static boolean isLambdaMetafactory(final InvokeDynamicInsnNode indy) {
        return indy.bsm != null
                && "java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner())
                && "metafactory".equals(indy.bsm.getName())
                && indy.bsmArgs != null && indy.bsmArgs.length >= 3
                && indy.bsmArgs[1] instanceof Handle;
    }

    private static boolean isSafeMethodType(final Object value, final String mixinInternal) {
        if (!(value instanceof Type)) {
            return false;
        }
        final Type type = (Type) value;
        final String desc = type.getDescriptor();
        return desc != null && !containsSpongeType(desc)
                && !containsMixinInnerType(desc, mixinInternal);
    }

    /**
     * 第 84 轮：解析 LambdaMetafactory invokedynamic 是否可复制；返回 null 表示可复制。
     * implMethod 指向本混入 helper 时递归检查 helper 字节码；指向外部类/目标时仅做类型安全检查；
     * altMetafactory、构造器引用、inner class 引用仍拒绝（rewriteMethod 会重定向 handle）。
     */
    private static String lambdaBlockReason(final String mixinInternal,
                                            final InvokeDynamicInsnNode indy,
                                            final Set<String> shadowFields,
                                            final Set<String> shadowMethods,
                                            final Map<String, FieldNode> ownFields,
                                            final Map<String, FieldNode> ownStaticConstants,
                                            final Map<String, FieldNode> ownStaticFields,
                                            final boolean staticFieldsAllowed,
                                            final Map<String, MethodNode> ownMethods,
                                            final Set<String> declaredMixinFields,
                                            final Set<String> visiting,
                                            final String key) {
        if (!isLambdaMetafactory(indy)) {
            return "invokedynamic "
                    + (indy.bsm == null ? "?" : indy.bsm.getOwner() + "." + indy.bsm.getName())
                    + " in " + key;
        }
        if (!isSafeMethodType(indy.bsmArgs[0], mixinInternal)
                || !isSafeMethodType(indy.bsmArgs[2], mixinInternal)
                || containsSpongeType(indy.desc)
                || containsMixinInnerType(indy.desc, mixinInternal)) {
            return "LambdaMetafactory with unsupported method type in " + key;
        }
        final Handle impl = (Handle) indy.bsmArgs[1];
        if (impl.getOwner().equals(mixinInternal)) {
            final String callee = impl.getName() + impl.getDesc();
            if ("<init>".equals(impl.getName())) {
                return "LambdaMetafactory constructs mixin class in " + key;
            }
            if (containsSpongeType(impl.getDesc())
                    || containsMixinInnerType(impl.getDesc(), mixinInternal)) {
                return "LambdaMetafactory mixin impl descriptor unsupported " + callee;
            }
            if (shadowMethods.contains(callee)) {
                return null;
            }
            final MethodNode helper = ownMethods.get(callee);
            if (helper == null
                    || (helper.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                return null;
            }
            final String nested = copyBlockReason(mixinInternal, helper, shadowFields,
                    shadowMethods, ownFields, ownStaticConstants, ownStaticFields,
                    staticFieldsAllowed, ownMethods, declaredMixinFields, visiting);
            if (nested != null) {
                return "LambdaMetafactory helper " + callee + ": " + nested;
            }
            return null;
        }
        if (impl.getOwner().startsWith(mixinInternal + "$")) {
            return "LambdaMetafactory inner-class impl " + impl.getOwner() + " in " + key;
        }
        if (containsSpongeType(impl.getDesc())
                || containsMixinType(impl.getDesc(), mixinInternal)) {
            return "LambdaMetafactory external impl uses mixin/Sponge type in " + key;
        }
        return null;
    }

    private static Handle lambdaImplHandle(final InvokeDynamicInsnNode indy) {
        return isLambdaMetafactory(indy) ? (Handle) indy.bsmArgs[1] : null;
    }

    private static boolean hasMethod(final ClassNode target, final String name,
                                     final String desc) {
        for (MethodNode method : target.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 第 85 轮：按影子树真实父类链读取原始字节码（不触发类加载/初始化/混入转换）。
     * 影子生成器保留了原版继承（如 class_1309 extends class_1297、class_1588 extends
     * class_1314 extends class_1308）；readShadowBytes 直接读源文件，避免在 transform 内
     * 递归 loadClass 造成重入。
     */
    private static ClassNode readHierarchyNode(final String internalName,
                                               final ClassLoader resolver) {
        if (internalName == null || resolver == null
                || "java/lang/Object".equals(internalName)
                || "gen_nms/shadow/ShadowBase".equals(internalName)) {
            return null;
        }
        byte[] bytes = null;
        try {
            if (resolver instanceof ShadowClassLoader) {
                final ShadowClassLoader shadow = (ShadowClassLoader) resolver;
                // 第 87 轮：父目标类若已先加载并完成混入/接口织入，优先读其变换后字节，
                // 使子类 handler 能解析父类由其它混入新增的方法（如 CCA MixinChunk 在
                // class_2791 上织入的 getComponentContainer()）。
                final byte[] transformed = shadow.transformedBytes(internalName);
                bytes = transformed != null ? transformed
                        : shadow.readShadowBytes(internalName);
            } else {
                try (java.io.InputStream in = resolver.getResourceAsStream(
                        internalName + ".class")) {
                    if (in != null) {
                        bytes = in.readAllBytes();
                    }
                }
            }
        } catch (RuntimeException | java.io.IOException e) {
            return null;
        }
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        final ClassNode node = new ClassNode();
        try {
            new ClassReader(bytes).accept(node,
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return null;
        }
        return node;
    }

    private static boolean hasMethodInHierarchy(final ClassNode target, final String name,
                                                final String desc, final ClassLoader resolver) {
        ClassNode current = target;
        final Set<String> seen = new HashSet<String>();
        while (current != null && seen.add(current.name)) {
            for (MethodNode method : current.methods) {
                if (method.name.equals(name) && method.desc.equals(desc)) {
                    return true;
                }
            }
            final String superName = current.superName;
            if (superName == null || "java/lang/Object".equals(superName)
                    || "gen_nms/shadow/ShadowBase".equals(superName)) {
                return false;
            }
            current = readHierarchyNode(superName, resolver);
        }
        return false;
    }

    private static boolean findFieldInHierarchy(final ClassNode target, final String name,
                                                final String desc, final ClassLoader resolver) {
        ClassNode current = target;
        final Set<String> seen = new HashSet<String>();
        while (current != null && seen.add(current.name)) {
            for (FieldNode field : current.fields) {
                if (field.name.equals(name) && field.desc.equals(desc)) {
                    return true;
                }
            }
            final String superName = current.superName;
            if (superName == null || "java/lang/Object".equals(superName)
                    || "gen_nms/shadow/ShadowBase".equals(superName)) {
                return false;
            }
            current = readHierarchyNode(superName, resolver);
        }
        return false;
    }

    private static void collectInterfaceRoots(final ClassNode start, final ClassLoader resolver,
                                              final Set<String> out) {
        ClassNode current = start;
        final Set<String> seen = new HashSet<String>();
        while (current != null && seen.add(current.name)) {
            out.addAll(current.interfaces);
            final String superName = current.superName;
            if (superName == null || "java/lang/Object".equals(superName)
                    || "gen_nms/shadow/ShadowBase".equals(superName)) {
                break;
            }
            current = readHierarchyNode(superName, resolver);
        }
    }

    /**
     * 第 84/85 轮：解析未在混入类声明的方法调用——目标类/父类方法或接口 default 方法。
     * 返回 default 方法所在接口 internal name；目标/父类方法由调用方用 hasMethodInHierarchy
     * 判断。接口根集合沿混入与目标继承链收集（class_1309 的接口来自 class_1297 等）。
     */
    /**
     * 第 96 轮：外部调用描述符是否只在**最后一个参数**使用 Sponge CallbackInfo/CIR。
     * 这类调用可在调用点前把自研回调包装成 Sponge 类型实参；其它 Sponge 类型仍拒绝。
     */
    private static boolean externalCallWrappableCallback(final String desc) {
        if (desc == null || !containsSpongeType(desc)) {
            return false;
        }
        if (desc.contains("[L" + SPONGE_CI) || desc.contains("[L" + SPONGE_CIR)) {
            return false;
        }
        final Type[] args = Type.getArgumentTypes(desc);
        if (args.length == 0) {
            return false;
        }
        final String last = args[args.length - 1].getDescriptor();
        final boolean lastIsCi = ("L" + SPONGE_CI + ";").equals(last);
        final boolean lastIsCir = ("L" + SPONGE_CIR + ";").equals(last);
        if (!lastIsCi && !lastIsCir) {
            return false;
        }
        final String rest = desc.replace("L" + SPONGE_CI + ";", "")
                .replace("L" + SPONGE_CIR + ";", "");
        return !containsSpongeType(rest);
    }

    private static void wrapExternalSpongeCallback(final MethodInsnNode call, final MethodNode method,
                                                   final String mixinFqn) {
        final Type[] extArgs = Type.getArgumentTypes(call.desc);
        final String expected = extArgs[extArgs.length - 1].getDescriptor();
        final boolean cir = ("L" + SPONGE_CIR + ";").equals(expected);
        if (!cir && !("L" + SPONGE_CI + ";").equals(expected)) {
            throw new MixinException("direct-dispatch internal wrapper error for " + call.owner
                    + "." + call.name + " in " + mixinFqn);
        }
        final Type[] params = Type.getArgumentTypes(method.desc);
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        int callbackSlot = -1;
        for (int i = 0; i < params.length; i++) {
            final String d = params[i].getDescriptor();
            if (i == params.length - 1
                    && (("L" + OUR_CI + ";").equals(d) || ("L" + OUR_CIR + ";").equals(d))) {
                callbackSlot = slot;
            }
            slot += params[i].getSize();
        }
        if (callbackSlot < 0) {
            throw new MixinException("direct-dispatch Sponge callback wrapper requires handler "
                    + "callback as last parameter: " + call.owner + "." + call.name + " in "
                    + mixinFqn);
        }
        AbstractInsnNode prev = call.getPrevious();
        while (prev != null && prev.getOpcode() < 0) {
            prev = prev.getPrevious();
        }
        if (!(prev instanceof VarInsnNode) || prev.getOpcode() != Opcodes.ALOAD
                || ((VarInsnNode) prev).var != callbackSlot) {
            throw new MixinException("direct-dispatch Sponge callback wrapper needs ALOAD of "
                    + "callback local " + callbackSlot + " immediately before " + call.owner + "."
                    + call.name + " in " + mixinFqn);
        }
        final String wrapper = cir ? SPONGE_CIR : SPONGE_CI;
        final org.objectweb.asm.tree.InsnList wrap = new org.objectweb.asm.tree.InsnList();
        wrap.add(new TypeInsnNode(Opcodes.NEW, wrapper));
        wrap.add(new InsnNode(Opcodes.DUP));
        wrap.add(new VarInsnNode(Opcodes.ALOAD, callbackSlot));
        wrap.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, wrapper, "<init>",
                "(L" + OUR_CI + ";)V", false));
        method.instructions.insertBefore(prev, wrap);
        method.instructions.remove(prev);
    }

    /** 第 95 轮：调用是否为当前混入声明的 @Accessor/@Invoker 生成方法。 */
    private static boolean isOwnAccessor(final MixinInfo info, final String name,
                                         final String desc) {
        if (info.accessors() == null) {
            return false;
        }
        for (MixinInfo.AccessorSpec accessor : info.accessors()) {
            if (accessor.methodName().equals(name) && accessor.methodDesc().equals(desc)) {
                return true;
            }
        }
        return false;
    }

    private static String findInterfaceDefaultMethod(final ClassNode mixin, final ClassNode target,
                                                     final String name, final String desc,
                                                     final ClassLoader resolver) {
        return findInterfaceMethod(mixin, target, name, desc, resolver, false);
    }

    /**
     * 第 94 轮：在混入/目标实现的接口中查找方法声明；{@code allowAbstract} 时也接受抽象接口
     * 方法（如 NetworkHandlerExtensions.getAddon，由子类目标混入实现：ServerCommon handler
     * 复制进 class_8609 后以 invokeinterface 调用，具体实例的子类覆盖实现负责落点）。
     */
    private static String findInterfaceMethod(final ClassNode mixin, final ClassNode target,
                                              final String name, final String desc,
                                              final ClassLoader resolver,
                                              final boolean allowAbstract) {
        final Set<String> roots = new LinkedHashSet<String>();
        collectInterfaceRoots(mixin, resolver, roots);
        collectInterfaceRoots(target, resolver, roots);
        for (String iface : roots) {
            final String found = findMethodInInterface(iface, name, desc, resolver,
                    new LinkedHashSet<String>(), allowAbstract);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static String findMethodInInterface(final String iface, final String name,
                                                final String desc, final ClassLoader resolver,
                                                final Set<String> visiting,
                                                final boolean allowAbstract) {
        if (iface == null || !visiting.add(iface)) {
            return null;
        }
        final byte[] bytes = InterfaceMixinWeaver.readInterfaceBytes(iface, resolver);
        if (bytes == null) {
            return null;
        }
        final ClassNode node = new ClassNode();
        try {
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return null;
        }
        for (MethodNode method : node.methods) {
            if (!method.name.equals(name) || !method.desc.equals(desc)) {
                continue;
            }
            if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) != 0) {
                continue;
            }
            if ((method.access & Opcodes.ACC_ABSTRACT) != 0 && !allowAbstract) {
                continue;
            }
            return iface;
        }
        for (String parent : node.interfaces) {
            final String found = findMethodInInterface(parent, name, desc, resolver, visiting,
                    allowAbstract);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** 第 86 轮：混入类声明的非 {@code @Shadow}、非编译期常量静态字段（需合并声明与 <clinit>）。 */
    private static Map<String, FieldNode> ownStaticFields(final ClassNode mixin,
                                                          final Set<String> shadowFields,
                                                          final Map<String, FieldNode> constants) {
        final Map<String, FieldNode> out = new LinkedHashMap<String, FieldNode>();
        for (FieldNode field : mixin.fields) {
            if ((field.access & Opcodes.ACC_STATIC) == 0 || shadowFields.contains(field.name)
                    || constants.containsKey(field.name)) {
                continue;
            }
            out.put(field.name, field);
        }
        return out;
    }

    private static MethodNode findDeclaredMethod(final ClassNode owner, final String name,
                                                 final String desc) {
        for (MethodNode method : owner.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    /** 第 99 轮：可合并的混入构造器自有字段初始化单条指令。 */
    private static final class CtorInitOp {
        final int kind; // 0=aload0 1=new 2=dup 3=invokespecial 4=getstatic 5=putfield 6=ldc
        final String owner;
        final String name;
        final String desc;
        final Object cst;

        CtorInitOp(int kind, String owner, String name, String desc, Object cst) {
            this.kind = kind;
            this.owner = owner;
            this.name = name;
            this.desc = desc;
            this.cst = cst;
        }
    }

    /**
     * 第 99 轮：从混入构造器抽取“自有实例字段初始化”指令序列。仅接受安全子集：
     * ALOAD 0 / NEW(非混入) / DUP / 外部 &lt;init&gt; 的 INVOKESPECIAL / 外部 GETSTATIC /
     * LDC 常量 / 混入自有字段 PUTFIELD（或寄存器常量 ICONST 等）。任一构造器在写入自有字段
     * 之外出现其它指令则返回 null（不支持合并，保持旧门控）。无自有字段写入返回空列表。
     */
    private static java.util.List<CtorInitOp> extractCtorOwnFieldInit(
            final ClassNode mixin, final Map<String, FieldNode> ownFields) {
        final java.util.List<CtorInitOp> ops = new java.util.ArrayList<CtorInitOp>();
        boolean anyWrite = false;
        for (MethodNode ctor : mixin.methods) {
            if (!"<init>".equals(ctor.name)) {
                continue;
            }
            boolean writesOwn = false;
            for (AbstractInsnNode insn = ctor.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                if (insn instanceof FieldInsnNode) {
                    final FieldInsnNode f = (FieldInsnNode) insn;
                    if (f.getOpcode() == Opcodes.PUTFIELD && f.owner.equals(mixin.name)
                            && ownFields.containsKey(f.name)) {
                        writesOwn = true;
                    }
                }
            }
            if (!writesOwn) {
                continue;
            }
            anyWrite = true;
            AbstractInsnNode first = ctor.instructions.getFirst();
            MethodInsnNode superCall = null;
            for (AbstractInsnNode insn = first; insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode) {
                    final MethodInsnNode call = (MethodInsnNode) insn;
                    if (call.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(call.name)
                            && !call.owner.equals(mixin.name)) {
                        superCall = call;
                        break;
                    }
                }
            }
            if (superCall == null) {
                return null;
            }
            boolean sawReturn = false;
            for (AbstractInsnNode insn = superCall.getNext(); insn != null;
                 insn = insn.getNext()) {
                if (insn.getOpcode() < 0) {
                    continue;
                }
                if (sawReturn) {
                    return null;
                }
                if (insn instanceof VarInsnNode) {
                    final VarInsnNode v = (VarInsnNode) insn;
                    if (v.getOpcode() == Opcodes.ALOAD && v.var == 0) {
                        ops.add(new CtorInitOp(0, null, null, null, null));
                        continue;
                    }
                    return null;
                }
                if (insn.getOpcode() == Opcodes.RETURN) {
                    sawReturn = true;
                    continue;
                }
                if (insn.getOpcode() == Opcodes.DUP) {
                    ops.add(new CtorInitOp(2, null, null, null, null));
                    continue;
                }
                if (insn instanceof TypeInsnNode) {
                    final TypeInsnNode t = (TypeInsnNode) insn;
                    if (t.getOpcode() == Opcodes.NEW && !t.desc.equals(mixin.name)
                            && !t.desc.startsWith(mixin.name + "$")) {
                        ops.add(new CtorInitOp(1, t.desc, null, null, null));
                        continue;
                    }
                    return null;
                }
                if (insn instanceof MethodInsnNode) {
                    final MethodInsnNode call = (MethodInsnNode) insn;
                    if (call.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(call.name)
                            && !call.owner.equals(mixin.name)) {
                        ops.add(new CtorInitOp(3, call.owner, call.name, call.desc, null));
                        continue;
                    }
                    return null;
                }
                if (insn instanceof FieldInsnNode) {
                    final FieldInsnNode f = (FieldInsnNode) insn;
                    if (f.getOpcode() == Opcodes.PUTFIELD && f.owner.equals(mixin.name)
                            && ownFields.containsKey(f.name)) {
                        ops.add(new CtorInitOp(5, f.owner, f.name, f.desc, null));
                        continue;
                    }
                    if (f.getOpcode() == Opcodes.GETSTATIC && !f.owner.equals(mixin.name)) {
                        ops.add(new CtorInitOp(4, f.owner, f.name, f.desc, null));
                        continue;
                    }
                    return null;
                }
                if (insn instanceof LdcInsnNode) {
                    ops.add(new CtorInitOp(6, null, null, null, ((LdcInsnNode) insn).cst));
                    continue;
                }
                // 整数常量（putfield 到 int/boolean 自有字段等）走默认拒绝，保守处理。
                return null;
            }
            if (!sawReturn) {
                return null;
            }
        }
        return anyWrite ? ops : java.util.Collections.<CtorInitOp>emptyList();
    }

    /** 第 99 轮：把抽取的自有字段构造器初始化写入目标类并注入到每个目标构造器 super() 后。 */
    private static void emitCtorOwnFieldInit(final ClassNode target, final String mixinInternal,
                                             final java.util.List<CtorInitOp> ops,
                                             final Map<String, FieldNode> ownFields,
                                             final Map<String, String> mappedOwnFields) {
        final String methodName = "mcchajian$direct$ctor$init";
        for (MethodNode existing : target.methods) {
            if (existing.name.equals(methodName) && "()V".equals(existing.desc)) {
                break;
            }
        }
        boolean exists = false;
        for (MethodNode m : target.methods) {
            if (m.name.equals(methodName) && "()V".equals(m.desc)) {
                exists = true;
                break;
            }
        }
        if (!exists) {
            final MethodNode init = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC,
                    methodName, "()V", null, null);
            for (CtorInitOp op : ops) {
                switch (op.kind) {
                    case 0:
                        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                        break;
                    case 1:
                        init.instructions.add(new TypeInsnNode(Opcodes.NEW, op.owner));
                        break;
                    case 2:
                        init.instructions.add(new InsnNode(Opcodes.DUP));
                        break;
                    case 3:
                        init.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL,
                                op.owner, op.name, op.desc, false));
                        break;
                    case 4:
                        init.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC,
                                op.owner, op.name, op.desc));
                        break;
                    case 5:
                        final String mapped = mappedOwnFields.get(op.name);
                        init.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, target.name,
                                mapped == null ? op.name : mapped, op.desc));
                        break;
                    case 6:
                        init.instructions.add(new LdcInsnNode(op.cst));
                        break;
                    default:
                        break;
                }
            }
            init.instructions.add(new InsnNode(Opcodes.RETURN));
            init.maxStack = 4;
            init.maxLocals = 1;
            target.methods.add(init);
        }
        for (MethodNode ctor : target.methods) {
            if (!"<init>".equals(ctor.name)) {
                continue;
            }
            MethodInsnNode superCall = null;
            for (AbstractInsnNode insn = ctor.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode) {
                    final MethodInsnNode call = (MethodInsnNode) insn;
                    if (call.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(call.name)) {
                        superCall = call;
                        break;
                    }
                }
            }
            if (superCall == null || superCall.owner.equals(target.name)) {
                // this(...) 委托构造器会走到被委托构造器；不重复初始化。
                continue;
            }
            final org.objectweb.asm.tree.InsnList call = new org.objectweb.asm.tree.InsnList();
            call.add(new VarInsnNode(Opcodes.ALOAD, 0));
            call.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, target.name, methodName, "()V",
                    false));
            ctor.instructions.insert(superCall, call);
        }
    }

    /**
     * 第 97 轮：混入构造器是否写入任一自有实例字段。abstract 混入可带多参数构造器
     * （CarvedPumpkinBlockMixin(Properties)/ChunkHolderMixin(ChunkPos) 等），需扫描所有
     * `&lt;init&gt;` 的 PUTFIELD owner=mixin 且字段名在 ownFields 中。
     */
    private static boolean ownFieldsInitializedInCtor(final ClassNode mixin,
                                                      final Map<String, FieldNode> ownFields) {
        if (ownFields.isEmpty()) {
            return false;
        }
        for (MethodNode method : mixin.methods) {
            if (!"<init>".equals(method.name)) {
                continue;
            }
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                if (insn instanceof FieldInsnNode) {
                    final FieldInsnNode field = (FieldInsnNode) insn;
                    if (field.getOpcode() == Opcodes.PUTFIELD
                            && field.owner.equals(mixin.name)
                            && ownFields.containsKey(field.name)) {
                        return true;
                    }
                }
            }
        }
        return false;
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
                                      final Map<String, FieldNode> ownStaticConstants,
                                      final Map<String, FieldNode> ownStaticFields,
                                      final Map<String, String> ownFieldAliases,
                                      final Map<String, String> mappedOwnFields,
                                      final Map<String, String> mappedStaticConstants,
                                      final Map<String, String> mappedStaticFields,
                                      final Set<String> usedFieldNames,
                                      final ClassNode target,
                                      final ClassNode mixin,
                                      final ClassLoader typeResolver,
                                      final Map<String, MethodNode> ownMethods,
                                      final MixinInfo info, final String mixinFqn) {
        final boolean wasStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        method.name = newName;
        method.desc = rewriteMixinDescriptor(method.desc, mixinInternal, targetInternal);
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
                        if (own != null) {
                            if (!own.desc.equals(field.desc)) {
                                throw new MixinException("direct-dispatch own field descriptor "
                                        + "mismatch " + field.name + " in " + mixinFqn);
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
                        } else {
                            final FieldNode staticField = ownStaticFields.get(field.name);
                            if (staticField != null) {
                                if (!staticField.desc.equals(field.desc)) {
                                    throw new MixinException("direct-dispatch own static field "
                                            + "descriptor mismatch " + field.name + " in "
                                            + mixinFqn);
                                }
                                String mapped = mappedStaticFields.get(field.name);
                                if (mapped == null) {
                                    final String base = "mcchajian$direct$s$"
                                            + Integer.toHexString((field.name + ":" + field.desc)
                                            .hashCode());
                                    mapped = base;
                                    int n = 2;
                                    while (usedFieldNames.contains(mapped)) {
                                        mapped = base + "$" + (n++);
                                    }
                                    usedFieldNames.add(mapped);
                                    target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE
                                            | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                                            mapped, field.desc, null, null));
                                    mappedStaticFields.put(field.name, mapped);
                                }
                                field.owner = targetInternal;
                                field.name = mapped;
                                insn = next;
                                continue;
                            }
                            final FieldNode constant = ownStaticConstants.get(field.name);
                            if (constant != null) {
                                if (!constant.desc.equals(field.desc)
                                        || field.getOpcode() != Opcodes.GETSTATIC) {
                                    throw new MixinException("direct-dispatch reference to own "
                                            + "static/unknown field " + field.name + " in "
                                            + mixinFqn);
                                }
                                String mapped = mappedStaticConstants.get(field.name);
                                if (mapped == null) {
                                    final String base = "mcchajian$direct$c$"
                                            + Integer.toHexString((field.name + ":" + field.desc)
                                            .hashCode());
                                    mapped = base;
                                    int n = 2;
                                    while (usedFieldNames.contains(mapped)) {
                                        mapped = base + "$" + (n++);
                                    }
                                    usedFieldNames.add(mapped);
                                    target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE
                                            | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL
                                            | Opcodes.ACC_SYNTHETIC, mapped, field.desc, null,
                                            constant.value));
                                    mappedStaticConstants.put(field.name, mapped);
                                }
                                field.owner = targetInternal;
                                field.name = mapped;
                            } else {
                                boolean declaredHere = false;
                                for (FieldNode mixinField : mixin.fields) {
                                    if (mixinField.name.equals(field.name)) {
                                        declaredHere = true;
                                        break;
                                    }
                                }
                                if (declaredHere) {
                                    throw new MixinException("direct-dispatch reference to own "
                                            + "static/unknown field " + field.name + " in "
                                            + mixinFqn);
                                }
                                if (!findFieldInHierarchy(target, field.name, field.desc,
                                        typeResolver)) {
                                    throw new MixinException("direct-dispatch unresolved "
                                            + "inherited target field " + field.name + " "
                                            + field.desc + " in " + mixinFqn);
                                }
                                // 未加 @Shadow 的继承目标字段（混入 extends 目标类）：
                                // owner 改为目标类，JVM 字段解析沿目标父类链查找。
                                field.owner = targetInternal;
                            }
                        }
                    }
                }
            } else if (insn instanceof MethodInsnNode) {
                final MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals(mixinInternal)) {
                    final String callee = call.name + call.desc;
                    if (shadowMethods.contains(callee)) {
                        call.owner = targetInternal;
                        call.desc = rewriteMixinDescriptor(call.desc, mixinInternal,
                                targetInternal);
                        if (call.getOpcode() == Opcodes.INVOKESPECIAL) {
                            call.setOpcode(Opcodes.INVOKEVIRTUAL);
                        }
                    } else {
                        final MethodNode helper = ownMethods.get(callee);
                        final boolean concreteHelper = helper != null
                                && (helper.access & (Opcodes.ACC_ABSTRACT
                                | Opcodes.ACC_NATIVE)) == 0;
                        if (concreteHelper) {
                            final String mapped = helperNames.get(callee);
                            if (mapped == null) {
                                throw new MixinException("direct-dispatch unresolved helper "
                                        + callee + " in " + mixinFqn);
                            }
                            call.owner = targetInternal;
                            call.name = mapped;
                            call.desc = rewriteMixinDescriptor(call.desc, mixinInternal,
                                    targetInternal);
                            call.setOpcode(call.getOpcode() == Opcodes.INVOKESTATIC
                                    ? Opcodes.INVOKESTATIC : Opcodes.INVOKEVIRTUAL);
                        } else {
                            // 第 84 轮：未声明/abstract 的混入方法 → 目标父类方法或混入接口
                            // default 方法（如 Fabric attachment 的 method_73183 /
                            // fabric_readAttachmentsFromNbt）。
                            if ("<init>".equals(call.name)
                                    || containsSpongeType(call.desc)
                                    || containsMixinType(call.desc, mixinInternal)) {
                                throw new MixinException("direct-dispatch inherited target call "
                                        + callee + " has unsupported descriptor in " + mixinFqn);
                            }
                            if (isOwnAccessor(info, call.name, call.desc)) {
                                // 第 95 轮：同混入 @Accessor/@Invoker 的抽象声明由 AccessorSupport
                                // 在全部应用后生成到目标类（如 artifacts LivingEntityMixin
                                // @Accessor("field_55951") getLastEquipmentItems）；直接 handler
                                // 调用改为目标类虚调用，等 accessor 方法落地后解析。
                                call.owner = targetInternal;
                                call.setOpcode(Opcodes.INVOKEVIRTUAL);
                                call.itf = false;
                                call.desc = rewriteMixinDescriptor(call.desc, mixinInternal,
                                        targetInternal);
                                continue;
                            }
                            if (hasMethodInHierarchy(target, call.name, call.desc,
                                    typeResolver)) {
                                call.owner = targetInternal;
                                if (call.getOpcode() == Opcodes.INVOKESPECIAL) {
                                    call.setOpcode(Opcodes.INVOKEVIRTUAL);
                                }
                            } else {
                                String iface = findInterfaceDefaultMethod(mixin, target,
                                        call.name, call.desc, typeResolver);
                                if (iface == null) {
                                    // 第 94 轮：抽象接口方法（目标类实现该接口，具体实现在
                                    // 子类覆盖）；invokeinterface 解析到接口方法，运行期由
                                    // 接收者实际类型选中覆盖实现。
                                    iface = findInterfaceMethod(mixin, target, call.name,
                                            call.desc, typeResolver, true);
                                }
                                if (iface == null) {
                                    throw new MixinException("direct-dispatch unresolved method "
                                            + callee + " in " + mixinFqn);
                                }
                                call.owner = iface;
                                call.setOpcode(Opcodes.INVOKEINTERFACE);
                                call.itf = true;
                            }
                            call.desc = rewriteMixinDescriptor(call.desc, mixinInternal,
                                    targetInternal);
                        }
                    }
                } else if (call.owner.equals(SPONGE_CI) || call.owner.equals(SPONGE_CIR)) {
                    call.owner = rewriteClassType(call.owner);
                    call.desc = rewriteSpongeDescriptor(call.desc);
                } else if (externalCallWrappableCallback(call.desc)) {
                    // 第 96 轮：外部 mod helper 形参要求 Sponge CallbackInfo/CIR；直接复制后
                    // 实参是自研 CallbackInfo/CIR。调用前用 SpongeApiSupport 生成的包装类
                    // 包一层（其 cancel/isCancelled 委托回自研 CI；CIR setReturnValue 通过
                    // delegateCIR 委托回自研 CIR），保持外部 helper 的签名/语义不变。
                    wrapExternalSpongeCallback(call, method, mixinFqn);
                }
            } else if (insn instanceof TypeInsnNode) {
                final TypeInsnNode type = (TypeInsnNode) insn;
                type.desc = rewriteMixinDescriptor(rewriteClassType(type.desc), mixinInternal,
                        targetInternal);
            } else if (insn instanceof InvokeDynamicInsnNode) {
                final InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                indy.desc = rewriteMixinDescriptor(indy.desc, mixinInternal, targetInternal);
                if (!isSafeStringConcat(indy, mixinInternal)) {
                    if (!isLambdaMetafactory(indy)) {
                        throw new MixinException("direct-dispatch unsupported invokedynamic "
                                + (indy.bsm == null ? "?" : indy.bsm.getOwner() + "."
                                + indy.bsm.getName()) + " in " + mixinFqn);
                    }
                    final Handle impl = (Handle) indy.bsmArgs[1];
                    for (int bsmIndex : new int[] {0, 2}) {
                        if (indy.bsmArgs[bsmIndex] instanceof Type) {
                            final Type bsType = (Type) indy.bsmArgs[bsmIndex];
                            if (containsMixinType(bsType.getDescriptor(), mixinInternal)) {
                                indy.bsmArgs[bsmIndex] = Type.getMethodType(
                                        rewriteMixinDescriptor(bsType.getDescriptor(),
                                                mixinInternal, targetInternal));
                            }
                        }
                    }
                    if (impl.getOwner().equals(mixinInternal)) {
                        final String callee = impl.getName() + impl.getDesc();
                        final String implDesc = rewriteMixinDescriptor(impl.getDesc(),
                                mixinInternal, targetInternal);
                        final boolean staticHandle = impl.getTag() == Opcodes.H_INVOKESTATIC;
                        final String mappedHelper = helperNames.get(callee);
                        if (shadowMethods.contains(callee)) {
                            indy.bsmArgs[1] = new Handle(
                                    staticHandle ? Opcodes.H_INVOKESTATIC
                                            : Opcodes.H_INVOKEVIRTUAL,
                                    targetInternal, impl.getName(), implDesc, false);
                        } else if (isOwnAccessor(info, impl.getName(), impl.getDesc())) {
                            indy.bsmArgs[1] = new Handle(Opcodes.H_INVOKEVIRTUAL,
                                    targetInternal, impl.getName(), implDesc, false);
                        } else if (mappedHelper != null) {
                            indy.bsmArgs[1] = new Handle(
                                    staticHandle ? Opcodes.H_INVOKESTATIC
                                            : Opcodes.H_INVOKEVIRTUAL,
                                    targetInternal, mappedHelper, implDesc, false);
                        } else if (hasMethodInHierarchy(target, impl.getName(), impl.getDesc(),
                                typeResolver)) {
                            indy.bsmArgs[1] = new Handle(
                                    staticHandle ? Opcodes.H_INVOKESTATIC
                                            : Opcodes.H_INVOKEVIRTUAL,
                                    targetInternal, impl.getName(), implDesc, false);
                        } else if (findInterfaceDefaultMethod(mixin, target, impl.getName(),
                                impl.getDesc(), typeResolver) != null) {
                            indy.bsmArgs[1] = new Handle(
                                    staticHandle ? Opcodes.H_INVOKESTATIC
                                            : Opcodes.H_INVOKEVIRTUAL,
                                    targetInternal, impl.getName(), implDesc, false);
                        } else {
                            throw new MixinException("direct-dispatch unresolved lambda impl "
                                    + callee + " in " + mixinFqn);
                        }
                    }
                }
            } else if (insn instanceof LdcInsnNode) {
                final LdcInsnNode ldc = (LdcInsnNode) insn;
                if (ldc.cst instanceof Type) {
                    final Type t = (Type) ldc.cst;
                    if (t.getSort() == Type.OBJECT) {
                        final String mappedClass = t.getInternalName().equals(mixinInternal)
                                ? targetInternal : rewriteClassType(t.getInternalName());
                        if (!mappedClass.equals(t.getInternalName())) {
                            ldc.cst = Type.getObjectType(mappedClass);
                        }
                    } else if (t.getSort() == Type.ARRAY
                            && (containsSpongeType(t.getDescriptor())
                            || t.getDescriptor().contains("L" + mixinInternal + ";"))) {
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
