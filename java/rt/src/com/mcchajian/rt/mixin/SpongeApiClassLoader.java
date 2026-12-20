package com.mcchajian.rt.mixin;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 真实 SpongePowered Mixin 运行时类的最小提供者（{@code org.spongepowered.asm.mixin.*}）。
 *
 * <p>真实模组/真实 Fabric API 模块的 mixin class 直接引用 Sponge 注解与
 * {@code CallbackInfo}/{@code CallbackInfoReturnable}。注解由 ASM 扫描字节码读取、不要求
 * 运行期存在；但 handler 签名里的 {@code CallbackInfo} 是 JVM 方法描述符的一部分，加载/反射
 * 解析 handler 时必须能解析到类。这里只生成类型身份与 {@code CallbackInfo} 对自研
 * {@link CallbackInfo} 的适配委托（{@code cancel()/isCancelled()/getTarget()} 语义与真实
 * Mixin 一致）；{@code CallbackInfoReturnable} 的返回值改写超出当前支持子集，扫描器会明确
 * 标记为不支持并由注册层跳过该 mixin。</p>
 */
final class SpongeApiClassLoader extends ClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    static final String CALLBACK_INFO =
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    static final String CALLBACK_INFO_RETURNABLE =
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    static final String RUNTIME_CALLBACK = "com/mcchajian/rt/mixin/CallbackInfo";
    static final String RUNTIME_CIR = "com/mcchajian/rt/mixin/CallbackInfoReturnable";

    private static final String[] ANNOTATIONS = {
        "org/spongepowered/asm/mixin/Mixin",
        "org/spongepowered/asm/mixin/Shadow",
        "org/spongepowered/asm/mixin/Unique",
        "org/spongepowered/asm/mixin/Final",
        "org/spongepowered/asm/mixin/Mutable",
        "org/spongepowered/asm/mixin/Intrinsic",
        "org/spongepowered/asm/mixin/Debug",
        "org/spongepowered/asm/mixin/Dynamic",
        "org/spongepowered/asm/mixin/SoftOverride",
        "org/spongepowered/asm/mixin/Coerce",
        "org/spongepowered/asm/mixin/Group",
        "org/spongepowered/asm/mixin/Injection",
        "org/spongepowered/asm/mixin/injection/Inject",
        "org/spongepowered/asm/mixin/injection/At",
        "org/spongepowered/asm/mixin/injection/Slice",
        "org/spongepowered/asm/mixin/injection/ModifyVariable",
        "org/spongepowered/asm/mixin/injection/ModifyArg",
        "org/spongepowered/asm/mixin/injection/ModifyConstant",
        "org/spongepowered/asm/mixin/injection/Redirect",
        "org/spongepowered/asm/mixin/injection/Overwrite",
        "org/spongepowered/asm/mixin/injection/ModifyReturnValue",
        "org/spongepowered/asm/mixin/injection/ModifyExpressionValue",
        "org/spongepowered/asm/mixin/injection/WrapOperation",
        "org/spongepowered/asm/mixin/injection/WrapWithCondition",
        "org/spongepowered/asm/mixin/gen/Accessor",
        "org/spongepowered/asm/mixin/gen/Invoker",
        "org/spongepowered/asm/mixin/transformer/throwables/MixinException",
    };

    SpongeApiClassLoader(final ClassLoader parent) {
        super(parent);
    }

    @Override
    protected Class<?> findClass(final String name) throws ClassNotFoundException {
        final byte[] bytes = bytes(name.replace('.', '/'));
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        final int dot = name.lastIndexOf('.');
        if (dot > 0 && getDefinedPackage(name.substring(0, dot)) == null) {
            try {
                definePackage(name.substring(0, dot), null, null, null, null, null, null, null);
            } catch (IllegalArgumentException ignored) {
                // 并发/保留包
            }
        }
        return defineClass(name, bytes, 0, bytes.length);
    }

    static byte[] bytes(final String internal) {
        if (CALLBACK_INFO.equals(internal)) {
            return callbackInfo(internal, false);
        }
        if (CALLBACK_INFO_RETURNABLE.equals(internal)) {
            return callbackInfo(internal, true);
        }
        for (String annotation : ANNOTATIONS) {
            if (annotation.equals(internal)) {
                return annotation(internal);
            }
        }
        return null;
    }

    private static byte[] annotation(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
                | Opcodes.ACC_ANNOTATION, internal, null, "java/lang/Object", null);
        final org.objectweb.asm.AnnotationVisitor ret = w.visitAnnotation(
                "Ljava/lang/annotation/Retention;", true);
        ret.visitEnum("value", "Ljava/lang/annotation/RetentionPolicy;", "RUNTIME");
        ret.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] callbackInfo(final String internal, final boolean returnable) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        final String superInternal = returnable ? CALLBACK_INFO : "java/lang/Object";
        w.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null,
                superInternal, null);
        if (!returnable) {
            w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "delegate",
                    "L" + RUNTIME_CALLBACK + ";", null, null).visitEnd();
        } else {
            // 第 96 轮：Sponge CIR 包装的底层固定为自研 CIR（MixinDispatch 适配与外部
            // helper 包装均传自研 CIR）；set/getReturnValue 与 typed getter 全部委托回
            // 自研 CIR。returnValue/hasReturnValue 字段保留给 MixinDispatch 反射读取
            //（委托模式下恒为默认值，不会覆盖已写入自研 CIR 的结果）。
            w.visitField(Opcodes.ACC_PRIVATE, "delegateCIR", "L" + RUNTIME_CIR + ";", null, null)
                    .visitEnd();
            w.visitField(Opcodes.ACC_PRIVATE, "returnValue", "Ljava/lang/Object;", null, null)
                    .visitEnd();
            w.visitField(Opcodes.ACC_PRIVATE, "hasReturnValue", "Z", null, null).visitEnd();
        }
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(L" + RUNTIME_CALLBACK + ";)V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        if (returnable) {
            ctor.visitVarInsn(Opcodes.ALOAD, 1);
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, CALLBACK_INFO, "<init>",
                    "(L" + RUNTIME_CALLBACK + ";)V", false);
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            ctor.visitVarInsn(Opcodes.ALOAD, 1);
            ctor.visitTypeInsn(Opcodes.CHECKCAST, RUNTIME_CIR);
            ctor.visitFieldInsn(Opcodes.PUTFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(3, 2);
            ctor.visitEnd();
        } else {
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            ctor.visitVarInsn(Opcodes.ALOAD, 1);
            ctor.visitFieldInsn(Opcodes.PUTFIELD, internal, "delegate", "L" + RUNTIME_CALLBACK + ";");
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(2, 2);
            ctor.visitEnd();
        }
        if (!returnable) {
            delegateVoid(w, internal, "cancel", "()V", "cancel");
            delegateBool(w, internal, "isCancelled", "()Z", "isCancelled");
            delegateObject(w, internal, "getTarget", "()Ljava/lang/Object;", "getTarget");
            delegateObject(w, internal, "getMethodName", "()Ljava/lang/String;", "getMethodName");
            delegateObject(w, internal, "getMethodDesc", "()Ljava/lang/String;", "getMethodDesc");
        } else {
            final String[] descs = {"(Ljava/lang/Object;)V", "(Z)V", "(B)V", "(C)V", "(S)V",
                    "(I)V", "(J)V", "(F)V", "(D)V"};
            for (String desc : descs) {
                final MethodVisitor set = w.visitMethod(Opcodes.ACC_PUBLIC, "setReturnValue", desc,
                        null, null);
                set.visitCode();
                set.visitVarInsn(Opcodes.ALOAD, 0);
                set.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
                final char darg = desc.charAt(1);
                switch (darg) {
                    case 'J': set.visitVarInsn(Opcodes.LLOAD, 1); break;
                    case 'F': set.visitVarInsn(Opcodes.FLOAD, 1); break;
                    case 'D': set.visitVarInsn(Opcodes.DLOAD, 1); break;
                    case 'L': set.visitVarInsn(Opcodes.ALOAD, 1); break;
                    default: set.visitVarInsn(Opcodes.ILOAD, 1); break;
                }
                set.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, "setReturnValue", desc,
                        false);
                set.visitInsn(Opcodes.RETURN);
                set.visitMaxs(4, 4);
                set.visitEnd();
            }
            cirDelegateObject(w, internal, "getReturnValue", "()Ljava/lang/Object;",
                    "getReturnValue");
            cirDelegateBool(w, internal, "getReturnValueZ", "()Z", "getReturnValueZ");
            cirDelegateInt(w, internal, "getReturnValueB", "()B", "getReturnValueB");
            cirDelegateInt(w, internal, "getReturnValueC", "()C", "getReturnValueC");
            cirDelegateInt(w, internal, "getReturnValueS", "()S", "getReturnValueS");
            cirDelegateInt(w, internal, "getReturnValueI", "()I", "getReturnValueI");
            cirDelegateLong(w, internal, "getReturnValueJ", "()J", "getReturnValueJ");
            cirDelegateFloat(w, internal, "getReturnValueF", "()F", "getReturnValueF");
            cirDelegateDouble(w, internal, "getReturnValueD", "()D", "getReturnValueD");
            cirDelegateBool(w, internal, "isReturned", "()Z", "isReturned");
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static void cirDelegateBool(final ClassWriter w, final String internal,
                                        final String name, final String desc,
                                        final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void cirDelegateInt(final ClassWriter w, final String internal,
                                       final String name, final String desc,
                                       final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void cirDelegateLong(final ClassWriter w, final String internal,
                                        final String name, final String desc,
                                        final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.LRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void cirDelegateFloat(final ClassWriter w, final String internal,
                                         final String name, final String desc,
                                         final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.FRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void cirDelegateDouble(final ClassWriter w, final String internal,
                                          final String name, final String desc,
                                          final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.DRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void cirDelegateObject(final ClassWriter w, final String internal,
                                          final String name, final String desc,
                                          final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateInt(final ClassWriter w, final String internal,
                                    final String name, final String desc,
                                    final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateLong(final ClassWriter w, final String internal,
                                     final String name, final String desc,
                                     final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.LRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateFloat(final ClassWriter w, final String internal,
                                      final String name, final String desc,
                                      final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.FRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateDouble(final ClassWriter w, final String internal,
                                       final String name, final String desc,
                                       final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegateCIR", "L" + RUNTIME_CIR + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CIR, delegateMethod, desc, false);
        m.visitInsn(Opcodes.DRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateVoid(final ClassWriter w, final String internal, final String name,
                                     final String desc, final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegate", "L" + RUNTIME_CALLBACK + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CALLBACK, delegateMethod, desc, false);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateBool(final ClassWriter w, final String internal, final String name,
                                     final String desc, final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegate", "L" + RUNTIME_CALLBACK + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CALLBACK, delegateMethod, desc, false);
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }

    private static void delegateObject(final ClassWriter w, final String internal, final String name,
                                       final String desc, final String delegateMethod) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, internal, "delegate", "L" + RUNTIME_CALLBACK + ";");
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, RUNTIME_CALLBACK, delegateMethod, desc, false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(2, 1);
        m.visitEnd();
    }
}
