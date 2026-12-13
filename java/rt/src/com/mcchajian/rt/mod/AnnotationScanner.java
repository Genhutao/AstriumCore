package com.mcchajian.rt.mod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 扫描 jar 内 class 的类级注解，找出 Forge/NeoForge 的 {@code @Mod} 类。
 *
 * <p>为什么用 ASM 读 class 文件而不是 {@code Class.getAnnotations()}：注解类型
 * （{@code net.minecraftforge.fml.common.Mod} / {@code net.neoforged.fml.common.Mod}）
 * 由 Forge/NeoForge 运行时提供，本实现没有它；但 JVM 加载类时<b>不会</b>立即解析注解，
 * 只有反射取注解时才抛 {@code TypeNotPresentException}。ASM 直接读
 * {@code RuntimeVisibleAnnotations} 属性，零运行时依赖，也不需要伪造注解类。</p>
 *
 * <p>识别三种历史/分支描述符：Forge（{@code net.minecraftforge}）、NeoForge
 * （{@code net.neoforged}）、旧 Forge（{@code cpw.mods}）。注解的 {@code value} 即 modId。</p>
 */
final class AnnotationScanner {

    private static final String FORGE_MOD = "Lnet/minecraftforge/fml/common/Mod;";
    private static final String NEOFORGE_MOD = "Lnet/neoforged/fml/common/Mod;";
    private static final String LEGACY_MOD = "Lcpw/mods/fml/common/Mod;";

    private AnnotationScanner() {
    }

    /** 一个带 {@code @Mod} 注解的类。 */
    static final class ModClass {
        /** 点分 FQN。 */
        final String className;
        /** 注解 value（modId）；注解没写 value 时为 null。 */
        final String modId;
        /** 注解描述符（用于日志说明来源）。 */
        final String descriptor;

        ModClass(final String className, final String modId, final String descriptor) {
            this.className = className;
            this.modId = modId;
            this.descriptor = descriptor;
        }

        String loaderName() {
            if (descriptor.equals(NEOFORGE_MOD)) {
                return "neoforge";
            }
            if (descriptor.equals(LEGACY_MOD)) {
                return "cpw.mods(legacy)";
            }
            return "forge";
        }
    }

    /** 扫描 jar 中全部 {@code @Mod} 类（按 class entry 排序，保证确定性）。 */
    static List<ModClass> scanModClasses(final Path jar) {
        List<ModClass> found = new ArrayList<ModClass>();
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            for (String internalName : ModDiscoverer.listClassEntries(zip)) {
                if (internalName.endsWith("/module-info") || internalName.endsWith("/package-info")) {
                    continue;
                }
                ZipEntry entry = zip.getEntry(internalName + ".class");
                if (entry == null) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    final ModClass[] hit = new ModClass[1];
                    new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(final String descriptor,
                                                                 final boolean visible) {
                            if (!isModDescriptor(descriptor)) {
                                return null;
                            }
                            final String[] modId = new String[1];
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public void visit(final String name, final Object value) {
                                    if ("value".equals(name) && value instanceof String) {
                                        modId[0] = (String) value;
                                    }
                                }

                                @Override
                                public void visitEnd() {
                                    hit[0] = new ModClass(internalName.replace('/', '.'), modId[0],
                                            descriptor);
                                }
                            };
                        }
                    }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    if (hit[0] != null) {
                        found.add(hit[0]);
                    }
                } catch (IOException e) {
                    throw new ModException("读取 class " + internalName + " 失败: " + e, e);
                } catch (RuntimeException e) {
                    throw new ModException("class " + internalName + " 字节码非法: " + e, e);
                }
            }
        } catch (IOException e) {
            throw new ModException("扫描 " + jar.getFileName() + " 的 @Mod 注解失败: " + e, e);
        }
        Collections.sort(found, (left, right) -> left.className.compareTo(right.className));
        return found;
    }

    private static boolean isModDescriptor(final String descriptor) {
        return FORGE_MOD.equals(descriptor) || NEOFORGE_MOD.equals(descriptor)
                || LEGACY_MOD.equals(descriptor);
    }
}
