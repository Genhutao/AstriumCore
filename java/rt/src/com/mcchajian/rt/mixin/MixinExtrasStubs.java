package com.mcchajian.rt.mixin;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/**
 * 第 75 轮：MixinExtras 最小 API 桩。
 *
 * <p>真实重型包里不少模组（Fabric API 各模块、fishofthieves、frostiful、streams-reflowing、
 * moderner-beta、bigglobe 等）的混入类在常量池/方法描述符里引用 MixinExtras 扩展类型
 * （{@code Operation}、{@code LocalRef}、{@code @Local}/{@code @Share} 等），但运行包没有
 * MixinExtras jar，导致扫描期 {@code Class.forName} 抛
 * {@code NoClassDefFoundError: com/llamalad7/mixinextras/...} 而整条混入被跳过——即使这些
 * 混入里的大多数 handler 是标准 Sponge {@code @Inject}/{@code @Redirect}/{@code @ModifyArg}，
 * 与 MixinExtras 无关。</p>
 *
 * <p>这里只生成类加载/校验所需的最小类型面（接口/注解），不做 MixinExtras 注入器语义
 * （{@code @WrapOperation}/{@code @ModifyExpressionValue}/参数糖等仍由扫描器忽略并在需要时
 * 诚实跳过）；标准 handler 因此可以正常解析、注册与注入。桩打成只含 11 个 class 的临时 jar
 * 追加到扫描/共享混入加载器 URL 末尾，若模组自带真实 MixinExtras 类则模组 jar 优先。</p>
 */
final class MixinExtrasStubs {

    private static final String PKG = "com/llamalad7/mixinextras/";
    private static final String INJECTOR = PKG + "injector/";

    private static volatile URL jarUrl;
    private static volatile Map<String, byte[]> bytes;

    private MixinExtrasStubs() {
    }

    /** 全部桩类：internal name -> class bytes。 */
    private static Map<String, byte[]> bytesByName() {
        Map<String, byte[]> out = bytes;
        if (out != null) {
            return out;
        }
        synchronized (MixinExtrasStubs.class) {
            out = bytes;
            if (out != null) {
                return out;
            }
            out = new LinkedHashMap<String, byte[]>();
            // 注解类型：只作为方法/参数注解出现，扫描器用 ASM 读描述符，不反射注解成员。
            for (String name : new String[] {
                    INJECTOR + "ModifyExpressionValue",
                    INJECTOR + "ModifyReceiver",
                    INJECTOR + "ModifyReturnValue",
                    INJECTOR + "wrapmethod/WrapMethod",
                    INJECTOR + "wrapoperation/WrapOperation",
                    PKG + "sugar/Local",
                    PKG + "sugar/Share"
            }) {
                out.put(name, annotation(name));
            }
            // Operation<T>：WrapOperation handler 参数类型；call(Object...) 是真实 MixinExtras
            // 的功能方法（擦除为 ([Ljava/lang/Object;)Ljava/lang/Object;）。被识别语义尚未实现，
            // 本方法只为校验/链接存在；handler 不会被调用。
            out.put(INJECTOR + "wrapoperation/Operation", iface(
                    INJECTOR + "wrapoperation/Operation",
                    new String[] { "call" }, new String[] { "([Ljava/lang/Object;)Ljava/lang/Object;" }));
            // 参数糖引用类型：仅作为被忽略的 MixinExtras handler 参数类型出现。
            out.put(PKG + "sugar/Cancellable", iface(PKG + "sugar/Cancellable",
                    new String[] { "cancel" }, new String[] { "()V" }));
            out.put(PKG + "sugar/ref/LocalRef", iface(PKG + "sugar/ref/LocalRef",
                    new String[] { "get", "set" },
                    new String[] { "()Ljava/lang/Object;", "(Ljava/lang/Object;)V" }));
            out.put(PKG + "sugar/ref/LocalBooleanRef", iface(PKG + "sugar/ref/LocalBooleanRef",
                    new String[] { "getAsBoolean", "set" },
                    new String[] { "()Z", "(Z)V" }));
            // 第 89 轮：补齐 MixinExtras @Local/@Share 参数糖引用的原始类型 ref 接口；
            // fish MixinVillager 的 handler 描述符引用 LocalIntRef，缺类导致 Class.forName
            // 抛 NoClassDefFoundError、整条混入被跳过（即使未实现的 @Share 规格本应按规格跳过）。
            final String[] primRefs = { "Byte:B", "Char:C", "Short:S", "Int:I", "Long:J",
                    "Float:F", "Double:D" };
            for (String spec : primRefs) {
                final int colon = spec.indexOf(':');
                final String kind = spec.substring(0, colon);
                final String desc = spec.substring(colon + 1);
                final String name = PKG + "sugar/ref/Local" + kind + "Ref";
                out.put(name, iface(name, new String[] { "get", "set" },
                        new String[] { "()" + desc, "(" + desc + ")V" }));
            }
            bytes = out;
            return out;
        }
    }

    /** 按 internal name 取桩字节；非 MixinExtras 桩返回 null。 */
    static byte[] bytesFor(final String internalName) {
        if (internalName == null || !internalName.startsWith(PKG)) {
            return null;
        }
        return bytesByName().get(internalName);
    }

    /** 含全部桩类的临时 jar URL（懒生成，同一 JVM 复用）。 */
    static URL jarUrl() {
        URL url = jarUrl;
        if (url != null) {
            return url;
        }
        synchronized (MixinExtrasStubs.class) {
            if (jarUrl != null) {
                return jarUrl;
            }
            try {
                final Path dir = Paths.get(System.getProperty("java.io.tmpdir", "."));
                final Path jar = dir.resolve("mcchajian-mixinextras-api-stubs-v1-"
                        + ProcessHandle.current().pid() + ".jar");
                writeJar(jar);
                url = jar.toUri().toURL();
            } catch (IOException | RuntimeException e) {
                // 生成失败时退回空 jar？不能失败：返回一个不存在的 URL 会让后续类加载跳过桩，
                // 因此把异常显式抛出为 MixinException，避免静默半启用。
                throw new MixinException("cannot create MixinExtras API stub jar: " + e, e);
            }
            jarUrl = url;
            return url;
        }
    }

    private static void writeJar(final Path jar) throws IOException {
        final byte[] marker = new byte[] { 'M', 'X', 'S', 1 };
        if (Files.isRegularFile(jar) && Files.size(jar) > 200) {
            // 检查内容版本：文件名带 v1，若已存在且可读即复用（同一构建内桩不变）。
            return;
        }
        final Path tmp = jar.resolveSibling(jar.getFileName() + ".tmp" + System.nanoTime());
        try (OutputStream raw = Files.newOutputStream(tmp);
             JarOutputStream out = new JarOutputStream(raw)) {
            for (Map.Entry<String, byte[]> entry : bytesByName().entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey() + ".class"));
                out.write(entry.getValue());
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry("mcchajian-stub-version.bin"));
            out.write(marker);
            out.closeEntry();
        }
        try {
            Files.move(tmp, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static byte[] annotation(final String internalName) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
                        | Opcodes.ACC_ANNOTATION,
                internalName, null, "java/lang/Object",
                new String[] { "java/lang/annotation/Annotation" });
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] iface(final String internalName, final String[] names,
                                final String[] descs) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internalName, null, "java/lang/Object", null);
        for (int i = 0; i < names.length; i++) {
            cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, names[i], descs[i], null,
                    null).visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }
}
