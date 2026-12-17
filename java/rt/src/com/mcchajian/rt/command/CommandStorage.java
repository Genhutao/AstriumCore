package com.mcchajian.rt.command;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import com.mcchajian.rt.inventory.Nbt;

/**
 * {@code /data storage} 的命令存储（原版 {@code CommandStorage} 对应物）。
 *
 * <p>存储标识为 namespaced id（{@code namespace:path}，缺命名空间补 {@code minecraft:}）；按命名空间
 * 落盘到 {@code <world>/data/command_storage_<namespace>.dat}（gzip 的 NBT 文件，根 compound：
 * {@code {data:{<path>:<tag>,...}}}，与原版命令存储文件同形；写出带空根名，读取同时接受带/不带根名）。
 *
 * <p>世界目录来源：系统属性 {@code mcchajian.storage.dir}（自测/覆盖，直接作为数据根，其下建
 * {@code data/}）→ 环境变量 {@code MCCHAJIAN_LEVEL_DAT} 的父目录（宿主 server 模式导出真实世界目录）
 * → {@code NativePlayerData.serverDir()} → 当前工作目录。每次修改后原子写回（`.tmp` + 替换）；
 * 写失败抛 {@link IllegalStateException}（命令层如实报错，不谎报成功）。
 *
 * <p>线程：命令在 Java tick 线程同步执行；API 加 {@code synchronized} 防其它线程并发访问缓存。
 */
public final class CommandStorage {

    private static final Map<String, Nbt.CompoundTag> NAMESPACE_DATA =
            new HashMap<String, Nbt.CompoundTag>();

    private CommandStorage() {
    }

    /** 存储数据根目录（其下为 {@code data/command_storage_*.dat}）。 */
    public static Path dataDir() {
        final String override = System.getProperty("mcchajian.storage.dir");
        if (override != null && !override.isEmpty()) {
            return Paths.get(override).resolve("data");
        }
        Path root = null;
        final String levelDat = System.getenv("MCCHAJIAN_LEVEL_DAT");
        if (levelDat != null && !levelDat.isEmpty()) {
            final Path p = Paths.get(levelDat).toAbsolutePath().getParent();
            if (p != null) {
                root = p;
            }
        }
        if (root == null) {
            try {
                final String serverDir = com.mcchajian.rt.playerdata.NativePlayerData.serverDir();
                if (serverDir != null && !serverDir.isEmpty()) {
                    root = Paths.get(serverDir);
                }
            } catch (final Throwable ignored) {
                // 独立 JVM 无宿主环境：退回当前工作目录（自测用 mcchajian.storage.dir 覆盖）。
            }
        }
        if (root == null) {
            root = Paths.get(".").toAbsolutePath();
        }
        return root.resolve("data");
    }

    /** 规范化存储 id；非法（含大写/非法字符）抛 {@link IllegalArgumentException}。 */
    public static String normalizeId(final String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("存储 id 不能为空");
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        if (!s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
            throw new IllegalArgumentException("非法存储 id: " + raw
                    + "（期望 namespace:path，如 probe:test）");
        }
        return s;
    }

    private static String namespaceOf(final String id) {
        final int colon = id.indexOf(':');
        return id.substring(0, colon);
    }

    private static String pathOf(final String id) {
        return id.substring(id.indexOf(':') + 1);
    }

    /** 某存储 id 对应的磁盘文件。 */
    public static Path fileFor(final String rawId) {
        return dataDir().resolve("command_storage_" + namespaceOf(normalizeId(rawId)) + ".dat");
    }

    private static byte[] gzip(final byte[] raw) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length + 32);
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private static byte[] gunzip(final byte[] data) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 2 + 32);
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
            final byte[] buf = new byte[8192];
            int n;
            while ((n = gz.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    /** 读磁盘上的命名空间 data compound（缺失 → 新空 compound）。 */
    private static Nbt.CompoundTag loadNamespace(final String namespace) {
        final Path file = dataDir().resolve("command_storage_" + namespace + ".dat");
        if (!Files.isRegularFile(file)) {
            return new Nbt.CompoundTag();
        }
        try {
            final byte[] raw = gunzip(Files.readAllBytes(file));
            if (raw.length < 4 || raw[0] != Nbt.TAG_COMPOUND) {
                throw new IOException("根不是 compound NBT（" + raw.length + " 字节）");
            }
            // 兼容带根名（标准 NBT 文件：u16 根名长度 + 根名）与无根名（u8 tag + payload）。
            final int nameLen = ((raw[1] & 0xFF) << 8) | (raw[2] & 0xFF);
            byte[] unnamed;
            if (raw.length >= 3 + nameLen && (raw.length == 3 + nameLen + 1 || raw[3 + nameLen] != 0x00
                    || nameLen == 0)) {
                unnamed = new byte[1 + raw.length - (3 + nameLen)];
                unnamed[0] = Nbt.TAG_COMPOUND;
                System.arraycopy(raw, 3 + nameLen, unnamed, 1, raw.length - (3 + nameLen));
            } else {
                unnamed = raw;
            }
            final Nbt.Tag root = Nbt.fromBytes(unnamed);
            if (!(root instanceof Nbt.CompoundTag)) {
                throw new IOException("根不是 compound");
            }
            final Nbt.Tag data = ((Nbt.CompoundTag) root).get("data");
            if (data instanceof Nbt.CompoundTag) {
                return (Nbt.CompoundTag) data;
            }
            if (data == null) {
                return new Nbt.CompoundTag();
            }
            throw new IOException("data 标签不是 compound");
        } catch (final IOException | RuntimeException ex) {
            throw new IllegalStateException("命令存储文件不可读: " + file + " (" + ex + ")");
        }
    }

    private static Nbt.CompoundTag namespaceData(final String namespace) {
        Nbt.CompoundTag data = NAMESPACE_DATA.get(namespace);
        if (data == null) {
            data = loadNamespace(namespace);
            NAMESPACE_DATA.put(namespace, data);
        }
        return data;
    }

    /**
     * 读取存储（只读）：返回该 id 对应的 compound；不存在时返回新的空 compound（不落盘、不污染缓存）。
     */
    public static synchronized Nbt.CompoundTag peek(final String rawId) {
        final String id = normalizeId(rawId);
        final Nbt.CompoundTag data = namespaceData(namespaceOf(id));
        final Nbt.Tag tag = data.get(pathOf(id));
        if (tag == null) {
            return new Nbt.CompoundTag();
        }
        if (!(tag instanceof Nbt.CompoundTag)) {
            throw new IllegalStateException("存储 " + id + " 的根不是 compound（"
                    + Snbt.typeName(tag) + "）");
        }
        return (Nbt.CompoundTag) tag;
    }

    /**
     * 打开存储用于修改：不存在时在缓存中创建（{@code data.<path> = {}}）；调用方修改后必须
     * 调 {@link #save(String)}。失败路径（如非法路径/类型）请用 {@link #peek(String)} 先校验，
     * 或调用 {@link #reload(String)} 丢弃未落盘改动。
     */
    public static synchronized Nbt.CompoundTag open(final String rawId) {
        final String id = normalizeId(rawId);
        final String ns = namespaceOf(id);
        final String path = pathOf(id);
        final Nbt.CompoundTag data = namespaceData(ns);
        final Nbt.Tag tag = data.get(path);
        if (tag instanceof Nbt.CompoundTag) {
            return (Nbt.CompoundTag) tag;
        }
        if (tag != null) {
            throw new IllegalStateException("存储 " + id + " 的根不是 compound（"
                    + Snbt.typeName(tag) + "）");
        }
        final Nbt.CompoundTag created = new Nbt.CompoundTag();
        data.put(path, created);
        return created;
    }

    /** 丢弃某 id 的缓存（未落盘改动丢弃，下次从磁盘重读）。 */
    public static synchronized void reload(final String rawId) {
        NAMESPACE_DATA.remove(namespaceOf(normalizeId(rawId)));
    }

    /** 原子写回某存储 id 所在命名空间文件；失败抛 {@link IllegalStateException}。 */
    public static synchronized void save(final String rawId) {
        final String id = normalizeId(rawId);
        final String ns = namespaceOf(id);
        final Nbt.CompoundTag data = namespaceData(ns);
        final Nbt.CompoundTag root = new Nbt.CompoundTag();
        root.put("data", data);
        final Path dir = dataDir();
        final Path file = dir.resolve("command_storage_" + ns + ".dat");
        final Path tmp = dir.resolve("command_storage_" + ns + ".dat.tmp");
        try {
            Files.createDirectories(dir);
            final byte[] unnamed = Nbt.toBytes(root); // 0x0A + payload
            final byte[] named = new byte[unnamed.length + 2];
            named[0] = unnamed[0];
            named[1] = 0; // 根名长度 u16 = 0
            named[2] = 0;
            System.arraycopy(unnamed, 1, named, 3, unnamed.length - 1);
            Files.write(tmp, gzip(named));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (final IOException atomicFailed) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            System.out.println("[data] 命令存储已写回: " + file);
        } catch (final IOException ex) {
            throw new IllegalStateException("命令存储写回失败: " + file + " (" + ex + ")");
        }
    }

    /** 自测/切换世界用：清空缓存（不写盘）。 */
    public static synchronized void resetForTest() {
        NAMESPACE_DATA.clear();
    }

    /** 仅诊断：当前缓存的命名空间（不保证落盘）。 */
    public static synchronized java.util.Set<String> cachedNamespaces() {
        return new java.util.HashSet<String>(NAMESPACE_DATA.keySet());
    }

    /** 测试辅助：存储目录的字符串形式。 */
    public static String describeDir() {
        return dataDir().toAbsolutePath().toString();
    }

    @SuppressWarnings("unused")
    private static byte[] utf8(final String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
