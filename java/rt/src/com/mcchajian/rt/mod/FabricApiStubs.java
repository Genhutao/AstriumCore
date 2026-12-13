package com.mcchajian.rt.mod;

import java.util.LinkedHashMap;
import java.util.Map;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/**
 * Fabric Loader API 接口的按需合成（stub）字节码。
 *
 * <p>真实 Fabric 模组在编译期依赖 {@code net.fabricmc.api.*}，运行时由 Fabric Loader 提供，
 * 模组 jar 里<b>不带</b>这些 class。如果直接 {@code Class.forName} 入口点类，JVM 解析
 * {@code implements} 时会因找不到接口而抛 {@code NoClassDefFoundError}，模组根本没机会执行。</p>
 *
 * <p>因此 {@link ModClassLoader} 在父加载器与 jar 都找不到这些名字时，用 ASM 现场合成<b>只有一个
 * 抽象方法</b>的同名接口：语义与 Fabric Loader 的 1 个方法接口一致，入口点调用依旧由
 * {@link ModLoader} 反射完成。这里只兜底入口点直接需要的 3 个接口；真正的 Fabric API
 * 最小面（{@code net.fabricmc.fabric.api.*}，真实签名 + 事件派发）由
 * {@link FabricApiSurface} / {@link FabricApiClassLoader} 提供。其余 Fabric Loader 类
 * （FabricLoader / FabricApi / EnvType ...）<b>不伪造</b>，缺了会明确报
 * {@code 需要 Fabric Loader 运行时}。</p>
 */
final class FabricApiStubs {

    private static final int CLASS_VERSION = Opcodes.V21;
    private static final Map<String, String> STUBS = new LinkedHashMap<String, String>();

    static {
        // 接口 FQN -> 唯一抽象方法名
        STUBS.put("net.fabricmc.api.ModInitializer", "onInitialize");
        STUBS.put("net.fabricmc.api.DedicatedServerModInitializer", "onInitializeServer");
        STUBS.put("net.fabricmc.api.ClientModInitializer", "onInitializeClient");
    }

    private FabricApiStubs() {
    }

    /** 该名字是否是本类可合成的 Fabric 入口点接口。 */
    static boolean isStub(final String className) {
        return STUBS.containsKey(className);
    }

    /** 合成接口字节码；不是已知 stub 时返回 null。 */
    static byte[] stubFor(final String className) {
        String methodName = STUBS.get(className);
        if (methodName == null) {
            return null;
        }
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                className.replace('.', '/'), null, "java/lang/Object", null);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT;
        writer.visitMethod(access, methodName, "()V", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 全部可合成接口（错误信息用），附带 P2-02 最小面的覆盖规模。 */
    static String describeStubs() {
        return STUBS.keySet().toString() + " + FabricApiSurface(" + FabricApiSurface.classCount()
                + " classes / " + FabricApiSurface.eventCount() + " events)";
    }
}
