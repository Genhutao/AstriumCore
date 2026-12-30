package com.mcchajian.rt.playerdata;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * L-P1-04：玩家数据子系统的 <b>Java → C++ 唯一入口</b>（JNI）。
 *
 * <p>封禁 / 白名单 / 玩家存档 / 统计的唯一权威实现都在 native 侧
 * （{@code native/src/world/bans.cpp}、{@code native/src/world/playerdata.cpp}）：
 * 登录路径（C++ acceptor）与 Bukkit API（Java）读同一份内存快照、写同一套文件，
 * 不会出现"Java 与 C++ 各解析一份、结果不一致"的分裂。
 *
 * <h2>native 绑定方式（宿主优先 / 独立运行回退）</h2>
 * <ol>
 *   <li>宿主进程里 bridge DLL 已随宿主加载，但宿主没有为 {@code NativePlayerData}
 *       做 {@code RegisterNatives}（host 写域不在本任务）；因此先探测，失败后
 *       {@link System#load(String)} 同一份 bridge DLL —— Windows 返回同一模块句柄，
 *       JVM 随即按 JNI 短名（{@code Java_com_mcchajian_rt_playerdata_...}）自动绑定
 *       导出符号。</li>
 *   <li>DLL 路径探测顺序：{@code -Dmcchajian.bridge.library} →
 *       {@code MCCHAJIAN_BRIDGE_LIBRARY} / {@code MCCHAJIAN_BRIDGE_LIB} →
 *       宿主 exe 同目录（{@link ProcessHandle#info()}）→ 仓库相对构建目录。</li>
 * </ol>
 * 绑定失败不抛静态初始化错误（避免拖垮整个运行时），而是在第一次实际调用时抛
 * {@link IllegalStateException} 并带上探测记录 —— 绝不静默返回假数据。
 */
public final class NativePlayerData {

    private NativePlayerData() {
    }

    // ==================================================================
    //  绑定状态
    // ==================================================================
    private static final Object LOCK = new Object();
    private static final StringBuilder NOTES = new StringBuilder();
    private static volatile boolean bound;
    private static volatile boolean probed;
    private static volatile String bindFailure;

    /** native 绑定是否就绪（懒探测；永不抛异常）。 */
    public static boolean available() {
        // 独立 JVM（无宿主标记且无服务端根目录）里即使能 System.load 到 bridge DLL，
        // 也没有宿主进程的 bans/playerdata 数据源（无服务端根目录）。明确报不可用，
        // 让命令层走"data source unavailable ... not faking success"路径。
        final String dir = serverDir();
        final boolean hostContext = System.getenv("MCCHAJIAN_ENTITY_POOL") != null;
        if ((dir == null || dir.isEmpty()) && !hostContext) {
            return false;
        }
        ensureBound();
        return bound;
    }

    /** 绑定诊断（含每次失败原因，便于排查 DLL 路径）。 */
    public static String bindStatus() {
        ensureBound();
        synchronized (LOCK) {
            return (bound ? "bound" : "unbound") + (NOTES.length() == 0 ? "" : " | " + NOTES);
        }
    }

    private static void ensureBound() {
        if (bound || probed) {
            return;
        }
        synchronized (LOCK) {
            if (bound || probed) {
                return;
            }
            probed = true;
            if (probe()) {
                return;
            }
            note("host prebind probe failed (host did not RegisterNatives this class)");
            for (final String candidate : libraryCandidates()) {
                if (candidate == null || candidate.isEmpty()) {
                    continue;
                }
                try {
                    System.load(candidate);
                    if (probe()) {
                        note("System.load(" + candidate + ")");
                        return;
                    }
                } catch (final Throwable t) {
                    note("System.load(" + candidate + "): " + oneLine(t));
                }
            }
            try {
                System.loadLibrary("mcchajian_bridge");
                if (probe()) {
                    note("System.loadLibrary(mcchajian_bridge)");
                    return;
                }
            } catch (final Throwable t) {
                note("System.loadLibrary(mcchajian_bridge): " + oneLine(t));
            }
            bindFailure = "native bridge 绑定失败：" + bindStatus();
        }
    }

    /** 调一个无害 native 方法确认绑定。 */
    private static boolean probe() {
        try {
            // native playerdataLastError：C++ 侧任何情况下都返回非 null 字符串。
            final String probe = nativePlayerdataLastError();
            if (probe != null) {
                bound = true;
                return true;
            }
        } catch (final UnsatisfiedLinkError notBound) {
            // 预期：宿主未注册时首次探测会到这里
        }
        return false;
    }

    private static void note(final String text) {
        synchronized (LOCK) {
            if (NOTES.length() != 0) {
                NOTES.append(" | ");
            }
            NOTES.append(text);
        }
    }

    private static String oneLine(final Throwable t) {
        final String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg.replace('\n', ' '));
    }

    private static String[] libraryCandidates() {
        final java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        addCandidate(out, System.getProperty("mcchajian.bridge.library"));
        addCandidate(out, System.getenv("MCCHAJIAN_BRIDGE_LIBRARY"));
        addCandidate(out, System.getenv("MCCHAJIAN_BRIDGE_LIB"));
        final String fileName;
        final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            fileName = "mcchajian_bridge.dll";
        } else if (os.contains("mac")) {
            fileName = "libmcchajian_bridge.dylib";
        } else {
            fileName = "libmcchajian_bridge.so";
        }
        try {
            final Optional<String> command = ProcessHandle.current().info().command();
            if (command.isPresent()) {
                final Path exe = Path.of(command.get());
                final Path dir = exe.getParent();
                if (dir != null) {
                    final Path sibling = dir.resolve(fileName);
                    if (Files.isRegularFile(sibling)) {
                        addCandidate(out, sibling.toString());
                    }
                }
            }
        } catch (final Throwable t) {
            note("host-exe sibling probe: " + oneLine(t));
        }
        // 独立运行（自测）回退：仓库相对构建目录
        addCandidate(out, "build/native/msvc-x64-debug/" + fileName);
        addCandidate(out, "build/native/msvc-x64-rel/" + fileName);
        return out.toArray(new String[0]);
    }

    private static void addCandidate(final java.util.Set<String> out, final String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        try {
            Path candidate = Path.of(path);
            if (!candidate.isAbsolute()) {
                candidate = candidate.toAbsolutePath();
            }
            out.add(candidate.normalize().toString());
        } catch (final RuntimeException invalid) {
            out.add(path);
        }
    }

    /** 若绑定失败则抛带诊断的异常（不返回假数据）。 */
    private static void requireBound() {
        ensureBound();
        if (!bound) {
            throw new IllegalStateException(bindFailure != null ? bindFailure : bindStatus());
        }
    }

    // ==================================================================
    //  native 方法声明（绑定由 ensureBound 完成；不要 System.loadLibrary 直接调用）
    // ==================================================================
    private static native int nativeInit(String serverDir, String levelName,
                                         int whiteListEnabled);

    private static native int nativeBansReload();

    private static native String nativeBansLastError();

    private static native String nativePlayerdataLastError();

    private static native int nativeLoginCheck(String uuid, String name, String ip);

    private static native String nativeDescribeDenial(int code, String uuid, String name,
                                                      String ip);

    private static native boolean nativeIsPlayerBanned(String uuid, String name);

    private static native boolean nativeIsIpBanned(String ip);

    private static native int nativeBansCounts(int[] out);

    private static native int nativeAddPlayerBan(String uuid, String name, String source,
                                                 String reason, long expiresMs);

    private static native int nativeAddPlayerBanFull(String uuid, String name, String source,
                                                     String reason, long createdMs,
                                                     long expiresMs);

    private static native int nativeRemovePlayerBan(String uuid);

    private static native int nativeAddIpBan(String ip, String source, String reason,
                                             long expiresMs);

    private static native int nativeAddIpBanFull(String ip, String source, String reason,
                                                 long createdMs, long expiresMs);

    private static native int nativeRemoveIpBan(String ip);

    private static native String[] nativeListPlayerBans();

    private static native String[] nativeListIpBans();

    private static native String[] nativeListWhitelist();

    private static native boolean nativeWhitelistContains(String uuid, String name);

    private static native int nativeWhitelistAdd(String uuid, String name);

    private static native int nativeWhitelistRemove(String uuid);

    private static native boolean nativeWhiteListEnabled();

    private static native int nativeSetWhiteList(boolean enabled);

    private static native long nativeBenchLoginCheck(String uuid, String name, String ip,
                                                     int iterations);

    private static native String[] nativePlayerdataRead(String uuid);

    private static native byte[] nativePlayerdataValues(String uuid);

    private static native boolean nativePlayerdataExists(String uuid);

    private static native String nativePlayerdataPath(int kind, String uuid);

    private static native long nativePlayerdataBenchRead(String path, int iterations);

    private static native String nativeUsercacheName(String uuid);

    private static native String nativeUsercacheUuid(String name);

    private static native int nativeStatsGet(String uuid, String category, String key);

    private static native int nativeStatsSet(String uuid, String category, String key,
                                             int value);

    private static native int nativeStatsCount(String uuid);

    private static native boolean nativeStatsExists(String uuid);

    // ==================================================================
    //  初始化（数据目录 = server.properties 同目录 + level-name）
    // ==================================================================
    private static final Object INIT_LOCK = new Object();
    private static volatile boolean initialized;
    private static volatile int initRc;

    /** 数据源根目录：{@code MCCHAJIAN_SERVER_PROPS} 的父目录；未配置 = ""（当前目录）。 */
    public static String serverDir() {
        final String props = System.getenv("MCCHAJIAN_SERVER_PROPS");
        if (props == null || props.isEmpty()) {
            final String dir = System.getenv("MCCHAJIAN_SERVER_DIR");
            return dir == null ? "" : dir;
        }
        final int slash = Math.max(props.lastIndexOf('/'), props.lastIndexOf('\\'));
        return slash < 0 ? "" : props.substring(0, slash);
    }

    /** 世界名（{@code MCCHAJIAN_LEVEL_NAME}，默认 world）。 */
    public static String levelName() {
        final String level = System.getenv("MCCHAJIAN_LEVEL_NAME");
        return (level == null || level.isEmpty()) ? "world" : level;
    }

    /** 懒初始化 native 数据源（幂等；返回 native 初始化码，0 = OK）。 */
    public static int ensureInitialized() {
        if (initialized) {
            return initRc;
        }
        synchronized (INIT_LOCK) {
            if (initialized) {
                return initRc;
            }
            // 独立 JVM（无宿主/无服务端根目录）下没有 bans/playerdata 数据源：
            // 明确报不可用，而不是让原生层在无宿主标记的进程里做路径初始化。
            // 宿主进程必在 JVM 创建前导出 MCCHAJIAN_ENTITY_POOL（main.cpp），因此
            // 宿主路径（即使未配置 server.properties）行为保持不变。
            final String dir = serverDir();
            if ((dir == null || dir.isEmpty())
                    && System.getenv("MCCHAJIAN_ENTITY_POOL") == null) {
                throw new IllegalStateException(
                        "native bans/playerdata data source unavailable: standalone JVM "
                        + "without a host server root (MCCHAJIAN_SERVER_DIR / "
                        + "MCCHAJIAN_SERVER_PROPS and MCCHAJIAN_ENTITY_POOL are not set)");
            }
            requireBound();
            // whiteListEnabled = -1：由 native 读 MCCHAJIAN_WHITE_LIST（server.properties 的
            // white-list 由宿主发布）；运行期 Server#setWhitelist 走 nativeSetWhiteList 覆盖。
            initRc = nativeInit(dir, levelName(), -1);
            initialized = true;
            return initRc;
        }
    }

    // ==================================================================
    //  封禁 / 白名单 / 登录检查（给 PlayerBans 用的薄封装）
    // ==================================================================
    static int loginCheck(final String uuid, final String name, final String ip) {
        ensureInitialized();
        return nativeLoginCheck(uuid, name, ip);
    }

    static String describeDenial(final int code, final String uuid, final String name,
                                 final String ip) {
        ensureInitialized();
        return nativeDescribeDenial(code, uuid, name, ip);
    }

    static boolean isPlayerBanned(final String uuid, final String name) {
        ensureInitialized();
        return nativeIsPlayerBanned(uuid, name);
    }

    static boolean isIpBanned(final String ip) {
        ensureInitialized();
        return nativeIsIpBanned(ip);
    }

    static int[] counts() {
        ensureInitialized();
        final int[] out = new int[3];
        nativeBansCounts(out);
        return out;
    }

    static int addPlayerBan(final String uuid, final String name, final String source,
                            final String reason, final long expiresMs) {
        ensureInitialized();
        return nativeAddPlayerBan(uuid, name, source, reason, expiresMs);
    }

    static int addPlayerBanFull(final String uuid, final String name, final String source,
                                final String reason, final long createdMs,
                                final long expiresMs) {
        ensureInitialized();
        return nativeAddPlayerBanFull(uuid, name, source, reason, createdMs, expiresMs);
    }

    static int removePlayerBan(final String uuid) {
        ensureInitialized();
        return nativeRemovePlayerBan(uuid);
    }

    static int addIpBan(final String ip, final String source, final String reason,
                        final long expiresMs) {
        ensureInitialized();
        return nativeAddIpBan(ip, source, reason, expiresMs);
    }

    static int addIpBanFull(final String ip, final String source, final String reason,
                            final long createdMs, final long expiresMs) {
        ensureInitialized();
        return nativeAddIpBanFull(ip, source, reason, createdMs, expiresMs);
    }

    static int removeIpBan(final String ip) {
        ensureInitialized();
        return nativeRemoveIpBan(ip);
    }

    static String[] listPlayerBans() {
        ensureInitialized();
        return nativeListPlayerBans();
    }

    static String[] listIpBans() {
        ensureInitialized();
        return nativeListIpBans();
    }

    static String[] listWhitelist() {
        ensureInitialized();
        return nativeListWhitelist();
    }

    static boolean whitelistContains(final String uuid, final String name) {
        ensureInitialized();
        return nativeWhitelistContains(uuid, name);
    }

    static int whitelistAdd(final String uuid, final String name) {
        ensureInitialized();
        return nativeWhitelistAdd(uuid, name);
    }

    static int whitelistRemove(final String uuid) {
        ensureInitialized();
        return nativeWhitelistRemove(uuid);
    }

    static boolean whiteListEnabled() {
        ensureInitialized();
        return nativeWhiteListEnabled();
    }

    static int setWhiteList(final boolean enabled) {
        ensureInitialized();
        return nativeSetWhiteList(enabled);
    }

    static String bansLastError() {
        ensureInitialized();
        final String error = nativeBansLastError();
        return error == null ? "" : error;
    }

    static int bansReload() {
        ensureInitialized();
        return nativeBansReload();
    }

    static long benchLoginCheck(final String uuid, final String name, final String ip,
                                final int iterations) {
        ensureInitialized();
        return nativeBenchLoginCheck(uuid, name, ip, iterations);
    }

    // ==================================================================
    //  玩家存档 / 统计 / usercache（给 PlayerAccounts / PlayerStatistics 用）
    // ==================================================================
    static String[] playerdataRead(final String uuid) {
        ensureInitialized();
        return nativePlayerdataRead(uuid);
    }

    static byte[] playerdataValues(final String uuid) {
        ensureInitialized();
        return nativePlayerdataValues(uuid);
    }

    static boolean playerdataExists(final String uuid) {
        ensureInitialized();
        return nativePlayerdataExists(uuid);
    }

    static String playerdataPath(final String uuid) {
        ensureInitialized();
        return nativePlayerdataPath(0, uuid);
    }

    static String statsPath(final String uuid) {
        ensureInitialized();
        return nativePlayerdataPath(1, uuid);
    }

    static String playerdataDir() {
        ensureInitialized();
        return nativePlayerdataPath(0, null);
    }

    static long benchPlayerdataRead(final String path, final int iterations) {
        ensureInitialized();
        return nativePlayerdataBenchRead(path, iterations);
    }

    static String usercacheName(final String uuid) {
        ensureInitialized();
        return nativeUsercacheName(uuid);
    }

    static String usercacheUuid(final String name) {
        ensureInitialized();
        return nativeUsercacheUuid(name);
    }

    static int statsGet(final String uuid, final String category, final String key) {
        ensureInitialized();
        return nativeStatsGet(uuid, category, key);
    }

    static int statsSet(final String uuid, final String category, final String key,
                        final int value) {
        ensureInitialized();
        return nativeStatsSet(uuid, category, key, value);
    }

    static int statsCount(final String uuid) {
        ensureInitialized();
        return nativeStatsCount(uuid);
    }

    static boolean statsExists(final String uuid) {
        ensureInitialized();
        return nativeStatsExists(uuid);
    }

    static String playerdataLastError() {
        ensureInitialized();
        final String error = nativePlayerdataLastError();
        return error == null ? "" : error;
    }

    /** 反射探测类是否已由宿主 RegisterNatives 绑定（不走 native 方法本身）。 */
    static boolean hostBoundByReflection() {
        try {
            final Method m = NativePlayerData.class.getDeclaredMethod("nativePlayerdataLastError");
            return !m.getDeclaringClass().equals(Object.class);
        } catch (final Throwable ignored) {
            return false;
        }
    }
}
