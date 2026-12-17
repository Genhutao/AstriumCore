package com.mcchajian.rt.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jdk.jfr.Recording;

/**
 * JFR（JDK Flight Recorder）录制的进程内管理器，供 {@code /jfr} 与 {@code /perf} 共用。
 *
 * <p>使用真实 {@link jdk.jfr.Recording}：抓取的是本 JVM 的真实运行数据，落盘为真实的
 * {@code .jfr} 二进制（文件头魔数 {@code FLR\0}，可由 JDK 自带 {@code jfr} 工具读取）。
 * 不伪造记录、不在录制失败时声称成功。
 *
 * <p><b>输出目录</b>：{@code debug/}（相对"服务器根目录"；根目录取
 * {@link com.mcchajian.rt.playerdata.NativePlayerData#serverDir()}，为空时用当前工作目录；
 * 自测可用系统属性 {@code mcchajian.debug.dir} 覆盖）。相对文件名一律解析到该目录下，
 * 绝对路径按原样使用。
 *
 * <p><b>线程</b>：命令在宿主 tick 线程执行；录制停止/关闭是阻塞式 JFR 调用（毫秒级），
 * 所有方法在锁内串行化。{@link #stopAll()} 在服务器关闭路径调用，回收未停止的录制。
 */
public final class JfrRecordings {

    /** 一次落盘的结果：file 为 null 表示未配置/未写文件；bytes 为 -1。 */
    public record Written(Path file, long bytes) {
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Entry> ACTIVE = new LinkedHashMap<String, Entry>();

    private static final class Entry {
        final String name;
        final Recording recording;
        final Path file;

        Entry(final String name, final Recording recording, final Path file) {
            this.name = name;
            this.recording = recording;
            this.file = file;
        }
    }

    private JfrRecordings() {
    }

    /** JFR API 是否可用（JDK 21 标准包含；缺失时如实报告，不伪造文件）。 */
    public static boolean isAvailable() {
        try {
            Class.forName("jdk.jfr.Recording");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** debug 输出根目录（不存在则创建；创建失败仍返回路径，由写入方报错）。 */
    public static Path debugDir() {
        Path root;
        final String override = System.getProperty("mcchajian.debug.dir");
        if (override != null && !override.isEmpty()) {
            root = Paths.get(override);
        } else {
            String serverDir;
            try {
                serverDir = com.mcchajian.rt.playerdata.NativePlayerData.serverDir();
            } catch (Throwable t) {
                serverDir = "";
            }
            root = (serverDir == null || serverDir.isEmpty()) ? Paths.get(".") : Paths.get(serverDir);
        }
        final Path debug = root.resolve("debug");
        try {
            Files.createDirectories(debug);
        } catch (IOException ignored) {
            // 留给实际写入时报错（诚实失败，不静默）。
        }
        return debug;
    }

    /** 文件名解析：相对路径 → {@code debug/<name>}；绝对路径原样。 */
    public static Path resolveFile(final String filename) {
        final Path path = Paths.get(filename);
        return path.isAbsolute() ? path : debugDir().resolve(filename);
    }

    /**
     * 开始录制。
     *
     * @throws IllegalStateException 同名录制已在运行，或 JFR 不可用
     * @throws IOException           录制无法启动
     */
    public static Path start(final String name, final String filename) throws IOException {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("recording name is empty");
        }
        synchronized (LOCK) {
            if (!isAvailable()) {
                throw new IllegalStateException("JFR (jdk.jfr) is not available in this JVM");
            }
            if (ACTIVE.containsKey(name)) {
                throw new IllegalStateException("already running");
            }
            final Recording recording = new Recording();
            try {
                recording.setName(name);
                recording.start();
            } catch (RuntimeException | LinkageError ex) {
                try {
                    recording.close();
                } catch (RuntimeException ignored) {
                    // 关闭失败不覆盖原始启动错误。
                }
                throw new IOException("JFR recording could not start: " + describe(ex), ex);
            }
            final Path file = (filename == null || filename.isEmpty()) ? null : resolveFile(filename);
            ACTIVE.put(name, new Entry(name, recording, file));
            return file;
        }
    }

    /**
     * 停止录制并（若配置了文件）落盘。
     *
     * @param filenameOverride 非 null 时覆盖 start 时记录的文件名
     * @return 落盘结果；未配置文件时 {@code Written(null, -1)}
     * @throws IllegalStateException 该名字没有运行中的录制
     * @throws IOException           写文件失败（录制仍会被关闭/移除）
     */
    public static Written stop(final String name, final String filenameOverride) throws IOException {
        final Entry entry;
        synchronized (LOCK) {
            entry = ACTIVE.remove(name);
        }
        if (entry == null) {
            throw new IllegalStateException("not running");
        }
        final Path file = filenameOverride != null && !filenameOverride.isEmpty()
                ? resolveFile(filenameOverride) : entry.file;
        try {
            entry.recording.stop();
            if (file == null) {
                return new Written(null, -1L);
            }
            return new Written(file, dumpTo(entry.recording, file));
        } finally {
            try {
                entry.recording.close();
            } catch (RuntimeException ignored) {
                // close 失败不影响已经写出的文件。
            }
        }
    }

    /**
     * 把仍在运行的录制当前数据落盘（录制继续运行）。
     *
     * @param filenameOverride 非 null 时覆盖 start 时记录的文件名；否则用 start 的文件名，
     *                         都没有时用 {@code debug/<name>.jfr}
     * @throws IllegalStateException 该名字没有运行中的录制
     * @throws IOException           写文件失败
     */
    public static Written dump(final String name, final String filenameOverride) throws IOException {
        final Entry entry;
        synchronized (LOCK) {
            entry = ACTIVE.get(name);
        }
        if (entry == null) {
            throw new IllegalStateException("not running");
        }
        final Path file;
        if (filenameOverride != null && !filenameOverride.isEmpty()) {
            file = resolveFile(filenameOverride);
        } else if (entry.file != null) {
            file = entry.file;
        } else {
            file = resolveFile(name + ".jfr");
        }
        return new Written(file, dumpTo(entry.recording, file));
    }

    /** 当前活动录制名列表（按启动顺序）。 */
    public static List<String> activeNames() {
        synchronized (LOCK) {
            return new ArrayList<String>(ACTIVE.keySet());
        }
    }

    /** 关闭路径：停止并回收全部录制（不落盘；未配置文件的录制没有可写内容）。 */
    public static void stopAll() {
        final List<Entry> entries;
        synchronized (LOCK) {
            entries = new ArrayList<Entry>(ACTIVE.values());
            ACTIVE.clear();
        }
        for (final Entry entry : entries) {
            try {
                entry.recording.stop();
            } catch (RuntimeException ignored) {
                // 关闭路径尽力而为。
            }
            try {
                entry.recording.close();
            } catch (RuntimeException ignored) {
                // 同上。
            }
        }
    }

    private static long dumpTo(final Recording recording, final Path file) throws IOException {
        final Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try {
            recording.dump(file);
        } catch (RuntimeException | LinkageError ex) {
            throw new IOException("JFR dump failed: " + describe(ex), ex);
        }
        return Files.size(file);
    }

    private static String describe(final Throwable t) {
        if (t == null) {
            return "unknown error";
        }
        final String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null || message.isEmpty()
                ? "" : ": " + message);
    }
}
