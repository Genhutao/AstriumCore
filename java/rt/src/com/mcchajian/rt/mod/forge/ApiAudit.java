package com.mcchajian.rt.mod.forge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 预检：扫描 mod jar 引用了哪些 {@code net.minecraftforge.*} / {@code net.neoforged.*} 类，
 * 并检查本实现是否真的提供它们。
 *
 * <p>为什么需要预检：真实 mod 的 class 常量池会引用大量 Forge API 类。JVM 只在
 * <b>用到</b>时才解析，所以"引用了但没实现"不一定立刻炸；但炸的时候往往只剩
 * {@code ClassNotFoundException} 裸异常。这里提前把缺口列出来（确定性排序），
 * 真正失败时 {@link ForgeRuntime#describeFailure(Throwable)} 再把它翻译成
 * "缺 net.minecraftforge.xxx，本实现未覆盖"。</p>
 */
public final class ApiAudit {

    private static final String[] PREFIXES = {"net/minecraftforge/", "net/neoforged/"};

    private ApiAudit() {
    }

    /** 一个 jar 的 API 引用审计结果。 */
    public static final class Result {

        /** 引用的 Forge/NeoForge 类数（去重）。 */
        public final int referenced;
        /** 本实现没有的类（点分名，排序）。 */
        public final List<String> missing;

        Result(final int referenced, final List<String> missing) {
            this.referenced = referenced;
            this.missing = missing;
        }
    }

    /**
     * 审计 jar。
     *
     * @param jar    mod jar
     * @param loader 能看见本站 API 类的 class loader（mod 的 per-mod loader）
     */
    public static Result audit(final Path jar, final ClassLoader loader) {
        final TreeSet<String> refs = new TreeSet<String>();
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            final List<String> entries = new ArrayList<String>();
            for (ZipEntry entry : Collections.list(zip.entries())) {
                final String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class") || name.startsWith("META-INF/")) {
                    continue;
                }
                entries.add(name);
            }
            Collections.sort(entries);
            final byte[] buffer = new byte[65536];
            for (String entryName : entries) {
                final ZipEntry entry = zip.getEntry(entryName);
                if (entry == null) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    final byte[] bytes = readAll(in, buffer, entry.getSize());
                    collectClassRefs(bytes, refs);
                }
            }
        } catch (IOException | RuntimeException e) {
            // 坏 jar/坏 class：交给 ModLoader 既有路径报错（这里只做审计，不改变失败语义）。
            return new Result(0, new ArrayList<String>());
        }
        final List<String> missing = new ArrayList<String>();
        for (String dotted : refs) {
            if (!isLoadable(dotted, loader)) {
                missing.add(dotted);
            }
        }
        return new Result(refs.size(), missing);
    }

    private static byte[] readAll(final InputStream in, final byte[] buffer, final long declaredSize)
            throws IOException {
        if (declaredSize > 0 && declaredSize <= 8L * 1024L * 1024L) {
            final byte[] exact = new byte[(int) declaredSize];
            int offset = 0;
            while (offset < exact.length) {
                final int read = in.read(exact, offset, exact.length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
            if (offset == exact.length) {
                return exact;
            }
        }
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int read;
        while ((read = in.read(buffer)) >= 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /** 从 class 文件常量池收集 Forge/NeoForge 类引用（内置最小常量池解析，不依赖 ASM）。 */
    private static void collectClassRefs(final byte[] bytes, final TreeSet<String> refs) {
        if (bytes.length < 10 || (bytes[0] & 0xFF) != 0xCA || (bytes[1] & 0xFF) != 0xFE) {
            return;
        }
        int position = 10;
        final int constantPoolCount = u2(bytes, 8);
        final String[] utf8 = new String[constantPoolCount];
        final int[] classNameIndex = new int[constantPoolCount];
        for (int i = 1; i < constantPoolCount; i++) {
            if (position >= bytes.length) {
                return;
            }
            final int tag = bytes[position++] & 0xFF;
            switch (tag) {
                case 1:
                    if (position + 2 > bytes.length) {
                        return;
                    }
                    final int length = u2(bytes, position);
                    position += 2;
                    if (position + length > bytes.length) {
                        return;
                    }
                    utf8[i] = new String(bytes, position, length, StandardCharsets.UTF_8);
                    position += length;
                    break;
                case 7:
                    if (position + 2 > bytes.length) {
                        return;
                    }
                    classNameIndex[i] = u2(bytes, position);
                    position += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    position += 2;
                    break;
                case 15:
                    position += 3;
                    break;
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    position += 4;
                    break;
                case 5:
                case 6:
                    position += 8;
                    i++;
                    break;
                default:
                    return;
            }
        }
        for (int i = 1; i < constantPoolCount; i++) {
            final int index = classNameIndex[i];
            if (index <= 0 || index >= constantPoolCount || utf8[index] == null) {
                continue;
            }
            final String internalName = utf8[index];
            for (String prefix : PREFIXES) {
                if (internalName.startsWith(prefix)) {
                    refs.add(internalName.replace('/', '.'));
                    break;
                }
            }
        }
    }

    private static boolean isLoadable(final String dotted, final ClassLoader loader) {
        try {
            Class.forName(dotted, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static int u2(final byte[] bytes, final int position) {
        return ((bytes[position] & 0xFF) << 8) | (bytes[position + 1] & 0xFF);
    }

    /** 把类名归类：Forge API / NeoForge API / Minecraft（诊断文案用）。 */
    public static String flavorOf(final String dotted) {
        if (dotted == null) {
            return "unknown";
        }
        if (dotted.startsWith("net.minecraftforge.")) {
            return "forge";
        }
        if (dotted.startsWith("net.neoforged.")) {
            return "neoforge";
        }
        if (dotted.startsWith("net.minecraft.")) {
            return "minecraft";
        }
        return "unknown";
    }
}
