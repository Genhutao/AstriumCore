package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;

import com.mcchajian.rt.mixin.MixinInfo.InjectSpec;
import com.mcchajian.rt.mixin.MixinInfo.ModifyVariableSpec;
import com.mcchajian.rt.mixin.MixinInfo.ShadowMember;
import com.mcchajian.rt.mixin.MixinInfo.SugarCapture;

/**
 * Reads a mixin class with ASM (no code loading required) and extracts the supported
 * subset of the Mixin annotation surface.
 *
 * <p>Supported: class-level {@code @Mixin}, method-level {@code @Inject} with
 * {@code @At("HEAD"|"RETURN"|"TAIL"|"INVOKE"|"FIELD")} and {@code cancellable}, method-level
 * {@code @ModifyVariable} with {@code @At("HEAD")} and an explicit {@code index}, and
 * {@code @Shadow} declarations on fields/methods. Target method arrays are expanded into
 * one spec per target method (with parallel {@code desc} arrays supported).</p>
 *
 * <p>Everything else — other {@code @At} selectors, {@code locals} capture, handler
 * signatures other than the documented ones — throws
 * {@link UnsupportedMixinFeatureException} with the offending location. Nothing is
 * skipped silently.</p>
 */
public final class MixinScanner {

    /** Annotation package descriptor prefix（本运行时自研注解）。 */
    private static final String PKG = "Lcom/mcchajian/rt/mixin/annotation/";
    /**
     * 真实 SpongePowered Mixin 注解前缀。真实模组（Fabric API / 重型模组）用
     * {@code org.spongepowered.asm.mixin.*}，不是本运行时自研注解；扫描器两者都认，
     * 但 Sponge 注解里超出本运行时支持子集的部分按 {@link UnsupportedMixinFeatureException}
     * 抛出，由 {@code MixinRegistry} 降级为"跳过该 mixin 并记录原因"（不阻塞模组加载）。
     */
    private static final String SPONGE_PKG = "Lorg/spongepowered/asm/mixin/";
    /** 第 79 轮：MixinExtras sugar 注解/引用类型。 */
    private static final String EXTRAS_LOCAL = "Lcom/llamalad7/mixinextras/sugar/Local;";
    private static final String EXTRAS_SHARE = "Lcom/llamalad7/mixinextras/sugar/Share;";
    private static final String EXTRAS_REF_PACKAGE = "com/llamalad7/mixinextras/sugar/ref/";
    private static final String SPONGE_SUB = "Lorg/spongepowered/asm/mixin/injection/";

    static final String DESC_MIXIN = PKG + "Mixin;";
    static final String DESC_INJECT = PKG + "Inject;";
    static final String DESC_AT = PKG + "At;";
    static final String DESC_SHADOW = PKG + "Shadow;";
    static final String DESC_MODIFY_VARIABLE = PKG + "ModifyVariable;";
    static final String DESC_REDIRECT = PKG + "Redirect;";
    static final String DESC_OVERWRITE = PKG + "Overwrite;";
    static final String DESC_MODIFY_ARG = PKG + "ModifyArg;";
    static final String DESC_MODIFY_CONSTANT = PKG + "ModifyConstant;";
    static final String DESC_MODIFY_RETURN_VALUE = PKG + "ModifyReturnValue;";
    /** MixinExtras（com.llamalad7.mixinextras）@ModifyReturnValue 注解。 */
    static final String EXTRAS_MODIFY_RETURN_VALUE =
            "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;";
    static final String DESC_ACCESSOR = PKG + "Accessor;";
    static final String DESC_UNIQUE = PKG + "Unique;";
    static final String DESC_FINAL = PKG + "Final;";
    static final String DESC_INVOKER = PKG + "Invoker;";

    static final String SPONGE_MIXIN = SPONGE_PKG + "Mixin;";
    /** 第 81 轮：Sponge @Dynamic 仅标记 handler 目标合成方法，不改变注入语义。 */
    static final String SPONGE_DYNAMIC = SPONGE_PKG + "Dynamic;";
    static final String DESC_DYNAMIC = PKG + "Dynamic;";
    static final String SPONGE_INJECT = SPONGE_SUB + "Inject;";
    static final String SPONGE_AT = SPONGE_SUB + "At;";
    static final String SPONGE_SHADOW = SPONGE_PKG + "Shadow;";
    static final String SPONGE_MODIFY_VARIABLE = SPONGE_SUB + "ModifyVariable;";
    static final String SPONGE_MODIFY_ARG = SPONGE_SUB + "ModifyArg;";
    static final String SPONGE_REDIRECT = SPONGE_SUB + "Redirect;";
    static final String SPONGE_MODIFY_CONSTANT = SPONGE_SUB + "ModifyConstant;";
    static final String SPONGE_ACCESSOR = SPONGE_PKG + "gen/Accessor;";
    static final String SPONGE_INVOKER = SPONGE_PKG + "gen/Invoker;";
    static final String SPONGE_CALLBACK_INFO =
            "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    static final String SPONGE_CALLBACK_INFO_RETURNABLE =
            "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;";
    static final String CALLBACK_INFO_RETURNABLE_DESC =
            "Lcom/mcchajian/rt/mixin/CallbackInfoReturnable;";

    /** Runtime CallbackInfo descriptor used for handler signature validation. */
    static final String CALLBACK_INFO_DESC = "Lcom/mcchajian/rt/mixin/CallbackInfo;";

    private MixinScanner() {
    }

    /** Scans a mixin class. */
    public static MixinInfo scan(String mixinFqn, byte[] classBytes, int defaultRequire) {
        return scan(mixinFqn, "<unknown>", classBytes, defaultRequire);
    }

    /** Scans a mixin class; {@code sourceEntry} is only used for diagnostics. */
    public static MixinInfo scan(String mixinFqn, String sourceEntry, byte[] classBytes, int defaultRequire) {
        return scan(mixinFqn, sourceEntry, classBytes, defaultRequire, null);
    }

    /**
     * 第 62 轮：带 refmap 成员映射（named -> 目标命名空间）的扫描。{@code refmap} 为 null /
     * 空时与旧行为一致；{@code method} 参数与 {@code @At(target=...)} 在解析时重映射。
     */
    public static MixinInfo scan(String mixinFqn, String sourceEntry, byte[] classBytes,
                                 int defaultRequire, Map<String, String> refmap) {
        if (classBytes == null || classBytes.length == 0) {
            throw new MixinException("mixin class " + mixinFqn + " has no bytecode");
        }
        Scan scan = new Scan(mixinFqn, sourceEntry, defaultRequire, refmap);
        try {
            new ClassReader(classBytes).accept(scan,
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (UnsupportedMixinFeatureException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MixinException("cannot scan mixin class " + mixinFqn + ": " + e, e);
        }
        return scan.result();
    }

    // ------------------------------------------------------------------ visitor

    private static final class Scan extends ClassVisitor {

        private final String mixinFqn;
        private final String sourceEntry;
        private final int defaultRequire;
        private final Map<String, String> refmap;

        private final List<String> targets = new ArrayList<String>();
        private final List<InjectSpec> injects = new ArrayList<InjectSpec>();
        private final List<ModifyVariableSpec> modifyVariables = new ArrayList<ModifyVariableSpec>();
        private final List<MixinInfo.ModifyArgSpec> modifyArgs = new ArrayList<MixinInfo.ModifyArgSpec>();
        private final List<MixinInfo.RedirectSpec> redirects = new ArrayList<MixinInfo.RedirectSpec>();
        private final List<MixinInfo.ModifyConstantSpec> modifyConstants = new ArrayList<MixinInfo.ModifyConstantSpec>();
        private final List<MixinInfo.ModifyReturnValueSpec> modifyReturnValues = new ArrayList<MixinInfo.ModifyReturnValueSpec>();
        private final List<ShadowMember> shadows = new ArrayList<ShadowMember>();
        private final List<MixinInfo.AccessorSpec> accessors = new ArrayList<MixinInfo.AccessorSpec>();
        private final List<MixinInfo.OverwriteSpec> overwrites =
                new ArrayList<MixinInfo.OverwriteSpec>();
        private final List<MixinInfo.UniqueMember> uniqueFields =
                new ArrayList<MixinInfo.UniqueMember>();
        private final List<MixinInfo.UniqueMember> uniqueMethods =
                new ArrayList<MixinInfo.UniqueMember>();
        /** 第 88 轮：Sponge 混入超出支持子集的单条注入规格，按规格跳过并记录（不拖垮整混入）。 */
        private final List<String> deferredSpecs = new ArrayList<String>();

        private Collector classMixin;
        private boolean spongeMixin;
        private boolean classInterface;
        private final List<String> classInterfaces = new ArrayList<String>();
        private MixinInfo result;

        Scan(String mixinFqn, String sourceEntry, int defaultRequire,
             Map<String, String> refmap) {
            super(Opcodes.ASM9);
            this.mixinFqn = mixinFqn;
            this.sourceEntry = sourceEntry;
            this.defaultRequire = defaultRequire;
            this.refmap = refmap;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                          String[] interfaces) {
            classInterface = (access & Opcodes.ACC_INTERFACE) != 0;
            // Real Mixin: every interface the mixin class implements is added to the target, so
            // `target instanceof ThatInterface` holds (Fabric GameRuleMixin -> RuleCategoryExtensions
            // is cast by GameRuleBuilder.build). Record them; MixinTransformer adds the edges.
            if (interfaces != null) {
                for (String iface : interfaces) {
                    if (iface != null && !iface.isEmpty()) {
                        classInterfaces.add(iface);
                    }
                }
            }
            super.visit(version, access, name, signature, superName, interfaces);
        }

        MixinInfo result() {
            if (result == null) {
                throw new MixinException("mixin class " + mixinFqn + " could not be scanned");
            }
            return result;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (DESC_MIXIN.equals(descriptor)) {
                classMixin = new Collector();
                return classMixin;
            }
            if (SPONGE_MIXIN.equals(descriptor)) {
                spongeMixin = true;
                classMixin = new Collector();
                return classMixin;
            }
            if (DESC_UNIQUE.equals(descriptor) || (SPONGE_PKG + "Unique;").equals(descriptor)) {
                // @Unique on the mixin class only marks members as mixin-private; it adds no
                // behaviour. Accept and ignore (it used to abort the whole mixin).
                return null;
            }
            if ((SPONGE_PKG + "Pseudo;").equals(descriptor)) {
                // 第 65 轮：@Pseudo 声明该 mixin 的目标模组可选；目标存在则正常应用，缺失仍按
                // 既有 target-missing 边界 tolerant skip。注解本身无字节码副作用。
                return null;
            }
            if (descriptor.startsWith(PKG) || descriptor.startsWith(SPONGE_PKG)) {
                throw unsupportedAnnotation(descriptor, "class " + mixinFqn);
            }
            return null;
        }

        @Override
        public FieldVisitor visitField(int access, final String name, final String descriptor,
                                       String signature, Object value) {
            return new FieldVisitor(Opcodes.ASM9) {
                private Collector shadow;
                private boolean uniqueField;

                @Override
                public AnnotationVisitor visitAnnotation(String annotationDesc, boolean visible) {
                    if (DESC_SHADOW.equals(annotationDesc) || SPONGE_SHADOW.equals(annotationDesc)) {
                        shadow = new Collector();
                        return shadow;
                    }
                    if ((SPONGE_PKG + "Final;").equals(annotationDesc)
                            || DESC_FINAL.equals(annotationDesc)) {
                        // @Final on a @Shadow field only asserts "do not write this field"; it adds
                        // no member. Accept and ignore (GlitchCore and 98 others use it).
                        return null;
                    }
                    if ((SPONGE_PKG + "Mutable;").equals(annotationDesc)) {
                        // @Mutable on a @Shadow field only permits writing a final target field.
                        // Generated shadow fields are already non-final and writable, so there is
                        // nothing to relax; accept and ignore instead of skipping the mixin
                        // (Fabric BlockEntityTypeMixin and bigglobe BlockEntityType_AddBlockHook
                        // were both dropped here).
                        return null;
                    }
                    if (SPONGE_DYNAMIC.equals(annotationDesc) || DESC_DYNAMIC.equals(annotationDesc)) {
                        return null;
                    }
                    if (DESC_UNIQUE.equals(annotationDesc)
                            || (SPONGE_PKG + "Unique;").equals(annotationDesc)) {
                        // @Unique declares a field that exists only in the mixin; nothing to apply
                        // to the target, but the mixin itself must not be dropped.
                        uniqueField = true;
                        return null;
                    }
                    if (annotationDesc.startsWith(PKG) || annotationDesc.startsWith(SPONGE_PKG)) {
                        throw unsupportedAnnotation(annotationDesc, "field " + mixinFqn + "#" + name);
                    }
                    return null;
                }

                @Override
                public void visitEnd() {
                    if (shadow != null) {
                        String location = "field " + mixinFqn + "#" + name;
                        requireEmptyPrefix(shadow.values(), location);
                        shadows.add(new ShadowMember(true, name, descriptor, access));
                    } else if (uniqueField) {
                        // @Unique field: exists only in the mixin, but @Overwrite/@Inject bodies
                        // reference it, so it must be merged into the target class.
                        uniqueFields.add(new MixinInfo.UniqueMember(name, descriptor, access));
                    }
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, final String name, final String descriptor,
                                         String signature, String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9) {
                private Collector inject;
                private Collector modifyVariable;
                private Collector modifyArg;
                private Collector redirect;
                private Collector modifyConstant;
                private Collector modifyReturnValue;
                private Collector shadow;
                private Collector accessor;
                private Collector invoker;
                private boolean mutable;
                private boolean overwrite;
                private boolean uniqueMethod;
                private final Map<Integer, List<AnnotationNode>> paramAnnotations =
                        new LinkedHashMap<Integer, List<AnnotationNode>>();

                @Override
                public AnnotationVisitor visitParameterAnnotation(int parameter, String descriptor,
                                                                  boolean visible) {
                    final AnnotationNode node = new AnnotationNode(descriptor);
                    List<AnnotationNode> list = paramAnnotations.get(Integer.valueOf(parameter));
                    if (list == null) {
                        list = new ArrayList<AnnotationNode>();
                        paramAnnotations.put(Integer.valueOf(parameter), list);
                    }
                    list.add(node);
                    return node;
                }

                @Override
                public AnnotationVisitor visitAnnotation(String annotationDesc, boolean visible) {
                    String location = "method " + mixinFqn + "#" + name + descriptor;
                    if (DESC_INJECT.equals(annotationDesc) || SPONGE_INJECT.equals(annotationDesc)) {
                        inject = new Collector();
                        return inject;
                    }
                    if (DESC_MODIFY_VARIABLE.equals(annotationDesc)
                            || SPONGE_MODIFY_VARIABLE.equals(annotationDesc)) {
                        modifyVariable = new Collector();
                        return modifyVariable;
                    }
                    if (DESC_MODIFY_ARG.equals(annotationDesc)
                            || SPONGE_MODIFY_ARG.equals(annotationDesc)) {
                        modifyArg = new Collector();
                        return modifyArg;
                    }
                    if (DESC_SHADOW.equals(annotationDesc) || SPONGE_SHADOW.equals(annotationDesc)) {
                        shadow = new Collector();
                        return shadow;
                    }
                    if ((SPONGE_PKG + "Mutable;").equals(annotationDesc)) {
                        mutable = true;
                        return null;
                    }
                    if ((SPONGE_PKG + "Final;").equals(annotationDesc)
                            || DESC_FINAL.equals(annotationDesc)) {
                        // 第 89 轮：@Final 在方法上只影响 @Shadow/@Overwrite 的 final 修饰语义；
                        // 我们的影子目标字段访问/访问器不写 final 标志，直接忽略该元注解，
                        // 不因此丢弃整个混入（CreativeModeTabAccessor/ServerWorldAccessor/
                        // TemptGoalMixin 的 @Final 方法/字段仍可正常扫描）。
                        return null;
                    }
                    if (DESC_ACCESSOR.equals(annotationDesc)
                            || SPONGE_ACCESSOR.equals(annotationDesc)) {
                        accessor = new Collector();
                        return accessor;
                    }
                    if (DESC_INVOKER.equals(annotationDesc)
                            || SPONGE_INVOKER.equals(annotationDesc)) {
                        invoker = new Collector();
                        return invoker;
                    }
                    if (DESC_REDIRECT.equals(annotationDesc)
                            || SPONGE_REDIRECT.equals(annotationDesc)) {
                        redirect = new Collector();
                        return redirect;
                    }
                    if (DESC_MODIFY_CONSTANT.equals(annotationDesc)
                            || SPONGE_MODIFY_CONSTANT.equals(annotationDesc)) {
                        modifyConstant = new Collector();
                        return modifyConstant;
                    }
                    if (DESC_MODIFY_RETURN_VALUE.equals(annotationDesc)
                            || EXTRAS_MODIFY_RETURN_VALUE.equals(annotationDesc)) {
                        modifyReturnValue = new Collector();
                        return modifyReturnValue;
                    }
                    if (DESC_OVERWRITE.equals(annotationDesc)
                            || (SPONGE_PKG + "Overwrite;").equals(annotationDesc)) {
                        // @Overwrite replaces the target body with this mixin method's body. The
                        // mixin class is compiled against the (intermediary) target, so its body is
                        // directly transplantable; record it for MixinTransformer.
                        overwrite = true;
                        return null;
                    }
                    if (SPONGE_DYNAMIC.equals(annotationDesc) || DESC_DYNAMIC.equals(annotationDesc)) {
                        // 第 81 轮：@Dynamic 仅说明该 handler 目标为合成 lambda/编译器生成
                        // 方法；扫描/注入语义与普通 handler 相同，忽略该元注解。
                        return null;
                    }
                    if (DESC_UNIQUE.equals(annotationDesc)
                            || (SPONGE_PKG + "Unique;").equals(annotationDesc)) {
                        // @Unique methods are mixin-private helpers. They are not applied to the
                        // target, but @Inject handlers may call them, so the mixin class must be
                        // kept (it is, as the handler holder) instead of aborting the mixin.
                        uniqueMethod = true;
                        return null;
                    }
                    if (DESC_MODIFY_CONSTANT.equals(annotationDesc)) {
                        throw new UnsupportedMixinFeatureException("@ModifyConstant", location,
                                "not implemented in v1 (supported injectors: @Inject, @ModifyVariable)");
                    }
                    if (annotationDesc.startsWith(PKG)) {
                        throw unsupportedAnnotation(annotationDesc, location);
                    }
                    // 真实 Sponge 注解：@Redirect/@Overwrite/@ModifyArg/@ModifyConstant/@Accessor/
                    // @Invoker/@Unique/@Final/... 均超出当前支持子集 → 抛可识别异常，由注册层
                    // 按"跳过该 mixin + 记录原因"处理（不阻塞模组加载）。
                    if (annotationDesc.startsWith(SPONGE_PKG)) {
                        throw unsupportedAnnotation(annotationDesc, location);
                    }
                    return null;
                }

                @Override
                public void visitEnd() {
                    String location = "method " + mixinFqn + "#" + name + descriptor;
                    if (shadow != null) {
                        requireEmptyPrefix(shadow.values(), location);
                        shadows.add(new ShadowMember(false, name, descriptor, access));
                    }
                    if (uniqueMethod && shadow == null && inject == null
                            && modifyVariable == null && modifyArg == null
                            && redirect == null && modifyConstant == null
                            && modifyReturnValue == null
                            && accessor == null && invoker == null) {
                        // @Unique method: helper merged into the target (referenced by @Overwrite
                        // or @Inject bodies). Constructors and static initialisers are never
                        // mergeable — a mixin <init> body cannot replace a target constructor.
                        if (!"<init>".equals(name) && !"<clinit>".equals(name)) {
                            uniqueMethods.add(new MixinInfo.UniqueMember(name, descriptor, access));
                        }
                    }
                    if (overwrite) {
                        // The mixin body replaces the target body verbatim; no handler injection.
                        if (inject != null || modifyVariable != null || modifyArg != null
                                || redirect != null || modifyConstant != null
                                || modifyReturnValue != null) {
                            throw new UnsupportedMixinFeatureException("@Overwrite", location,
                                    "a method cannot be both @Overwrite and an injector");
                        }
                        overwrites.add(new MixinInfo.OverwriteSpec(name, descriptor));
                    }
                    if (inject != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                inject.values(), "@Inject", location)) {
                            addOrDefer(injects, "@Inject", location,
                                    () -> buildInject(name, descriptor, mv, location));
                        }
                    }
                    if (modifyVariable != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                modifyVariable.values(), "@ModifyVariable", location)) {
                            addOrDefer(modifyVariables, "@ModifyVariable", location,
                                    () -> buildModifyVariable(name, descriptor, mv, location,
                                            paramAnnotations));
                        }
                    }
                    if (modifyArg != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                modifyArg.values(), "@ModifyArg", location)) {
                            addOrDefer(modifyArgs, "@ModifyArg", location,
                                    () -> buildModifyArg(name, descriptor, mv, location,
                                            paramAnnotations));
                        }
                    }
                    if (redirect != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                redirect.values(), "@Redirect", location)) {
                            addOrDefer(redirects, "@Redirect", location,
                                    () -> buildRedirect(name, descriptor, mv, location));
                        }
                    }
                    if (modifyConstant != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                modifyConstant.values(), "@ModifyConstant", location)) {
                            addOrDefer(modifyConstants, "@ModifyConstant", location,
                                    () -> buildModifyConstant(name, descriptor, mv, location));
                        }
                    }
                    if (modifyReturnValue != null) {
                        for (Map<String, Object> mv : expandMethodArrays(
                                modifyReturnValue.values(), "@ModifyReturnValue", location)) {
                            addOrDefer(modifyReturnValues, "@ModifyReturnValue", location,
                                    () -> buildModifyReturnValue(name, descriptor, mv, location));
                        }
                    }
                    if (mutable && (accessor == null || invoker != null || shadow != null
                            || inject != null || modifyVariable != null || modifyArg != null
                            || redirect != null || modifyConstant != null
                            || modifyReturnValue != null
                            || Type.getArgumentTypes(descriptor).length != 1
                            || Type.getReturnType(descriptor).getSort() != Type.VOID)) {
                        // 第 65 轮：@Mutable 同时支持静态 setter（走生成的 slot 镜像）与实例 setter
                        // （直接 putfield 到 shadow 类公开实例字段；必要时去掉 ACC_FINAL）。
                        throw new UnsupportedMixinFeatureException("@Mutable", location,
                                "@Mutable applies only to an accessor setter (one-arg void method)");
                    }
                    if (accessor != null && invoker != null) {
                        throw new UnsupportedMixinFeatureException("@Accessor + @Invoker", location,
                                "a method cannot be both an accessor and an invoker");
                    }
                    if (accessor != null) {
                        accessors.add(buildAccessor(name, descriptor, access, accessor.values(),
                                false, mutable, location));
                    }
                    if (invoker != null) {
                        accessors.add(buildAccessor(name, descriptor, access, invoker.values(),
                                true, false, location));
                    }
                }
            };
        }

        @Override
        public void visitEnd() {
            if (classMixin == null) {
                throw new MixinException("mixin class " + mixinFqn
                        + " has no @Mixin annotation (declared in " + sourceEntry + ")");
            }
            Map<String, Object> values = classMixin.values();
            int priority = intValue(values.get("priority"), 1000);
            if (priority != 1000 && !spongeMixin) {
                throw new UnsupportedMixinFeatureException("@Mixin.priority",
                        "class " + mixinFqn,
                        "only the default priority 1000 is supported in v1 (got " + priority
                                + "); mixin ordering is registration order");
            }
            collectTargets(values, targets, mixinFqn);
            if (targets.isEmpty()) {
                throw new MixinException("mixin class " + mixinFqn
                        + " declares no target class (@Mixin value/targets is empty)");
            }
            result = new MixinInfo(mixinFqn, sourceEntry, targets, injects, modifyVariables, shadows,
                    accessors, overwrites, uniqueFields, uniqueMethods, classInterfaces,
                    classInterface, spongeMixin, modifyArgs, redirects, modifyConstants,
                    modifyReturnValues, deferredSpecs);
        }

        /**
         * 第 88 轮：构建单条注入规格；Sponge 混入遇到未支持的特性（如 @At("INVOKE_ASSIGN")、
         * @ModifyVariable @At("INVOKE")、@Inject.locals、@At.args 等）时只跳过该规格并记录，
         * 不放弃同一混入中其它可支持的 handler/接口织入；自研注解混入保持严格失败。
         */
        private <T> void addOrDefer(final List<T> list, final String kind,
                                    final String location,
                                    final java.util.function.Supplier<T> builder) {
            try {
                list.add(builder.get());
            } catch (UnsupportedMixinFeatureException e) {
                if (!spongeMixin) {
                    throw e;
                }
                if (deferredSpecs.size() < 128) {
                    deferredSpecs.add(kind + " " + location + ": " + e.getMessage());
                }
            }
        }

        // -------------------------------------------------------------- builders

        private InjectSpec buildInject(String handlerName, String handlerDesc,
                                       Map<String, Object> values, String location) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@Inject", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            AtSpec atSpec = singleAt(values.get("at"), false, "@Inject.at", location);
            if (atSpec.target != null && refmap != null) {
                String remappedTarget = Refmap.remapAtTarget(refmap, atSpec.target);
                if (remappedTarget != null) {
                    atSpec = new AtSpec(atSpec.selector, remappedTarget, atSpec.ordinal,
                            atSpec.shift, atSpec.by, atSpec.opcode);
                }
            }
            String at = atSpec.selector;
            if (("INVOKE".equals(at) || "FIELD".equals(at))
                    && (atSpec.target == null || atSpec.target.isEmpty())) {
                throw new MixinException("@Inject @At(\"" + at + "\") requires target() at "
                        + location);
            }
            if ("TAIL".equals(at) && "<init>".equals(methodName)) {
                // 第 80 轮：<init> TAIL 允许——hook 插在构造器 RETURN 之前（此时 super()/this()
                // 已执行，this 已初始化；DirectInjectSupport 的 ALOAD 0 直接调用在此合法）。
                // <clinit> TAIL 自第 73 轮已支持（静态 handler + @Shadow 静态字段）。
            }
            boolean cancellable = boolValue(values.get("cancellable"), false);
            int require = intValue(values.get("require"), -1);
            int expect = intValue(values.get("expect"), -1);
            // 第 67 轮：locals 是单个 enum（LocalCapture.CAPTURE_FAILHARD 等），ASM 以
            // visitEnum 给出字符串；listOrSingle 统一处理后对任何非空/非 NONE 值给出可识别的
            // UnsupportedMixinFeatureException（旧 listValue 会抛通用 MixinException，被记录成
            // "cannot scan" 而看不出真实缺口）。
            List<Object> locals = listOrSingle(values.get("locals"));
            if (!locals.isEmpty()) {
                Object rawLocals = locals.get(0);
                String localsName = String.valueOf(rawLocals);
                if (!"CAPTURE_NONE".equals(localsName)) {
                    throw new UnsupportedMixinFeatureException("@Inject.locals", location,
                            "local capture is not implemented in v1 (got " + localsName + ")");
                }
            }
            validateInjectHandler(handlerDesc, location);
            int resolvedRequire = require >= 0 ? require : defaultRequire;
            if (expect >= 0 && resolvedRequire > expect) {
                throw new MixinException("@Inject at " + location
                        + ": require(" + resolvedRequire + ") > expect(" + expect + ")");
            }
            return new InjectSpec(handlerName, handlerDesc, methodName, methodDesc, at,
                    atSpec.target, atSpec.ordinal, atSpec.shift, atSpec.by, atSpec.opcode,
                    cancellable, resolvedRequire, expect);
        }

        private ModifyVariableSpec buildModifyVariable(String handlerName, String handlerDesc,
                                                       Map<String, Object> values, String location,
                                                       Map<Integer, List<AnnotationNode>> paramAnns) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@ModifyVariable", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            String at = singleAt(values.get("at"), true, "@ModifyVariable.at", location).selector;
            int index = intValue(values.get("index"), -1);
            int ordinal = intValue(values.get("ordinal"), -1);
            boolean argsOnly = boolValue(values.get("argsOnly"), false);
            boolean print = boolValue(values.get("print"), false);
            int require = intValue(values.get("require"), -1);
            if (print) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable.print", location,
                        "debug printing is not implemented in v1");
            }
            if (ordinal < -1) {
                throw new MixinException("@ModifyVariable.ordinal must be >= -1 at " + location
                        + " (got " + ordinal + ")");
            }
            if (index >= 0 && ordinal != -1) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable.ordinal", location,
                        "ordinal together with an explicit index() is ambiguous; v1 rejects it");
            }
            // 第 65 轮：index 缺省 (-1) 时在 HEAD 按 handler 参数类型从目标方法参数中选槽位
            // （at=HEAD 时已初始化的局部变量只有参数，argsOnly 语义等价；ordinal 选择第 N 个
            // 同类型参数；ordinal=-1 时仅唯一匹配可接受，由变换期校验）。
            // 第 79 轮：MixinExtras 多参 handler 的额外参数按 @Local/隐式实参捕获处理。
            List<SugarCapture> captures = parseModifyVariableCaptures(handlerDesc, paramAnns,
                    argsOnly, location);
            validateModifyVariableHandler(handlerDesc, captures, location);
            int resolvedRequire = require >= 0 ? require : defaultRequire;
            return new ModifyVariableSpec(handlerName, handlerDesc, methodName, methodDesc, at,
                    index, ordinal, argsOnly, resolvedRequire, captures);
        }

        private MixinInfo.AccessorSpec buildAccessor(String methodName, String methodDesc, int access,
                                                     Map<String, Object> values, boolean invoker, boolean mutable,
                                                     String location) {
            Object raw = values.get("value");
            if (raw != null && !(raw instanceof String)) {
                throw new MixinException((invoker ? "@Invoker" : "@Accessor")
                        + ".value must be a string at " + location);
            }
            String value = raw == null ? "" : ((String) raw).trim();
            boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
            Type methodType;
            try {
                methodType = Type.getMethodType(methodDesc);
            } catch (IllegalArgumentException e) {
                throw new MixinException("invalid accessor descriptor " + methodDesc + " at " + location);
            }
            Type[] args = methodType.getArgumentTypes();
            Type ret = methodType.getReturnType();
            if (!invoker) {
                boolean getter = args.length == 0 && ret.getSort() != Type.VOID;
                boolean setter = args.length == 1 && ret.getSort() == Type.VOID;
                if (!getter && !setter) {
                    throw new UnsupportedMixinFeatureException("@Accessor", location,
                            "accessor must be a no-arg non-void getter or a one-arg void setter, got "
                                    + methodDesc);
                }
            }
            boolean getter = !invoker && args.length == 0;
            String member = AccessorSupport.deriveMemberName(value, methodName, invoker, getter);
            return new MixinInfo.AccessorSpec(methodName, methodDesc, isStatic, invoker, mutable, value, member);
        }

        /** 第 60 轮：@At 选择器 + target/ordinal（INVOKE 注入点）。 */
        private static final class AtSpec {
            final String selector;
            final String target;
            final int ordinal;
            final String shift;
            final int by;
            final int opcode;

            AtSpec(final String selector, final String target, final int ordinal,
                   final String shift, final int by, final int opcode) {
                this.selector = selector;
                this.target = target;
                this.ordinal = ordinal;
                this.shift = shift;
                this.by = by;
                this.opcode = opcode;
            }
        }

        private static String shiftValue(Object raw) {
            if (raw == null) {
                return "BEFORE";
            }
            if (raw instanceof String[]) {
                final String[] arr = (String[]) raw;
                return arr.length == 0 ? "BEFORE" : arr[arr.length - 1].toUpperCase(Locale.ROOT);
            }
            if (raw instanceof List) {
                final List<?> list = (List<?>) raw;
                return list.isEmpty() ? "BEFORE" : String.valueOf(list.get(list.size() - 1))
                        .toUpperCase(Locale.ROOT);
            }
            final String s = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
            if ("0".equals(s)) {
                return "BEFORE";
            }
            if ("1".equals(s)) {
                return "AFTER";
            }
            return s;
        }

        private AtSpec singleAt(Object value, boolean headOnly, String what, String location) {
            List<Object> ats = listOrSingle(value);
            if (ats.isEmpty()) {
                throw new MixinException(what + " is required at " + location);
            }
            if (ats.size() != 1) {
                throw new UnsupportedMixinFeatureException(what, location,
                        "exactly one @At is supported in v1 (got " + ats.size() + ")");
            }
            Map<String, Object> at = annotationMap(ats.get(0), what, location);
            String selector = stringValue(at.get("value"));
            String target = stringValue(at.get("target"));
            if (target != null) {
                target = target.trim();
            }
            final boolean hasTarget = target != null && !target.isEmpty();
            if (selector == null || selector.isEmpty()) {
                // Mixin @At 的默认 value 是 INVOKE：@At(target = "...") 等价于
                // @At(value = "INVOKE", target = "...")。
                if (hasTarget) {
                    selector = "INVOKE";
                } else {
                    throw new MixinException(what + ": @At has no value() at " + location);
                }
            }
            int ordinal = intValue(at.get("ordinal"), -1);
            String shift = shiftValue(at.get("shift"));
            if (!"BEFORE".equals(shift) && !"AFTER".equals(shift) && !"BY".equals(shift)) {
                throw new UnsupportedMixinFeatureException(what + ".shift", location,
                        "@At.shift only supports BEFORE/AFTER/BY in v1 (got " + shift + ")");
            }
            int by = intValue(at.get("by"), 0);
            int opcode = intValue(at.get("opcode"), -1);
            List<Object> args = listValue(at.get("args"));
            if (!args.isEmpty()) {
                throw new UnsupportedMixinFeatureException(what + ".args", location,
                        "@At.args is not implemented in v1");
            }
            String upper = selector.toUpperCase(Locale.ROOT);
            if (!"HEAD".equals(upper) && !"RETURN".equals(upper) && !"TAIL".equals(upper)
                    && !"INVOKE".equals(upper) && !"FIELD".equals(upper)) {
                throw new UnsupportedMixinFeatureException("@At(\"" + selector + "\")", location,
                        "only @At(\"HEAD\"), @At(\"RETURN\"), @At(\"TAIL\"), "
                                + "@At(\"INVOKE\") and @At(\"FIELD\") are implemented in v1");
            }
            if (hasTarget && !"INVOKE".equals(upper) && !"FIELD".equals(upper)) {
                throw new UnsupportedMixinFeatureException(what + ".target", location,
                        "@At.target is only implemented for @At(\"INVOKE\") and "
                                + "@At(\"FIELD\") in v1 (got '" + target + "' for " + upper + ")");
            }
            if (ordinal < -1) {
                throw new MixinException(what + ".ordinal must be >= -1 at " + location
                        + " (got " + ordinal + ")");
            }
            if (ordinal != -1 && !"INVOKE".equals(upper) && !"RETURN".equals(upper)
                    && !"FIELD".equals(upper)) {
                // 第 68 轮：@At("RETURN", ordinal=N) 选择目标方法第 N 个 xRETURN 指令
                // （0 起；真实 Mixin 语义）。INVOKE/FIELD 的 ordinal 选第 N 个匹配指令。
                throw new UnsupportedMixinFeatureException(what + ".ordinal", location,
                        "@At.ordinal is only implemented for @At(\"INVOKE\"), @At(\"RETURN\") "
                                + "and @At(\"FIELD\") in v1 (got " + ordinal + " for " + upper + ")");
            }
            if (!"BEFORE".equals(shift) && !"INVOKE".equals(upper) && !"FIELD".equals(upper)) {
                throw new UnsupportedMixinFeatureException(what + ".shift", location,
                        "@At.shift=" + shift + " is only implemented for @At(\"INVOKE\") and "
                                + "@At(\"FIELD\") in v1 (got " + shift + " for " + upper + ")");
            }
            if (opcode >= 0 && !"FIELD".equals(upper)) {
                throw new UnsupportedMixinFeatureException(what + ".opcode", location,
                        "@At.opcode is only implemented for @At(\"FIELD\") in v1 (got "
                                + opcode + " for " + upper + ")");
            }
            if (opcode < -1) {
                throw new MixinException(what + ".opcode must be >= -1 at " + location
                        + " (got " + opcode + ")");
            }
            if (headOnly && !"HEAD".equals(upper)) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable @At(\"" + selector + "\")",
                        location, "only @At(\"HEAD\") is implemented for @ModifyVariable in v1");
            }
            if ("INVOKE".equals(upper) && !hasTarget) {
                throw new UnsupportedMixinFeatureException("@At(\"INVOKE\")", location,
                        "@At(\"INVOKE\") requires target() in v1");
            }
            if ("FIELD".equals(upper) && !hasTarget) {
                throw new UnsupportedMixinFeatureException("@At(\"FIELD\")", location,
                        "@At(\"FIELD\") requires target() in v1");
            }
            return new AtSpec(upper, hasTarget ? target : null, ordinal, shift, by, opcode);
        }

        /**
         * 第 70 轮：MixinExtras {@code @ModifyReturnValue(method=..., at=@At("RETURN"|"TAIL"))}。
         * handler 首参为原返回值类型、返回同类型（引用类型可为 Object）；后续参数在变换期
         * 校验为目标方法实参前缀（按顺序、精确类型或 Object）。MixinExtras @Local/@Share
         * 多参 handler 会在变换期按签名不匹配 tolerant skip。
         */
        private MixinInfo.ModifyReturnValueSpec buildModifyReturnValue(String handlerName,
                                                                      String handlerDesc,
                                                                      Map<String, Object> values,
                                                                      String location) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@ModifyReturnValue", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            String at = "RETURN";
            int ordinal = -1;
            Object rawAt = values.get("at");
            if (rawAt != null) {
                List<Object> ats = listOrSingle(rawAt);
                if (!ats.isEmpty()) {
                    AtSpec atSpec = singleAt(rawAt, false, "@ModifyReturnValue.at", location);
                    if (atSpec.target != null && !atSpec.target.isEmpty()) {
                        throw new UnsupportedMixinFeatureException("@ModifyReturnValue.at.target",
                                location, "@At.target is not supported for @ModifyReturnValue");
                    }
                    if (!"RETURN".equals(atSpec.selector) && !"TAIL".equals(atSpec.selector)) {
                        throw new UnsupportedMixinFeatureException("@ModifyReturnValue.at", location,
                                "only @At(\"RETURN\") and @At(\"TAIL\") are implemented for "
                                        + "@ModifyReturnValue in v1 (got " + atSpec.selector + ")");
                    }
                    if (atSpec.ordinal != -1 && !"RETURN".equals(atSpec.selector)) {
                        throw new UnsupportedMixinFeatureException("@ModifyReturnValue.at.ordinal",
                                location, "@At.ordinal is only supported with @At(\"RETURN\") for "
                                        + "@ModifyReturnValue (got " + atSpec.ordinal + " for "
                                        + atSpec.selector + ")");
                    }
                    at = atSpec.selector;
                    ordinal = atSpec.ordinal;
                }
            }
            final Type[] hargs = Type.getArgumentTypes(handlerDesc);
            final Type hret = Type.getReturnType(handlerDesc);
            if (hargs.length < 1) {
                throw new UnsupportedMixinFeatureException("@ModifyReturnValue handler signature",
                        location, "handler must take the original return value as first parameter: "
                                + handlerDesc);
            }
            if (hret.getSort() == Type.VOID) {
                throw new UnsupportedMixinFeatureException("@ModifyReturnValue handler signature",
                        location, "handler must return the modified value: " + handlerDesc);
            }
            final Type first = hargs[0];
            final boolean firstPrim = first.getSort() != Type.OBJECT && first.getSort() != Type.ARRAY;
            if (firstPrim) {
                if (!hret.getDescriptor().equals(first.getDescriptor())) {
                    throw new UnsupportedMixinFeatureException("@ModifyReturnValue handler signature",
                            location, "primitive handler first parameter " + first.getDescriptor()
                                    + " must equal its return type " + hret.getDescriptor());
                }
            } else if (!hret.getDescriptor().equals(first.getDescriptor())
                    && !"Ljava/lang/Object;".equals(hret.getDescriptor())
                    && !"Ljava/lang/Object;".equals(first.getDescriptor())) {
                throw new UnsupportedMixinFeatureException("@ModifyReturnValue handler signature",
                        location, "reference handler first parameter " + first.getDescriptor()
                                + " and return type " + hret.getDescriptor()
                                + " must match (or one may be Object)");
            }
            final int require = intValue(values.get("require"), -1);
            final int expect = intValue(values.get("expect"), -1);
            final int resolvedRequire = require >= 0 ? require : defaultRequire;
            if (expect >= 0 && resolvedRequire > expect) {
                throw new MixinException("@ModifyReturnValue at " + location + ": require("
                        + resolvedRequire + ") > expect(" + expect + ")");
            }
            return new MixinInfo.ModifyReturnValueSpec(handlerName, handlerDesc, methodName,
                    methodDesc, at, ordinal, resolvedRequire, expect);
        }

        /**
         * 第 66 轮：{@code @ModifyConstant(method=..., constant=@Constant(intValue=...))}。
         * 常量类型 int/long/float/double/String/Class 六选一；可选 at 仅接受 HEAD/缺省。
         * handler 首参为常量值类型（引用类型可为 Object），返回同类型或 Object；后续参数在
         * 变换期校验为「目标方法实参前缀 (+ 可选 CallbackInfo)」。
         */
        private MixinInfo.ModifyConstantSpec buildModifyConstant(String handlerName,
                                                                 String handlerDesc,
                                                                 Map<String, Object> values,
                                                                 String location) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@ModifyConstant", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            List<Object> constants = listOrSingle(values.get("constant"));
            if (constants.size() != 1) {
                throw new UnsupportedMixinFeatureException("@ModifyConstant.constant", location,
                        "exactly one @Constant selector is supported in v1 (got "
                                + constants.size() + ")");
            }
            Map<String, Object> c = annotationMap(constants.get(0), "@ModifyConstant.constant",
                    location);
            final int kind;
            final Object value;
            if (c.containsKey("intValue")) {
                kind = 0;
                value = c.get("intValue");
            } else if (c.containsKey("longValue")) {
                kind = 1;
                value = c.get("longValue");
            } else if (c.containsKey("floatValue")) {
                kind = 2;
                value = c.get("floatValue");
            } else if (c.containsKey("doubleValue")) {
                kind = 3;
                value = c.get("doubleValue");
            } else if (c.containsKey("stringValue")) {
                kind = 4;
                value = c.get("stringValue");
            } else if (c.containsKey("classValue")) {
                kind = 5;
                value = c.get("classValue");
            } else {
                throw new UnsupportedMixinFeatureException("@Constant", location,
                        "supported selectors: intValue/longValue/floatValue/doubleValue/"
                                + "stringValue/classValue (got " + c.keySet() + ")");
            }
            Object rawAt = values.get("at");
            if (rawAt != null) {
                List<Object> ats = listOrSingle(rawAt);
                if (!ats.isEmpty()) {
                    AtSpec atSpec = singleAt(rawAt, false, "@ModifyConstant.at", location);
                    if (!"HEAD".equals(atSpec.selector)) {
                        throw new UnsupportedMixinFeatureException("@ModifyConstant.at", location,
                                "only HEAD (or no at) is implemented in v1 (got "
                                        + atSpec.selector + ")");
                    }
                    if (atSpec.target != null && !atSpec.target.isEmpty()) {
                        throw new UnsupportedMixinFeatureException("@ModifyConstant.at.target",
                                location, "target selectors are not supported with @ModifyConstant");
                    }
                }
            }
            final String expected = kind == 0 ? "I" : kind == 1 ? "J" : kind == 2 ? "F"
                    : kind == 3 ? "D" : kind == 4 ? "Ljava/lang/String;" : "Ljava/lang/Class;";
            final Type[] hargs = Type.getArgumentTypes(handlerDesc);
            final Type hret = Type.getReturnType(handlerDesc);
            if (hargs.length < 1) {
                throw new UnsupportedMixinFeatureException("@ModifyConstant handler signature",
                        location, "handler must take the constant value as first parameter: "
                                + handlerDesc);
            }
            final String first = hargs[0].getDescriptor();
            final boolean firstOk = first.equals(expected)
                    || ((kind >= 4) && "Ljava/lang/Object;".equals(first));
            if (!firstOk) {
                throw new UnsupportedMixinFeatureException("@ModifyConstant handler signature",
                        location, "first parameter " + first + " must match constant type "
                                + expected + " (handler " + handlerDesc + ")");
            }
            if (!hret.getDescriptor().equals(expected) && !"Ljava/lang/Object;".equals(hret.getDescriptor())) {
                throw new UnsupportedMixinFeatureException("@ModifyConstant handler signature",
                        location, "handler return " + hret.getDescriptor()
                                + " must match constant type " + expected
                                + " (or Object; handler " + handlerDesc + ")");
            }
            final int ordinal = intValue(values.get("ordinal"), -1);
            if (ordinal < -1) {
                throw new MixinException("@ModifyConstant.ordinal must be >= -1 at " + location
                        + " (got " + ordinal + ")");
            }
            final int require = intValue(values.get("require"), -1);
            final int expect = intValue(values.get("expect"), -1);
            final int resolvedRequire = require >= 0 ? require : defaultRequire;
            if (expect >= 0 && resolvedRequire > expect) {
                throw new MixinException("@ModifyConstant at " + location + ": require("
                        + resolvedRequire + ") > expect(" + expect + ")");
            }
            return new MixinInfo.ModifyConstantSpec(handlerName, handlerDesc, methodName,
                    methodDesc, kind, value, ordinal, resolvedRequire, expect);
        }

        /**
         * 第 64 轮：{@code @Redirect(method=..., at=@At(value="INVOKE", target=...))}。
         * 只支持 INVOKE 调用点；handler 形参/返回类型在变换期按被调用方法校验
         * （receiver + 实参，返回调用返回类型；void 调用对应 void handler）。
         */
        private MixinInfo.RedirectSpec buildRedirect(String handlerName, String handlerDesc,
                                                     Map<String, Object> values, String location) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@Redirect", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            AtSpec atSpec = singleAt(values.get("at"), false, "@Redirect.at", location);
            if (atSpec.target != null && refmap != null) {
                String remappedTarget = Refmap.remapAtTarget(refmap, atSpec.target);
                if (remappedTarget != null) {
                    atSpec = new AtSpec(atSpec.selector, remappedTarget, atSpec.ordinal,
                            atSpec.shift, atSpec.by, atSpec.opcode);
                }
            }
            if (!"INVOKE".equals(atSpec.selector)) {
                throw new UnsupportedMixinFeatureException("@Redirect.at", location,
                        "only @At(\"INVOKE\") is implemented for @Redirect in v1 (got "
                                + atSpec.selector + ")");
            }
            if (!"BEFORE".equals(atSpec.shift)) {
                throw new UnsupportedMixinFeatureException("@Redirect.at.shift", location,
                        "@At.shift=AFTER is not implemented for @Redirect in v1");
            }
            if (atSpec.target == null || atSpec.target.isEmpty()) {
                throw new UnsupportedMixinFeatureException("@Redirect.at", location,
                        "@At(\"INVOKE\") requires target() for @Redirect in v1");
            }
            final int require = intValue(values.get("require"), -1);
            final int expect = intValue(values.get("expect"), -1);
            final int resolvedRequire = require >= 0 ? require : defaultRequire;
            if (expect >= 0 && resolvedRequire > expect) {
                throw new MixinException("@Redirect at " + location
                        + ": require(" + resolvedRequire + ") > expect(" + expect + ")");
            }
            return new MixinInfo.RedirectSpec(handlerName, handlerDesc, methodName, methodDesc,
                    atSpec.target, atSpec.ordinal, resolvedRequire, expect);
        }

        /**
         * 第 63 轮：{@code @ModifyArg(method=..., at=@At(value="INVOKE", target=...), index=N)}。
         * 只支持 INVOKE 调用点（target 必填、可选 ordinal）；handler 形态
         * {@code (arg[, CallbackInfo]) -> arg}（arg 类型在变换期按被调用方法 index 处实参校验）。
         */
        private MixinInfo.ModifyArgSpec buildModifyArg(String handlerName, String handlerDesc,
                                                       Map<String, Object> values, String location,
                                                       Map<Integer, List<AnnotationNode>> paramAnns) {
            String[] methodRef = methodAndDesc(values.get("method"), values.get("desc"),
                    "@ModifyArg", location);
            String methodName = methodRef[0];
            String methodDesc = methodRef[1];
            if (refmap != null) {
                String[] remapped = Refmap.remapMethod(refmap, methodName, methodDesc);
                if (remapped != null) {
                    methodName = remapped[0];
                    methodDesc = remapped[1];
                }
            }
            AtSpec atSpec = singleAt(values.get("at"), false, "@ModifyArg.at", location);
            if (atSpec.target != null && refmap != null) {
                String remappedTarget = Refmap.remapAtTarget(refmap, atSpec.target);
                if (remappedTarget != null) {
                    atSpec = new AtSpec(atSpec.selector, remappedTarget, atSpec.ordinal,
                            atSpec.shift, atSpec.by, atSpec.opcode);
                }
            }
            if (!"INVOKE".equals(atSpec.selector)) {
                throw new UnsupportedMixinFeatureException("@ModifyArg.at", location,
                        "only @At(\"INVOKE\") is implemented for @ModifyArg in v1 (got "
                                + atSpec.selector + ")");
            }
            if (!"BEFORE".equals(atSpec.shift)) {
                throw new UnsupportedMixinFeatureException("@ModifyArg.at.shift", location,
                        "@At.shift=AFTER is not implemented for @ModifyArg in v1");
            }
            if (atSpec.target == null || atSpec.target.isEmpty()) {
                throw new UnsupportedMixinFeatureException("@ModifyArg.at", location,
                        "@At(\"INVOKE\") requires target() for @ModifyArg in v1");
            }
            final int index = intValue(values.get("index"), 0);
            if (index < 0) {
                throw new MixinException("@ModifyArg.index must be >= 0 at " + location
                        + " (got " + index + ")");
            }
            final int require = intValue(values.get("require"), -1);
            final int expect = intValue(values.get("expect"), -1);
            List<SugarCapture> captures = parseModifyArgCaptures(handlerDesc, paramAnns, location);
            validateModifyArgHandler(handlerDesc, captures, location);
            final int resolvedRequire = require >= 0 ? require : defaultRequire;
            if (expect >= 0 && resolvedRequire > expect) {
                throw new MixinException("@ModifyArg at " + location
                        + ": require(" + resolvedRequire + ") > expect(" + expect + ")");
            }
            return new MixinInfo.ModifyArgSpec(handlerName, handlerDesc, methodName, methodDesc,
                    atSpec.target, atSpec.ordinal, index, resolvedRequire, expect, captures);
        }

        private List<SugarCapture> parseModifyArgCaptures(String handlerDesc,
                                                          Map<Integer, List<AnnotationNode>> paramAnns,
                                                          String location) {
            final Type[] args = Type.getArgumentTypes(handlerDesc);
            final List<SugarCapture> captures = new ArrayList<SugarCapture>();
            int valueCount = 0;
            int callbacks = 0;
            for (int j = 0; j < args.length; j++) {
                final Type arg = args[j];
                final String d = arg.getDescriptor();
                if (CALLBACK_INFO_DESC.equals(d) || SPONGE_CALLBACK_INFO.equals(d)) {
                    ++callbacks;
                    continue;
                }
                if (SPONGE_CALLBACK_INFO_RETURNABLE.equals(d)
                        || CALLBACK_INFO_RETURNABLE_DESC.equals(d)) {
                    throw new UnsupportedMixinFeatureException("@ModifyArg CallbackInfoReturnable",
                            location, "CallbackInfoReturnable is not supported for @ModifyArg in v1");
                }
                if (isExtrasRefType(arg)) {
                    throw new UnsupportedMixinFeatureException("@ModifyArg @Share/LocalRef",
                            location, "MixinExtras @Share/LocalRef sugar is not implemented in v1: "
                                    + handlerDesc);
                }
                final AnnotationNode share = paramAnnotation(paramAnns, j, EXTRAS_SHARE);
                if (share != null) {
                    throw new UnsupportedMixinFeatureException("@ModifyArg @Share",
                            location, "MixinExtras @Share/LocalRef sugar is not implemented in v1: "
                                    + handlerDesc);
                }
                final AnnotationNode local = paramAnnotation(paramAnns, j, EXTRAS_LOCAL);
                if (local != null) {
                    captures.add(localCapture(j, local));
                    continue;
                }
                ++valueCount;
            }
            if (callbacks > 1 || valueCount != 1) {
                throw new UnsupportedMixinFeatureException("@ModifyArg handler signature", location,
                        "v1 supports (arg[, @Local(...) captures...][, CallbackInfo]) -> arg; got "
                                + handlerDesc);
            }
            return captures;
        }

        private void validateModifyArgHandler(String handlerDesc, List<SugarCapture> captures,
                                              String location) {
            if (Type.getReturnType(handlerDesc).getSort() == Type.VOID) {
                throw new UnsupportedMixinFeatureException("@ModifyArg handler signature", location,
                        "handler must return the replacement argument value (got void): "
                                + handlerDesc);
            }
        }

        private List<SugarCapture> parseModifyVariableCaptures(
                String handlerDesc, Map<Integer, List<AnnotationNode>> paramAnns,
                boolean argsOnly, String location) {
            final Type[] args = Type.getArgumentTypes(handlerDesc);
            if (args.length < 1) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable handler signature",
                        location, "handler needs at least the value parameter: " + handlerDesc);
            }
            final String first = args[0].getDescriptor();
            if (CALLBACK_INFO_DESC.equals(first) || SPONGE_CALLBACK_INFO.equals(first)
                    || SPONGE_CALLBACK_INFO_RETURNABLE.equals(first)
                    || CALLBACK_INFO_RETURNABLE_DESC.equals(first)
                    || isExtrasRefType(args[0])
                    || paramAnnotation(paramAnns, 0, EXTRAS_LOCAL) != null
                    || paramAnnotation(paramAnns, 0, EXTRAS_SHARE) != null) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable handler signature",
                        location, "value parameter must be the first plain parameter: "
                                + handlerDesc);
            }
            final List<SugarCapture> captures = new ArrayList<SugarCapture>();
            int callbacks = 0;
            for (int j = 1; j < args.length; j++) {
                final Type arg = args[j];
                final String d = arg.getDescriptor();
                if (CALLBACK_INFO_DESC.equals(d) || SPONGE_CALLBACK_INFO.equals(d)) {
                    ++callbacks;
                    continue;
                }
                if (SPONGE_CALLBACK_INFO_RETURNABLE.equals(d)
                        || CALLBACK_INFO_RETURNABLE_DESC.equals(d)) {
                    throw new UnsupportedMixinFeatureException("@ModifyVariable CallbackInfoReturnable",
                            location, "CallbackInfoReturnable is not supported for @ModifyVariable");
                }
                if (isExtrasRefType(arg) || paramAnnotation(paramAnns, j, EXTRAS_SHARE) != null) {
                    throw new UnsupportedMixinFeatureException("@ModifyVariable @Share/LocalRef",
                            location, "MixinExtras @Share/LocalRef sugar is not implemented in v1: "
                                    + handlerDesc);
                }
                final AnnotationNode local = paramAnnotation(paramAnns, j, EXTRAS_LOCAL);
                if (local != null) {
                    captures.add(localCapture(j, local));
                } else {
                    // 第 79 轮：@ModifyVariable(argsOnly=true) 的额外无注解参数是 MixinExtras
                    // 隐式实参捕获（HEAD 注入点下局部变量只可能是目标实参或 this）。
                    captures.add(new SugarCapture(j, SugarCapture.KIND_IMPLICIT, argsOnly, -1, -1));
                }
            }
            if (callbacks > 1) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable handler signature",
                        location, "multiple CallbackInfo parameters in " + handlerDesc);
            }
            return captures;
        }

        private static AnnotationNode paramAnnotation(Map<Integer, List<AnnotationNode>> anns,
                                                      int index, String desc) {
            final List<AnnotationNode> list = anns == null ? null : anns.get(Integer.valueOf(index));
            if (list == null) {
                return null;
            }
            for (AnnotationNode node : list) {
                if (desc.equals(node.desc)) {
                    return node;
                }
            }
            return null;
        }

        private static Object annotationValue(AnnotationNode node, String key) {
            if (node == null || node.values == null) {
                return null;
            }
            for (int i = 0; i + 1 < node.values.size(); i += 2) {
                if (key.equals(node.values.get(i))) {
                    return node.values.get(i + 1);
                }
            }
            return null;
        }

        private static SugarCapture localCapture(int handlerIndex, AnnotationNode local) {
            final boolean argsOnly = boolValue(annotationValue(local, "argsOnly"), false);
            final int index = intValue(annotationValue(local, "index"), -1);
            final int ordinal = intValue(annotationValue(local, "ordinal"), -1);
            return new SugarCapture(handlerIndex, SugarCapture.KIND_LOCAL, argsOnly, index, ordinal);
        }

        private static boolean isExtrasRefType(Type type) {
            return type.getSort() == Type.OBJECT
                    && type.getInternalName().startsWith(EXTRAS_REF_PACKAGE);
        }

        /**
         * 解析 {@code method}/{@code desc}：兼容 Mixin 的三种写法——{@code method="foo"} +
         * {@code desc="()V"}、{@code method="foo()V"}（Sponge 常见内联描述符）、
         * {@code method="*"}（任意方法，可再按 desc 过滤）。
         */
        /**
         * 第 82 轮：Mixin 的 {@code method} 支持数组（多个目标方法共享同一 handler 与注入点），
         * {@code desc} 可为单值或与 method 平行的数组。这里把一条注解展开成 N 份单方法
         * 值表，后续仍走单方法构建/校验；单元素数组/单字符串保持零开销原路径。
         */
        private List<Map<String, Object>> expandMethodArrays(final Map<String, Object> values,
                                                             final String what,
                                                             final String location) {
            final Object methodValue = values.get("method");
            if (!(methodValue instanceof List)) {
                return java.util.Collections.singletonList(values);
            }
            final List<Object> methods = listOrSingle(methodValue);
            if (methods.size() <= 1) {
                return java.util.Collections.singletonList(values);
            }
            final Object descValue = values.get("desc");
            final List<Object> descs = listOrSingle(descValue);
            if (!descs.isEmpty() && descs.size() != 1 && descs.size() != methods.size()) {
                throw new MixinException(what + ".desc array length " + descs.size()
                        + " does not match method array length " + methods.size()
                        + " at " + location);
            }
            final List<Map<String, Object>> expanded = new ArrayList<Map<String, Object>>(methods.size());
            for (int i = 0; i < methods.size(); i++) {
                final Map<String, Object> copy = new LinkedHashMap<String, Object>(values);
                copy.put("method", methods.get(i));
                if (descs.size() == methods.size()) {
                    copy.put("desc", descs.get(i));
                } else if (descs.size() == 1) {
                    copy.put("desc", descs.get(0));
                }
                expanded.add(copy);
            }
            return expanded;
        }

        private String[] methodAndDesc(Object methodValue, Object descValue, String what,
                                       String location) {
            List<Object> methods = listOrSingle(methodValue);
            if (methods.isEmpty()) {
                throw new MixinException(what + ".method is required at " + location);
            }
            if (methods.size() != 1) {
                throw new UnsupportedMixinFeatureException(what + ".method", location,
                        "v1 supports exactly one target method name (got " + methods.size() + ")");
            }
            String token = stringValue(methods.get(0));
            if (token == null || token.isEmpty()) {
                throw new MixinException(what + ".method: empty method name at " + location);
            }
            String name = token;
            String inlineDesc = "";
            int paren = token.indexOf('(');
            if (paren >= 0) {
                name = token.substring(0, paren).trim();
                inlineDesc = token.substring(paren);
                try {
                    Type.getMethodType(inlineDesc);
                } catch (IllegalArgumentException e) {
                    throw new MixinException(what + ".method: invalid inline descriptor '" + token
                            + "' at " + location);
                }
            }
            if (name.isEmpty()) {
                throw new MixinException(what + ".method: empty method name at " + location);
            }
            if (name.indexOf('*') >= 0 && !"*".equals(name)) {
                // 第 68 轮：支持单个尾部前缀通配（"apply*" 匹配所有以 apply 开头的方法名）。
                // 其它部分通配（"<init>*"、多个 '*'、中间 '*'）仍明确拒绝。
                final boolean trailingPrefix = name.length() > 1 && name.endsWith("*")
                        && name.indexOf('*') == name.length() - 1;
                if (!trailingPrefix) {
                    throw new UnsupportedMixinFeatureException(what + ".method(\"" + token + "\")",
                            location, "only exact, '*' or trailing prefix* method patterns are "
                                    + "implemented in v1");
                }
            }
            String explicit = singleDescriptor(descValue, what + ".desc", location);
            if (!inlineDesc.isEmpty() && !explicit.isEmpty() && !inlineDesc.equals(explicit)) {
                throw new UnsupportedMixinFeatureException(what + ".method(\"" + token + "\")", location,
                        "inline descriptor conflicts with explicit desc()");
            }
            return new String[] {name, inlineDesc.isEmpty() ? explicit : inlineDesc};
        }

        private String singleDescriptor(Object value, String what, String location) {
            List<Object> descs = listOrSingle(value);
            if (descs.isEmpty()) {
                return "";
            }
            if (descs.size() != 1) {
                throw new UnsupportedMixinFeatureException(what, location,
                        "v1 supports at most one target descriptor (got " + descs.size() + ")");
            }
            String descriptor = stringValue(descs.get(0));
            if (descriptor == null || descriptor.isEmpty()) {
                return "";
            }
            try {
                Type.getMethodType(descriptor);
            } catch (IllegalArgumentException e) {
                throw new MixinException(what + ": invalid JVM method descriptor '" + descriptor
                        + "' at " + location);
            }
            return descriptor;
        }

        private void validateInjectHandler(String handlerDesc, String location) {
            Type methodType = Type.getMethodType(handlerDesc);
            if (methodType.getReturnType().getSort() != Type.VOID) {
                throw new UnsupportedMixinFeatureException("@Inject handler return type", location,
                        "handler must return void, got " + handlerDesc);
            }
            Type[] args = methodType.getArgumentTypes();
            if (args.length == 0) {
                return;
            }
            if (args.length == 0) {
                return;
            }
            // 第 57 轮：允许「目标方法实参前缀 + 一个 CallbackInfo」的 handler（CallbackInfo 可在
            // 任意位置）；第 58 轮：CallbackInfoReturnable（自研或 Sponge）同形，用于返回值改写。
            // 参数类型/个数/返回值类型在变换期按目标方法描述符校验（不匹配则按既有跳过策略）。
            int callbackCount = 0;
            int targetArgCount = 0;
            for (final Type arg : args) {
                final String desc = arg.getDescriptor();
                if (CALLBACK_INFO_DESC.equals(desc) || SPONGE_CALLBACK_INFO.equals(desc)
                        || SPONGE_CALLBACK_INFO_RETURNABLE.equals(desc)
                        || CALLBACK_INFO_RETURNABLE_DESC.equals(desc)) {
                    ++callbackCount;
                } else {
                    ++targetArgCount;
                }
            }
            if (callbackCount == 1) {
                return;  // 纯 CallbackInfo/CIR 或 目标实参前缀 + 回调；变换期校验
            }
            if (callbackCount > 1) {
                throw new UnsupportedMixinFeatureException("@Inject handler signature", location,
                        "handler declares " + callbackCount + " CallbackInfo/CIR parameters; "
                                + "expected at most one: " + handlerDesc);
            }
            throw new UnsupportedMixinFeatureException("@Inject handler signature", location,
                    "v1 supports ()V, (CallbackInfo)V, (CallbackInfoReturnable)V, or (target args...,"
                            + " CallbackInfo/CallbackInfoReturnable)V; handler with "
                            + targetArgCount + " argument(s) and no callback: " + handlerDesc);
        }

        private void validateModifyVariableHandler(String handlerDesc,
                                                    List<SugarCapture> captures,
                                                    String location) {
            if (Type.getReturnType(handlerDesc).getSort() == Type.VOID) {
                throw new UnsupportedMixinFeatureException("@ModifyVariable handler return type", location,
                        "handler must return the modified value, got " + handlerDesc);
            }
        }

        private void requireEmptyPrefix(Map<String, Object> values, String location) {
            String prefix = stringValue(values.get("prefix"));
            if (prefix != null && !prefix.isEmpty()) {
                throw new UnsupportedMixinFeatureException("@Shadow.prefix", location,
                        "accessor-prefix shadows are not implemented in v1 (got '" + prefix + "')");
            }
        }

        private void collectTargets(Map<String, Object> values, List<String> out, String location) {
            for (Object item : listValue(values.get("value"))) {
                if (!(item instanceof Type)) {
                    throw new MixinException("@Mixin.value at class " + location
                            + " must contain class literals");
                }
                Type type = (Type) item;
                if (type.getSort() != Type.OBJECT) {
                    throw new MixinException("@Mixin.value at class " + location
                            + " must be a plain class, got " + type);
                }
                addTarget(out, type.getInternalName(), location);
            }
            for (Object item : listValue(values.get("targets"))) {
                String text = stringValue(item);
                if (text == null || text.trim().isEmpty()) {
                    throw new MixinException("@Mixin.targets at class " + location
                            + " contains an empty target name");
                }
                addTarget(out, toInternalName(text.trim()), location);
            }
        }

        private void addTarget(List<String> out, String internalName, String location) {
            if (internalName.isEmpty() || internalName.charAt(0) == '[') {
                throw new MixinException("@Mixin target at class " + location
                        + " must be a class, got '" + internalName + "'");
            }
            if (!out.contains(internalName)) {
                out.add(internalName);
            }
        }

        private static String toInternalName(String name) {
            return name.replace('.', '/');
        }

        private UnsupportedMixinFeatureException unsupportedAnnotation(String descriptor, String location) {
            String shortName = descriptor;
            int start = shortName.lastIndexOf('/');
            if (start >= 0) {
                shortName = shortName.substring(start + 1);
            }
            if (shortName.endsWith(";")) {
                shortName = shortName.substring(0, shortName.length() - 1);
            }
            return new UnsupportedMixinFeatureException("@" + shortName, location,
                    "annotation is not implemented in v1 (supported: @Mixin, @Inject, @At, @ModifyVariable, @Shadow)");
        }
    }

    // ------------------------------------------------------------------ annotation values

    /** Generic annotation value collector. */
    private static final class Collector extends AnnotationVisitor {

        private final Map<String, Object> values = new LinkedHashMap<String, Object>();

        Collector() {
            super(Opcodes.ASM9);
        }

        Map<String, Object> values() {
            return values;
        }

        @Override
        public void visit(String name, Object value) {
            values.put(name, value);
        }

        @Override
        public void visitEnum(String name, String descriptor, String value) {
            values.put(name, value);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String name, String descriptor) {
            Collector child = new Collector();
            values.put(name, child);
            return child;
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            final List<Object> list = new ArrayList<Object>();
            values.put(name, list);
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(String elementName, Object value) {
                    list.add(value);
                }

                @Override
                public void visitEnum(String elementName, String descriptor, String value) {
                    list.add(value);
                }

                @Override
                public AnnotationVisitor visitAnnotation(String elementName, String descriptor) {
                    Collector child = new Collector();
                    list.add(child);
                    return child;
                }
            };
        }
    }

    private static Map<String, Object> annotationMap(Object value, String what, String location) {
        if (value instanceof Collector) {
            return ((Collector) value).values();
        }
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            return map;
        }
        throw new MixinException(what + ": malformed nested annotation at " + location);
    }

    /** 类数组注解值：ASM 对单值/数组的访问方式不同（{@code visitAnnotation} vs {@code visitArray}）。 */
    private static List<Object> listOrSingle(Object value) {
        if (value == null) {
            return new ArrayList<Object>(0);
        }
        if (value instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) value;
            return list;
        }
        List<Object> single = new ArrayList<Object>(1);
        single.add(value);
        return single;
    }

    private static List<Object> listValue(Object value) {
        if (value == null) {
            return new ArrayList<Object>(0);
        }
        if (!(value instanceof List)) {
            throw new MixinException("annotation value is not an array: " + value);
        }
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) value;
        return list;
    }

    private static String stringValue(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static boolean boolValue(Object value, boolean defaultValue) {
        return value instanceof Boolean ? ((Boolean) value).booleanValue() : defaultValue;
    }

    private static int intValue(Object value, int defaultValue) {
        return value instanceof Number ? ((Number) value).intValue() : defaultValue;
    }
}
