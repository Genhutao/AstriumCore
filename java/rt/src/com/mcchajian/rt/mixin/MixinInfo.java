package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Scanned description of one mixin class: its targets plus the injection requests and
 * shadow declarations found by {@link MixinScanner}.
 *
 * <p>Instances are produced once at registration time and then carried by
 * {@link MixinApplication} into the transformer, which turns them into bytecode edits on
 * the (generated) shadow class.</p>
 */
public final class MixinInfo {

    private final String mixinFqn;
    private final String mixinInternalName;
    private final String sourceEntry;
    private final List<String> targets;
    private final List<InjectSpec> injects;
    private final List<ModifyVariableSpec> modifyVariables;
    /** 第 63 轮：{@code @ModifyArg} 请求。 */
    private final List<ModifyArgSpec> modifyArgs;
    /** 第 64 轮：{@code @Redirect} 请求。 */
    private final List<RedirectSpec> redirects;
    /** 第 66 轮：{@code @ModifyConstant} 请求。 */
    private final List<ModifyConstantSpec> modifyConstants;
    /** 第 70 轮：MixinExtras {@code @ModifyReturnValue} 请求。 */
    private final List<ModifyReturnValueSpec> modifyReturnValues;
    private final List<ShadowMember> shadows;
    /**
     * 第 77 轮：可安全直接复制进目标类的实例 {@code @Inject} handler key 集合
     * （{@code handlerName + handlerDesc}），由 {@link DirectInjectSupport} 在注册期分析。
     */
    private Set<String> directEligibleHandlers = Collections.emptySet();
    /**
     * 第 77 轮：必须走 target-merged 直接派发的 {@code @Inject} handler（其 handler 使用了
     * {@code this}/目标状态，独立 holder 不安全或不存在）。这些 handler 注册期不分配
     * dispatch id；{@link MixinTransformer} 把它们复制进目标类后由 hook 直接调用。
     */
    private final Set<String> directOnlyHandlers = new LinkedHashSet<String>();
    private final List<AccessorSpec> accessors;
    /** {@code @Overwrite} methods: the mixin body replaces the target body. */
    private final List<OverwriteSpec> overwrites;
    /** Interfaces the mixin class implements; real Mixin adds them to the target. */
    private final List<String> interfaces;
    /** {@code @Unique} fields merged into the target (referenced by @Overwrite/@Inject bodies). */
    private final List<UniqueMember> uniqueFields;
    /** {@code @Unique} methods merged into the target. */
    private final List<UniqueMember> uniqueMethods;
    /** True when the mixin class itself is an interface (real Mixin uses interface mixins for @Accessor/@Invoker). */
    private final boolean mixinInterface;
    /** 真实 Sponge 注解 mixin：超出支持子集/目标缺失时按"跳过该 mixin"降级，不阻塞模组加载。 */
    private final boolean tolerant;
    /**
     * 第 88 轮：Sponge 混入中超出支持子集的单个注入规格（如 @ModifyVariable @At("INVOKE")、
     * @At("INVOKE_ASSIGN")、@Inject.locals）改为**按规格跳过**并记录原因，混入其余受支持
     * handler/接口织入仍可应用；此前单条不支持规格会让整条混入被跳过。
     */
    private final List<String> skippedSpecs;

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, false);
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              boolean tolerant) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows,
                new ArrayList<AccessorSpec>(), false, tolerant);
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              boolean mixinInterface,
              boolean tolerant) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, accessors,
                new ArrayList<OverwriteSpec>(), new ArrayList<UniqueMember>(),
                new ArrayList<UniqueMember>(), new ArrayList<String>(), mixinInterface, tolerant,
                new ArrayList<ModifyArgSpec>(), new ArrayList<RedirectSpec>());
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              List<OverwriteSpec> overwrites,
              List<UniqueMember> uniqueFields,
              List<UniqueMember> uniqueMethods,
              List<String> interfaces,
              boolean mixinInterface,
              boolean tolerant) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, accessors,
                overwrites, uniqueFields, uniqueMethods, interfaces, mixinInterface, tolerant,
                new ArrayList<ModifyArgSpec>(), new ArrayList<RedirectSpec>());
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              List<OverwriteSpec> overwrites,
              List<UniqueMember> uniqueFields,
              List<UniqueMember> uniqueMethods,
              List<String> interfaces,
              boolean mixinInterface,
              boolean tolerant,
              List<ModifyArgSpec> modifyArgs) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, accessors,
                overwrites, uniqueFields, uniqueMethods, interfaces, mixinInterface, tolerant,
                modifyArgs, new ArrayList<RedirectSpec>());
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              List<OverwriteSpec> overwrites,
              List<UniqueMember> uniqueFields,
              List<UniqueMember> uniqueMethods,
              List<String> interfaces,
              boolean mixinInterface,
              boolean tolerant,
              List<ModifyArgSpec> modifyArgs,
              List<RedirectSpec> redirects) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, accessors,
                overwrites, uniqueFields, uniqueMethods, interfaces, mixinInterface, tolerant,
                modifyArgs, redirects, new ArrayList<ModifyConstantSpec>());
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              List<OverwriteSpec> overwrites,
              List<UniqueMember> uniqueFields,
              List<UniqueMember> uniqueMethods,
              List<String> interfaces,
              boolean mixinInterface,
              boolean tolerant,
              List<ModifyArgSpec> modifyArgs,
              List<RedirectSpec> redirects,
              List<ModifyConstantSpec> modifyConstants) {
        this(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows, accessors,
                overwrites, uniqueFields, uniqueMethods, interfaces, mixinInterface, tolerant,
                modifyArgs, redirects, modifyConstants, new ArrayList<ModifyReturnValueSpec>(),
                new ArrayList<String>());
    }

    MixinInfo(String mixinFqn,
              String sourceEntry,
              List<String> targets,
              List<InjectSpec> injects,
              List<ModifyVariableSpec> modifyVariables,
              List<ShadowMember> shadows,
              List<AccessorSpec> accessors,
              List<OverwriteSpec> overwrites,
              List<UniqueMember> uniqueFields,
              List<UniqueMember> uniqueMethods,
              List<String> interfaces,
              boolean mixinInterface,
              boolean tolerant,
              List<ModifyArgSpec> modifyArgs,
              List<RedirectSpec> redirects,
              List<ModifyConstantSpec> modifyConstants,
              List<ModifyReturnValueSpec> modifyReturnValues,
              List<String> skippedSpecs) {
        this.mixinFqn = mixinFqn;
        this.mixinInternalName = mixinFqn.replace('.', '/');
        this.sourceEntry = sourceEntry;
        this.targets = Collections.unmodifiableList(new ArrayList<String>(targets));
        this.injects = Collections.unmodifiableList(new ArrayList<InjectSpec>(injects));
        this.modifyVariables = Collections.unmodifiableList(new ArrayList<ModifyVariableSpec>(modifyVariables));
        this.modifyArgs = Collections.unmodifiableList(new ArrayList<ModifyArgSpec>(modifyArgs));
        this.redirects = Collections.unmodifiableList(new ArrayList<RedirectSpec>(redirects));
        this.modifyConstants = Collections.unmodifiableList(new ArrayList<ModifyConstantSpec>(modifyConstants));
        this.modifyReturnValues = Collections.unmodifiableList(new ArrayList<ModifyReturnValueSpec>(modifyReturnValues));
        this.shadows = Collections.unmodifiableList(new ArrayList<ShadowMember>(shadows));
        this.accessors = Collections.unmodifiableList(new ArrayList<AccessorSpec>(accessors));
        this.overwrites = Collections.unmodifiableList(new ArrayList<OverwriteSpec>(overwrites));
        this.interfaces = Collections.unmodifiableList(new ArrayList<String>(interfaces));
        this.uniqueFields = Collections.unmodifiableList(new ArrayList<UniqueMember>(uniqueFields));
        this.uniqueMethods = Collections.unmodifiableList(new ArrayList<UniqueMember>(uniqueMethods));
        this.mixinInterface = mixinInterface;
        this.tolerant = tolerant;
        this.skippedSpecs = Collections.unmodifiableList(new ArrayList<String>(skippedSpecs));
    }

    /** True when the mixin class is an interface (may be implemented by the target class). */
    public boolean mixinInterface() {
        return mixinInterface;
    }

    /** {@code @Accessor}/{@code @Invoker} declarations, in source order. */
    public List<AccessorSpec> accessors() {
        return accessors;
    }

    /** Interfaces the mixin class implements (added to the target by the transformer). */
    public List<String> interfaces() {
        return interfaces;
    }

    /** {@code @Unique} fields to merge into the target. */
    public List<UniqueMember> uniqueFields() {
        return uniqueFields;
    }

    /** {@code @Unique} methods to merge into the target. */
    public List<UniqueMember> uniqueMethods() {
        return uniqueMethods;
    }

    /** {@code @Overwrite} declarations, in source order. */
    public List<OverwriteSpec> overwrites() {
        return overwrites;
    }

    /** True when the mixin is written against real Sponge annotations (tolerant skip policy). */
    public boolean tolerant() {
        return tolerant;
    }

    /** 第 88 轮：扫描期按规格跳过（Sponge 混入部分支持）的原因列表。 */
    public List<String> skippedSpecs() {
        return skippedSpecs;
    }

    /** Fully qualified mixin class name. */
    public String mixinFqn() {
        return mixinFqn;
    }

    /** Internal form of the mixin class name. */
    public String mixinInternalName() {
        return mixinInternalName;
    }

    /** Config entry the mixin was declared in. */
    public String sourceEntry() {
        return sourceEntry;
    }

    /** Target classes in internal form ({@code net/minecraft/...}). */
    public List<String> targets() {
        return targets;
    }

    /** {@code @Inject} requests, in source order. */
    public List<InjectSpec> injects() {
        return injects;
    }

    /** {@code @ModifyVariable} requests, in source order. */
    public List<ModifyVariableSpec> modifyVariables() {
        return modifyVariables;
    }

    /** {@code @ModifyArg} requests, in source order. */
    public List<ModifyArgSpec> modifyArgs() {
        return modifyArgs;
    }

    /** {@code @Redirect} requests, in source order. */
    public List<RedirectSpec> redirects() {
        return redirects;
    }

    /** {@code @ModifyConstant} requests, in source order. */
    public List<ModifyConstantSpec> modifyConstants() {
        return modifyConstants;
    }

    /** MixinExtras {@code @ModifyReturnValue} requests, in source order. */
    public List<ModifyReturnValueSpec> modifyReturnValues() {
        return modifyReturnValues;
    }

    /** {@code @Shadow} declarations (validated against the target, not merged in v1). */
    public List<ShadowMember> shadows() {
        return shadows;
    }

    /** 第 77 轮：可直接复制进目标类的实例 @Inject handler key 集合。 */
    public Set<String> directEligibleHandlers() {
        return directEligibleHandlers;
    }

    public void setDirectEligibleHandlers(final Set<String> keys) {
        this.directEligibleHandlers = keys == null
                ? Collections.<String>emptySet() : keys;
    }

    /** 第 77 轮：必须走 target-merged 直接派发的 @Inject handler key 集合。 */
    public Set<String> directOnlyHandlers() {
        return directOnlyHandlers;
    }

    public void markDirectOnlyHandler(final String handlerKey) {
        this.directOnlyHandlers.add(handlerKey);
    }

    @Override
    public String toString() {
        return "MixinInfo[" + mixinFqn + " -> " + targets + ", injects=" + injects.size()
                + ", modifyVariable=" + modifyVariables.size()
                + ", modifyArg=" + modifyArgs.size() + ", redirect=" + redirects.size()
                + ", modifyConstant=" + modifyConstants.size()
                + ", modifyReturnValue=" + modifyReturnValues.size()
                + ", shadows=" + shadows.size() + "]";
    }

    /** One {@code @Inject} request plus the runtime handler id assigned at registration. */
    public static final class InjectSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final String at;
        private final String atTarget;
        private final int ordinal;
        private final String atShift;
        private final int atBy;
        private final int atOpcode;
        private final boolean cancellable;
        private final int require;
        private final int expect;
        private int handlerId = -1;

        InjectSpec(String handlerName, String handlerDesc, String methodName, String methodDesc,
                   String at, String atTarget, int ordinal, String atShift, int atBy,
                   int atOpcode, boolean cancellable, int require, int expect) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.at = at;
            this.atTarget = atTarget;
            this.ordinal = ordinal;
            this.atShift = atShift == null ? "BEFORE" : atShift;
            this.atBy = atBy;
            this.atOpcode = atOpcode;
            this.cancellable = cancellable;
            this.require = require;
            this.expect = expect;
        }

        /** Mixin-side handler method name. */
        public String handlerName() {
            return handlerName;
        }

        /** Mixin-side handler JVM descriptor. */
        public String handlerDesc() {
            return handlerDesc;
        }

        /** Target method name (exact). */
        public String methodName() {
            return methodName;
        }

        /** Target method descriptor, empty string means "any". */
        public String methodDesc() {
            return methodDesc;
        }

        /** {@code HEAD}, {@code RETURN}, {@code TAIL} or {@code INVOKE}. */
        public String at() {
            return at;
        }

        /** 第 81 轮：{@code @At.shift}（{@code BEFORE}/{@code AFTER}）。 */
        public String atShift() {
            return atShift;
        }

        /** 第 81 轮：{@code @At(shift=BY, by=N)} 的指令偏移量（默认 0）。 */
        public int atBy() {
            return atBy;
        }

        /** 第 81 轮：{@code @At(opcode=N)}（-1 表示未指定）；用于 FIELD 精确匹配读写 opcode。 */
        public int atOpcode() {
            return atOpcode;
        }

        /** {@code @At.target} member reference for {@code INVOKE} (null otherwise). */
        public String atTarget() {
            return atTarget;
        }

        /** {@code @At.ordinal} (default -1 = all matches for {@code INVOKE}). */
        public int ordinal() {
            return ordinal;
        }

        /** Whether the injected code honours {@code ci.cancel()}. */
        public boolean cancellable() {
            return cancellable;
        }

        /** Minimum matched injection points (resolved against config defaultRequire). */
        public int require() {
            return require;
        }

        /** Expected matched injection points, -1 = unchecked. */
        public int expect() {
            return expect;
        }

        /** Runtime dispatch id assigned by {@link MixinRegistry}. */
        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@Inject(handler=" + handlerName + handlerDesc + ", method=" + methodName
                    + (methodDesc.isEmpty() ? "" : methodDesc)
                    + ", at=" + at + (atTarget == null ? "" : ", target=" + atTarget)
                    + ("BEFORE".equals(atShift) ? "" : ", shift=" + atShift
                            + ("BY".equals(atShift) ? "(" + atBy + ")" : ""))
                    + (atOpcode < 0 ? "" : ", opcode=" + atOpcode)
                    + (cancellable ? ", cancellable" : "") + ", require=" + require + ")";
        }
    }

    /** One {@code @ModifyVariable} request plus the runtime handler id. */
    /**
     * 第 79 轮：MixinExtras handler 的 sugar 捕获参数（{@code @Local(argsOnly=true)} 目标方法
     * 实参捕获，或 {@code @ModifyVariable(argsOnly=true)} 的隐式实参捕获）。由变换期按目标方法
     * 签名/局部槽解析为具体参数；无法解析时该注入点 tolerant skip，绝不猜测错误值。
     */
    public static final class SugarCapture {
        public static final String KIND_LOCAL = "LOCAL";
        public static final String KIND_IMPLICIT = "IMPLICIT";
        private final int handlerIndex;
        private final String kind;
        private final boolean argsOnly;
        private final int index;
        private final int ordinal;

        SugarCapture(int handlerIndex, String kind, boolean argsOnly, int index, int ordinal) {
            this.handlerIndex = handlerIndex;
            this.kind = kind;
            this.argsOnly = argsOnly;
            this.index = index;
            this.ordinal = ordinal;
        }

        /** handler 形参下标（第几个参数）。 */
        public int handlerIndex() {
            return handlerIndex;
        }

        public String kind() {
            return kind;
        }

        public boolean argsOnly() {
            return argsOnly;
        }

        /** {@code @Local(index=...)} 指定的目标局部槽；-1 表示未指定。 */
        public int index() {
            return index;
        }

        /** {@code @Local(ordinal=...)} 指定的同类型参数序数；-1 表示未指定。 */
        public int ordinal() {
            return ordinal;
        }

        @Override
        public String toString() {
            return kind + "{param=" + handlerIndex + (argsOnly ? ",argsOnly" : "")
                    + (index >= 0 ? ",index=" + index : "")
                    + (ordinal >= 0 ? ",ordinal=" + ordinal : "") + "}";
        }
    }

    public static final class ModifyVariableSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final String at;
        private final int index;
        /** 第 65 轮：无显式 index 时按 handler 参数类型选择参数槽；ordinal 选第 N 个同类型参数。 */
        private final int ordinal;
        private final boolean argsOnly;
        private final int require;
        private final List<SugarCapture> captures;
        private int handlerId = -1;

        ModifyVariableSpec(String handlerName, String handlerDesc, String methodName, String methodDesc,
                           String at, int index, int ordinal, boolean argsOnly, int require,
                           List<SugarCapture> captures) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.at = at;
            this.index = index;
            this.ordinal = ordinal;
            this.argsOnly = argsOnly;
            this.require = require;
            this.captures = captures == null ? Collections.<SugarCapture>emptyList() : captures;
        }

        public String handlerName() {
            return handlerName;
        }

        public String handlerDesc() {
            return handlerDesc;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public String at() {
            return at;
        }

        public int index() {
            return index;
        }

        public int ordinal() {
            return ordinal;
        }

        public boolean argsOnly() {
            return argsOnly;
        }

        public int require() {
            return require;
        }

        /** 第 79 轮：sugar 捕获参数（按 handler 形参顺序）。 */
        public List<SugarCapture> captures() {
            return captures;
        }

        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@ModifyVariable(handler=" + handlerName + handlerDesc + ", method=" + methodName
                    + (methodDesc.isEmpty() ? "" : methodDesc) + ", at=" + at
                    + (captures.isEmpty() ? "" : ", captures=" + captures)
                    + (index >= 0 ? ", index=" + index
                            : ", ordinal=" + ordinal + (argsOnly ? ", argsOnly" : ""))
                    + ", require=" + require + ")";
        }
    }

    /**
     * One {@code @Accessor} / {@code @Invoker} declaration. The mixin method is rewritten in
     * place to access a target field/method; {@link #resolved()} is filled in by the
     * transformer once the target shadow class is available (used when the mixin class itself
     * is loaded afterwards by a mod class loader).
     */
    /** One {@code @Unique} member that must be merged into the target class. */
    public static final class UniqueMember {
        public final String name;
        public final String descriptor;
        public final int access;

        UniqueMember(String name, String descriptor, int access) {
            this.name = name;
            this.descriptor = descriptor;
            this.access = access;
        }
    }

    /** One {@code @Overwrite} method: its body replaces the target method body. */
    public static final class OverwriteSpec {
        public final String methodName;
        public final String methodDescriptor;

        OverwriteSpec(String methodName, String methodDescriptor) {
            this.methodName = methodName;
            this.methodDescriptor = methodDescriptor;
        }
    }

    public static final class AccessorSpec {

        private final String methodName;
        private final String methodDesc;
        private final boolean isStatic;
        private final boolean isInvoker;
        private final boolean mutable;
        private final String memberName;
        private final String rawValue;
        private volatile Object resolved;

        AccessorSpec(String methodName, String methodDesc, boolean isStatic, boolean isInvoker,
                     boolean mutable, String rawValue, String memberName) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.isStatic = isStatic;
            this.isInvoker = isInvoker;
            this.mutable = mutable;
            this.rawValue = rawValue == null ? "" : rawValue;
            this.memberName = memberName;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public boolean isStatic() {
            return isStatic;
        }

        public boolean isInvoker() {
            return isInvoker;
        }

        /** Target field/method name (explicit annotation value or derived from the method name). */
        public String memberName() {
            return memberName;
        }

        /** Raw annotation {@code value()} (empty when derived). */
        public String rawValue() {
            return rawValue;
        }

        boolean mutable() { return mutable; }

        Object resolved() {
            return resolved;
        }

        void resolved(Object value) {
            this.resolved = value;
        }

        @Override
        public String toString() {
            return (isInvoker ? "@Invoker" : "@Accessor") + "(" + memberName + ") "
                    + methodName + methodDesc + (isStatic ? " static" : "");
        }
    }

    /** One {@code @Shadow} declaration found on the mixin class. */
    /**
     * 第 70 轮：MixinExtras {@code @ModifyReturnValue} 请求。在目标方法 return 点前用
     * {@code handler(returnValue[, 目标方法实参前缀...])} 的结果改写返回值。
     * at: "RETURN"（全部 return，默认）或 "TAIL"（仅最后一个 return）。
     */
    public static final class ModifyReturnValueSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final String at;
        private final int ordinal;
        private final int require;
        private final int expect;
        private int handlerId = -1;

        ModifyReturnValueSpec(String handlerName, String handlerDesc, String methodName,
                              String methodDesc, String at, int ordinal, int require, int expect) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.at = at;
            this.ordinal = ordinal;
            this.require = require;
            this.expect = expect;
        }

        public String handlerName() {
            return handlerName;
        }

        public String handlerDesc() {
            return handlerDesc;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public String at() {
            return at;
        }

        public int ordinal() {
            return ordinal;
        }

        public int require() {
            return require;
        }

        public int expect() {
            return expect;
        }

        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@ModifyReturnValue(handler=" + handlerName + handlerDesc + ", method="
                    + methodName + (methodDesc.isEmpty() ? "" : methodDesc) + ", at=" + at
                    + (ordinal >= 0 ? ", ordinal=" + ordinal : "")
                    + ", require=" + require + (expect >= 0 ? ", expect=" + expect : "") + ")";
        }
    }

    /**
     * 第 66 轮：{@code @ModifyConstant} 请求。把目标方法中匹配值的常量指令替换成
     * {@code handler(constant[, 目标方法实参前缀...][, CallbackInfo])} 的返回值。
     * kind: 0=int, 1=long, 2=float, 3=double, 4=String, 5=Class。
     */
    public static final class ModifyConstantSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final int constantKind;
        private final Object constantValue;
        private final int ordinal;
        private final int require;
        private final int expect;
        private int handlerId = -1;

        ModifyConstantSpec(String handlerName, String handlerDesc, String methodName,
                           String methodDesc, int constantKind, Object constantValue,
                           int ordinal, int require, int expect) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.constantKind = constantKind;
            this.constantValue = constantValue;
            this.ordinal = ordinal;
            this.require = require;
            this.expect = expect;
        }

        public String handlerName() {
            return handlerName;
        }

        public String handlerDesc() {
            return handlerDesc;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public int constantKind() {
            return constantKind;
        }

        public Object constantValue() {
            return constantValue;
        }

        public int ordinal() {
            return ordinal;
        }

        public int require() {
            return require;
        }

        public int expect() {
            return expect;
        }

        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@ModifyConstant(handler=" + handlerName + handlerDesc + ", method="
                    + methodName + (methodDesc.isEmpty() ? "" : methodDesc) + ", constant="
                    + constantValue + ", ordinal=" + ordinal + ", require=" + require
                    + (expect >= 0 ? ", expect=" + expect : "") + ")";
        }
    }

    /**
     * 第 64 轮：{@code @Redirect} 请求。在匹配的 INVOKE 调用点前把 receiver+实参传给 handler，
     * 用 handler 的返回值（void 调用则无）替代原调用，原调用指令被移除、方法体不执行。
     */
    public static final class RedirectSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final String atTarget;
        private final int ordinal;
        private final int require;
        private final int expect;
        private int handlerId = -1;

        RedirectSpec(String handlerName, String handlerDesc, String methodName, String methodDesc,
                     String atTarget, int ordinal, int require, int expect) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.atTarget = atTarget;
            this.ordinal = ordinal;
            this.require = require;
            this.expect = expect;
        }

        public String handlerName() {
            return handlerName;
        }

        public String handlerDesc() {
            return handlerDesc;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public String atTarget() {
            return atTarget;
        }

        public int ordinal() {
            return ordinal;
        }

        public int require() {
            return require;
        }

        public int expect() {
            return expect;
        }

        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@Redirect(handler=" + handlerName + handlerDesc + ", method=" + methodName
                    + methodDesc + ", at=INVOKE, target=" + atTarget + ", ordinal=" + ordinal
                    + ", require=" + require + (expect >= 0 ? ", expect=" + expect : "") + ")";
        }
    }

    /** 第 63 轮：{@code @ModifyArg} 请求（替换 INVOKE 调用实参 index 处的值）。 */
    public static final class ModifyArgSpec {

        private final String handlerName;
        private final String handlerDesc;
        private final String methodName;
        private final String methodDesc;
        private final String atTarget;
        private final int ordinal;
        private final int index;
        private final int require;
        private final int expect;
        private final List<SugarCapture> captures;
        private int handlerId = -1;

        ModifyArgSpec(String handlerName, String handlerDesc, String methodName,
                      String methodDesc, String atTarget, int ordinal, int index,
                      int require, int expect, List<SugarCapture> captures) {
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.atTarget = atTarget;
            this.ordinal = ordinal;
            this.index = index;
            this.require = require;
            this.expect = expect;
            this.captures = captures == null ? Collections.<SugarCapture>emptyList() : captures;
        }

        public String handlerName() {
            return handlerName;
        }

        public String handlerDesc() {
            return handlerDesc;
        }

        public String methodName() {
            return methodName;
        }

        public String methodDesc() {
            return methodDesc;
        }

        public String atTarget() {
            return atTarget;
        }

        public int ordinal() {
            return ordinal;
        }

        public int index() {
            return index;
        }

        public int require() {
            return require;
        }

        public int expect() {
            return expect;
        }

        /** 第 79 轮：sugar 捕获参数（按 handler 形参顺序，不含 value/CallbackInfo）。 */
        public List<SugarCapture> captures() {
            return captures;
        }

        public int handlerId() {
            return handlerId;
        }

        void assignHandlerId(int id) {
            this.handlerId = id;
        }

        @Override
        public String toString() {
            return "@ModifyArg(handler=" + handlerName + handlerDesc + ", method=" + methodName
                    + methodDesc + ", at=INVOKE, target=" + atTarget + ", ordinal=" + ordinal
                    + ", index=" + index + ", require=" + require
                    + (expect >= 0 ? ", expect=" + expect : "")
                    + (captures.isEmpty() ? "" : ", captures=" + captures) + ")";
        }
    }

    public static final class ShadowMember {

        private final boolean field;
        private final String name;
        private final String desc;
        private final int access;

        ShadowMember(boolean field, String name, String desc, int access) {
            this.field = field;
            this.name = name;
            this.desc = desc;
            this.access = access;
        }

        public boolean isField() {
            return field;
        }

        public String name() {
            return name;
        }

        public String desc() {
            return desc;
        }

        /** Access flags declared on the shadow member (used to check static-ness). */
        public int access() {
            return access;
        }

        public boolean isStatic() {
            return (access & org.objectweb.asm.Opcodes.ACC_STATIC) != 0;
        }

        @Override
        public String toString() {
            return "@Shadow " + (field ? "field " : "method ") + name + " " + desc;
        }
    }
}
