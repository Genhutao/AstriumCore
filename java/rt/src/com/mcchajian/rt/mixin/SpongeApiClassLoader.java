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
        }
        // public <init>(com.mcchajian.rt.mixin.CallbackInfo)
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(L" + RUNTIME_CALLBACK + ";)V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        if (returnable) {
            // 第 58 轮：CIR 继承 Sponge CallbackInfo，经其 (CallbackInfo) 构造把 delegate 交给
            // 基类，cancel()/isCancelled()/getTarget() 等委托方法由基类统一提供。
            ctor.visitVarInsn(Opcodes.ALOAD, 1);
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, CALLBACK_INFO, "<init>",
                    "(L" + RUNTIME_CALLBACK + ";)V", false);
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(2, 2);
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
        // 委托方法（只在基类生成一次）
        if (!returnable) {
            delegateVoid(w, internal, "cancel", "()V", "cancel");
            delegateBool(w, internal, "isCancelled", "()Z", "isCancelled");
            delegateObject(w, internal, "getTarget", "()Ljava/lang/Object;", "getTarget");
            delegateObject(w, internal, "getMethodName", "()Ljava/lang/String;", "getMethodName");
            delegateObject(w, internal, "getMethodDesc", "()Ljava/lang/String;", "getMethodDesc");
        } else {
            // setReturnValue 重载：真实类对 8 种基本类型 + Object 各有一个。
            w.visitField(Opcodes.ACC_PRIVATE, "returnValue", "Ljava/lang/Object;", null, null).visitEnd();
            w.visitField(Opcodes.ACC_PRIVATE, "hasReturnValue", "Z", null, null).visitEnd();
            final String[] descs = {"(Ljava/lang/Object;)V", "(Z)V", "(B)V", "(C)V", "(S)V",
                    "(I)V", "(J)V", "(F)V", "(D)V"};
            for (String desc : descs) {
                final MethodVisitor set = w.visitMethod(Opcodes.ACC_PUBLIC, "setReturnValue", desc,
                        null, null);
                set.visitCode();
                set.visitVarInsn(Opcodes.ALOAD, 0);
                // 第 58 轮修复：基本类型重载必须按参数类型加载（ILOAD/LLOAD/FLOAD/DLOAD），
                // 旧实现一律 ALOAD 1 会在 J/D 等重载上产生 "Bad local variable type"。
                final char arg = desc.charAt(1);
                switch (arg) {
                    case 'J':
                        set.visitVarInsn(Opcodes.LLOAD, 1);
                        break;
                    case 'F':
                        set.visitVarInsn(Opcodes.FLOAD, 1);
                        break;
                    case 'D':
                        set.visitVarInsn(Opcodes.DLOAD, 1);
                        break;
                    case 'L':
                        set.visitVarInsn(Opcodes.ALOAD, 1);
                        break;
                    default:
                        set.visitVarInsn(Opcodes.ILOAD, 1);
                        break;
                }
                // 基本类型装箱：调用 java/lang/Boolean.valueOf 等
                switch (arg) {
                    case 'Z':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Boolean", "valueOf",
                                "(Z)Ljava/lang/Boolean;", false);
                        break;
                    case 'B':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Byte", "valueOf",
                                "(B)Ljava/lang/Byte;", false);
                        break;
                    case 'C':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Character", "valueOf",
                                "(C)Ljava/lang/Character;", false);
                        break;
                    case 'S':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Short", "valueOf",
                                "(S)Ljava/lang/Short;", false);
                        break;
                    case 'I':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf",
                                "(I)Ljava/lang/Integer;", false);
                        break;
                    case 'J':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Long", "valueOf",
                                "(J)Ljava/lang/Long;", false);
                        break;
                    case 'F':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "valueOf",
                                "(F)Ljava/lang/Float;", false);
                        break;
                    case 'D':
                        set.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Double", "valueOf",
                                "(D)Ljava/lang/Double;", false);
                        break;
                    default:
                        break;
                }
                set.visitFieldInsn(Opcodes.PUTFIELD, internal, "returnValue", "Ljava/lang/Object;");
                set.visitVarInsn(Opcodes.ALOAD, 0);
                set.visitInsn(Opcodes.ICONST_1);
                set.visitFieldInsn(Opcodes.PUTFIELD, internal, "hasReturnValue", "Z");
                set.visitInsn(Opcodes.RETURN);
                set.visitMaxs(3, 3);
                set.visitEnd();
            }
            final MethodVisitor get = w.visitMethod(Opcodes.ACC_PUBLIC, "getReturnValue",
                    "()Ljava/lang/Object;", null, null);
            get.visitCode();
            get.visitVarInsn(Opcodes.ALOAD, 0);
            get.visitFieldInsn(Opcodes.GETFIELD, internal, "returnValue", "Ljava/lang/Object;");
            get.visitInsn(Opcodes.ARETURN);
            get.visitMaxs(2, 1);
            get.visitEnd();
        }
        w.visitEnd();
        return w.toByteArray();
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
