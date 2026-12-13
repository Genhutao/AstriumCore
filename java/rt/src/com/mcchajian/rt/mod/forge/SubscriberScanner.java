package com.mcchajian.rt.mod.forge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 扫描 mod jar 里的 {@code @EventBusSubscriber} 类（Forge / NeoForge 两种注解形态）。
 *
 * <p>真实 FML 靠 ModLauncher 的 classpath 注解扫描发现它们；本实现没有 ModLauncher，
 * 因此直接用 ASM 读 jar 内 class 的类级注解（与 {@code AnnotationScanner} 同一思路：
 * 不需要把注解类放在父加载器上也能识别）。</p>
 *
 * <p>支持的注解描述符：</p>
 * <ul>
 *   <li>{@code net.minecraftforge.fml.common.Mod$EventBusSubscriber}（Forge 1.20.x）</li>
 *   <li>{@code net.neoforged.fml.common.EventBusSubscriber}（NeoForge 1.21.x）</li>
 *   <li>{@code net.neoforged.fml.common.Mod$EventBusSubscriber}（旧 NeoForge）</li>
 * </ul>
 */
public final class SubscriberScanner {

    private static final Set<String> DESCRIPTORS = new LinkedHashSet<String>();

    static {
        DESCRIPTORS.add("Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber;");
        DESCRIPTORS.add("Lnet/neoforged/fml/common/EventBusSubscriber;");
        DESCRIPTORS.add("Lnet/neoforged/fml/common/Mod$EventBusSubscriber;");
    }

    private SubscriberScanner() {
    }

    /** 一个 {@code @EventBusSubscriber} 类。 */
    public static final class Subscriber {

        /** 点分类名。 */
        public final String className;
        /** 注解里的 modid（空串 = 不限定）。 */
        public final String modId;
        /** 注解里显式写的 bus 名（{@code MOD}/{@code GAME}/{@code FORGE}）；没写为 null。 */
        public final String bus;
        /** 注解里的 Dist 列表（{@code CLIENT}/{@code DEDICATED_SERVER}）。 */
        public final List<String> dists;
        /** 注解描述符（诊断用）。 */
        public final String descriptor;

        Subscriber(final String className, final String modId, final String bus,
                   final List<String> dists, final String descriptor) {
            this.className = className;
            this.modId = modId;
            this.bus = bus;
            this.dists = dists;
            this.descriptor = descriptor;
        }

        /** 专用服务端是否需要该类（没写 Dist 视为两端都生效）。 */
        boolean appliesToDedicatedServer() {
            return dists.isEmpty() || dists.contains("DEDICATED_SERVER");
        }

        @Override
        public String toString() {
            return className + "(modid=" + modId + " bus=" + bus + " dists=" + dists + ")";
        }
    }

    /** 扫描 jar 里全部 {@code @EventBusSubscriber} 类（按类名排序，保证确定性）。 */
    public static List<Subscriber> scan(final Path jar) {
        final List<Subscriber> found = new ArrayList<Subscriber>();
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            final List<String> entries = new ArrayList<String>();
            for (ZipEntry entry : Collections.list(zip.entries())) {
                final String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class")) {
                    continue;
                }
                if (name.startsWith("META-INF/") || name.endsWith("/module-info.class")
                        || name.endsWith("/package-info.class")) {
                    continue;
                }
                entries.add(name);
            }
            Collections.sort(entries);
            for (String entryName : entries) {
                final ZipEntry entry = zip.getEntry(entryName);
                if (entry == null) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    scanClass(in, found);
                }
            }
        } catch (IOException e) {
            throw new ForgeFailure("扫描 " + jar.getFileName() + " 的 @EventBusSubscriber 失败: " + e, e);
        }
        found.sort(Comparator.comparing(subscriber -> subscriber.className));
        return found;
    }

    private static void scanClass(final InputStream in, final List<Subscriber> found) throws IOException {
        final List<Builder> builders = new ArrayList<Builder>();
        final String[] className = new String[1];
        try {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(final int version, final int access, final String name,
                                  final String signature, final String superName, final String[] interfaces) {
                    className[0] = name.replace('/', '.');
                }

                @Override
                public AnnotationVisitor visitAnnotation(final String descriptor, final boolean visible) {
                    if (!DESCRIPTORS.contains(descriptor) || className[0] == null) {
                        return null;
                    }
                    final Builder builder = new Builder(className[0], descriptor);
                    builders.add(builder);
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(final String name, final Object value) {
                            if ("modid".equals(name) && value instanceof String) {
                                builder.modId = (String) value;
                            }
                        }

                        @Override
                        public void visitEnum(final String name, final String enumDescriptor, final String value) {
                            if ("bus".equals(name)) {
                                builder.bus = value;
                            }
                        }

                        @Override
                        public AnnotationVisitor visitArray(final String name) {
                            if (!"value".equals(name)) {
                                return null;
                            }
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public void visitEnum(final String arrayName, final String enumDescriptor,
                                                      final String value) {
                                    builder.dists.add(value);
                                }
                            };
                        }
                    };
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            throw new IOException("class 字节码非法: " + e, e);
        }
        for (Builder builder : builders) {
            found.add(builder.subscriber());
        }
    }

    /** 注解解析中间状态（Subscriber 是 immutable 的，先用可变 builder 收集）。 */
    private static final class Builder {

        final String className;
        final String descriptor;
        final List<String> dists = new ArrayList<String>();
        String modId = "";
        String bus;

        Builder(final String className, final String descriptor) {
            this.className = className;
            this.descriptor = descriptor;
        }

        Subscriber subscriber() {
            return new Subscriber(className, modId, bus, dists, descriptor);
        }
    }
}
