package com.mcchajian.rt.config;

import java.util.Locale;

/**
 * 服务器配置快照（{@code server.properties} 的 Java 侧读取端）。
 *
 * <h2>为什么这里不解析文件</h2>
 * <p>{@code server.properties} 的解析<b>只有一份实现</b>，在 C++：
 * {@code native/src/world/serverprops.{h,cpp}}（宿主 {@code main.cpp} 在创建 JVM
 * <b>之前</b>解析一次并缓存）。宿主把已校验的关键字段经环境变量发布给 Java，本类
 * 只做"读 env → 类型化快照"，<b>不再解析 properties 文本</b>（不产生第二份格式实现，
 * 也不在启动路径上重复做字符串解析）。
 *
 * <h2>env 契约（与 {@code native/src/host/main.cpp} 补丁逐字一致）</h2>
 * <pre>
 * MCCHAJIAN_SERVER_PROPS             = server.properties 路径（仅诊断/证明来源）
 * MCCHAJIAN_SERVER_PORT              = server-port            （int 1..65535）
 * MCCHAJIAN_SERVER_IP                = server-ip              （字符串，可为空）
 * MCCHAJIAN_MAX_PLAYERS              = max-players            （int 0..1000000）
 * MCCHAJIAN_MOTD                     = motd                   （字符串，保留尾随空白）
 * MCCHAJIAN_VIEW_DISTANCE            = view-distance          （int 2..32）
 * MCCHAJIAN_SIMULATION_DISTANCE      = simulation-distance    （int 2..32）
 * MCCHAJIAN_ONLINE_MODE              = online-mode            （true|false）
 * MCCHAJIAN_ALLOW_FLIGHT             = allow-flight           （true|false）
 * MCCHAJIAN_GAMEMODE                 = gamemode               （survival|creative|adventure|spectator）
 * MCCHAJIAN_DIFFICULTY               = difficulty             （peaceful|easy|normal|hard）
 * MCCHAJIAN_LEVEL_NAME               = level-name             （字符串）
 * MCCHAJIAN_WHITE_LIST               = white-list             （true|false）
 * MCCHAJIAN_ENABLE_COMMAND_BLOCK     = enable-command-block   （true|false）
 * MCCHAJIAN_PVP                      = pvp                    （true|false）
 * </pre>
 *
 * <p><b>语义区分（铁律：不伪造）</b>
 * <ul>
 *   <li>{@link Status#UNCONFIGURED}：宿主没有以 {@code --server-properties} 启动
 *       （env {@code MCCHAJIAN_SERVER_PROPS} 不存在）—— 此时各字段的 {@code has*}
 *       只可能来自 CLI 显式参数（如 {@code --max-players}/{@code --motd}）；</li>
 *   <li>{@link Status#CONFIGURED}：宿主解析过配置文件；某个 {@code has*} 为
 *       {@code false} 表示"文件里没写这个键"，调用方必须按"未配置"处理，
 *       <b>绝不回落到 vanilla 默认值冒充已配置</b>。</li>
 * </ul>
 *
 * <p>线程模型：env 在 JVM 创建后不可变，快照进程内单例缓存（{@link #get()}），
 * 查询是纯字段读取（&lt; 10 ns）；{@link #reload()} 仅为自测/未来热重载预留。
 */
public final class ServerProperties {

    /** 宿主发布的 server.properties 路径（"是否解析过配置文件"的判据）。 */
    public static final String ENV_PATH = "MCCHAJIAN_SERVER_PROPS";
    public static final String ENV_SERVER_PORT = "MCCHAJIAN_SERVER_PORT";
    public static final String ENV_SERVER_IP = "MCCHAJIAN_SERVER_IP";
    public static final String ENV_MAX_PLAYERS = "MCCHAJIAN_MAX_PLAYERS";
    public static final String ENV_MOTD = "MCCHAJIAN_MOTD";
    public static final String ENV_VIEW_DISTANCE = "MCCHAJIAN_VIEW_DISTANCE";
    public static final String ENV_SIMULATION_DISTANCE = "MCCHAJIAN_SIMULATION_DISTANCE";
    public static final String ENV_ONLINE_MODE = "MCCHAJIAN_ONLINE_MODE";
    public static final String ENV_ALLOW_FLIGHT = "MCCHAJIAN_ALLOW_FLIGHT";
    public static final String ENV_GAMEMODE = "MCCHAJIAN_GAMEMODE";
    public static final String ENV_DIFFICULTY = "MCCHAJIAN_DIFFICULTY";
    public static final String ENV_LEVEL_NAME = "MCCHAJIAN_LEVEL_NAME";
    public static final String ENV_WHITE_LIST = "MCCHAJIAN_WHITE_LIST";
    public static final String ENV_ENABLE_COMMAND_BLOCK = "MCCHAJIAN_ENABLE_COMMAND_BLOCK";
    public static final String ENV_PVP = "MCCHAJIAN_PVP";

    /** 配置来源状态。 */
    public enum Status {
        /** 宿主解析过 server.properties（env 路径存在）。 */
        CONFIGURED,
        /** 宿主没有配置 server.properties（值只可能来自 CLI 显式参数）。 */
        UNCONFIGURED
    }

    private static volatile Snapshot cached;

    private ServerProperties() {
    }

    /** 进程级快照（首次调用加载；之后纯字段读取）。 */
    public static Snapshot get() {
        Snapshot snapshot = cached;
        if (snapshot == null) {
            synchronized (ServerProperties.class) {
                snapshot = cached;
                if (snapshot == null) {
                    snapshot = load();
                    cached = snapshot;
                }
            }
        }
        return snapshot;
    }

    /** 重新读取环境变量（env 在进程内不可变；仅供自测/未来热重载）。 */
    public static void reload() {
        synchronized (ServerProperties.class) {
            cached = load();
        }
    }

    private static Snapshot load() {
        final String path = envText(ENV_PATH);
        final Status status = (path == null) ? Status.UNCONFIGURED : Status.CONFIGURED;
        return new Snapshot(
                status,
                path,
                envInt(ENV_SERVER_PORT, 1, 65535),
                envRaw(ENV_SERVER_IP),
                envInt(ENV_MAX_PLAYERS, 0, 1000000),
                envRaw(ENV_MOTD),
                envInt(ENV_VIEW_DISTANCE, 2, 32),
                envInt(ENV_SIMULATION_DISTANCE, 2, 32),
                envBool(ENV_ONLINE_MODE),
                envBool(ENV_ALLOW_FLIGHT),
                envEnum(ENV_GAMEMODE, "survival", "creative", "adventure", "spectator"),
                envEnum(ENV_DIFFICULTY, "peaceful", "easy", "normal", "hard"),
                envRaw(ENV_LEVEL_NAME),
                envBool(ENV_WHITE_LIST),
                envBool(ENV_ENABLE_COMMAND_BLOCK),
                envBool(ENV_PVP));
    }

    // ---------------------------------------------------------------- env 读取
    /** 字符串原样读取（保留尾随空白；NUL 之前的内容原样）；env 缺失返回 null。 */
    private static String envRaw(final String name) {
        return System.getenv(name);
    }

    /** 路径类字符串：缺失或空串都视为"未配置"。 */
    private static String envText(final String name) {
        final String raw = System.getenv(name);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw;
    }

    /** 十进制整数（宿主已校验；这里再校验一次范围，防接线错误）。 */
    private static Integer envInt(final String name, final int min, final int max) {
        final String raw = System.getenv(name);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (final NumberFormatException ex) {
            throw new IllegalStateException(
                    "宿主发布的 " + name + " 不是整数：\"" + raw + "\"（接线错误，拒绝猜默认值）", ex);
        }
        if (value < min || value > max) {
            throw new IllegalStateException(
                    "宿主发布的 " + name + " 超出范围 " + min + ".." + max + "：\"" + raw + "\"");
        }
        return Integer.valueOf(value);
    }

    private static Boolean envBool(final String name) {
        final String raw = System.getenv(name);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(normalized)) {
            return Boolean.TRUE;
        }
        if ("false".equals(normalized)) {
            return Boolean.FALSE;
        }
        throw new IllegalStateException(
                "宿主发布的 " + name + " 不是 true|false：\"" + raw + "\"（接线错误，拒绝猜值）");
    }

    private static String envEnum(final String name, final String... allowed) {
        final String raw = envText(name);
        if (raw == null) {
            return null;
        }
        final String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (final String candidate : allowed) {
            if (candidate.equals(normalized)) {
                return candidate;
            }
        }
        throw new IllegalStateException(
                "宿主发布的 " + name + " 非法：\"" + raw + "\"（允许 " + String.join("|", allowed) + "）");
    }

    // ---------------------------------------------------------------- 快照
    /** 不可变配置快照；每个 {@code has*} 都必须先判再取（未配置 ≠ 默认值）。 */
    public static final class Snapshot {
        private final Status status;
        private final String path;
        private final Integer serverPort;
        private final String serverIp;
        private final Integer maxPlayers;
        private final String motd;
        private final Integer viewDistance;
        private final Integer simulationDistance;
        private final Boolean onlineMode;
        private final Boolean allowFlight;
        private final String gameMode;
        private final String difficulty;
        private final String levelName;
        private final Boolean whiteList;
        private final Boolean enableCommandBlock;
        private final Boolean pvp;

        private Snapshot(final Status status, final String path, final Integer serverPort,
                         final String serverIp, final Integer maxPlayers, final String motd,
                         final Integer viewDistance, final Integer simulationDistance,
                         final Boolean onlineMode, final Boolean allowFlight, final String gameMode,
                         final String difficulty, final String levelName, final Boolean whiteList,
                         final Boolean enableCommandBlock, final Boolean pvp) {
            this.status = status;
            this.path = path;
            this.serverPort = serverPort;
            this.serverIp = serverIp;
            this.maxPlayers = maxPlayers;
            this.motd = motd;
            this.viewDistance = viewDistance;
            this.simulationDistance = simulationDistance;
            this.onlineMode = onlineMode;
            this.allowFlight = allowFlight;
            this.gameMode = gameMode;
            this.difficulty = difficulty;
            this.levelName = levelName;
            this.whiteList = whiteList;
            this.enableCommandBlock = enableCommandBlock;
            this.pvp = pvp;
        }

        public Status status() {
            return status;
        }

        /** 是否解析过 server.properties（= {@link Status#CONFIGURED}）。 */
        public boolean configured() {
            return status == Status.CONFIGURED;
        }

        /** server.properties 路径（未配置时 null）。 */
        public String path() {
            return path;
        }

        public boolean hasServerPort() {
            return serverPort != null;
        }

        public int serverPort() {
            return serverPort == null ? -1 : serverPort.intValue();
        }

        public boolean hasServerIp() {
            return serverIp != null;
        }

        /** server-ip 原值（可为空串 = 监听全部；未配置时 null）。 */
        public String serverIp() {
            return serverIp;
        }

        public boolean hasMaxPlayers() {
            return maxPlayers != null;
        }

        public int maxPlayers() {
            return maxPlayers == null ? -1 : maxPlayers.intValue();
        }

        public boolean hasMotd() {
            return motd != null;
        }

        /** MOTD 原值（保留尾随空白；未配置时 null）。 */
        public String motd() {
            return motd;
        }

        public boolean hasViewDistance() {
            return viewDistance != null;
        }

        public int viewDistance() {
            return viewDistance == null ? -1 : viewDistance.intValue();
        }

        public boolean hasSimulationDistance() {
            return simulationDistance != null;
        }

        public int simulationDistance() {
            return simulationDistance == null ? -1 : simulationDistance.intValue();
        }

        public boolean hasOnlineMode() {
            return onlineMode != null;
        }

        public boolean onlineMode() {
            return onlineMode != null && onlineMode.booleanValue();
        }

        public boolean hasAllowFlight() {
            return allowFlight != null;
        }

        public boolean allowFlight() {
            return allowFlight != null && allowFlight.booleanValue();
        }

        public boolean hasGameMode() {
            return gameMode != null;
        }

        /** 规范小写名（survival/creative/adventure/spectator；未配置时 null）。 */
        public String gameMode() {
            return gameMode;
        }

        public boolean hasDifficulty() {
            return difficulty != null;
        }

        /** 规范小写名（peaceful/easy/normal/hard；未配置时 null）。 */
        public String difficulty() {
            return difficulty;
        }

        public boolean hasLevelName() {
            return levelName != null;
        }

        public String levelName() {
            return levelName;
        }

        public boolean hasWhiteList() {
            return whiteList != null;
        }

        public boolean whiteList() {
            return whiteList != null && whiteList.booleanValue();
        }

        public boolean hasEnableCommandBlock() {
            return enableCommandBlock != null;
        }

        public boolean enableCommandBlock() {
            return enableCommandBlock != null && enableCommandBlock.booleanValue();
        }

        public boolean hasPvp() {
            return pvp != null;
        }

        public boolean pvp() {
            return pvp != null && pvp.booleanValue();
        }

        /** 每个 {@code has*} 的键名清单（诊断用，不含值）。 */
        public java.util.List<String> configuredKeys() {
            final java.util.List<String> keys = new java.util.ArrayList<>();
            if (hasServerPort()) {
                keys.add("server-port");
            }
            if (hasServerIp()) {
                keys.add("server-ip");
            }
            if (hasMaxPlayers()) {
                keys.add("max-players");
            }
            if (hasMotd()) {
                keys.add("motd");
            }
            if (hasViewDistance()) {
                keys.add("view-distance");
            }
            if (hasSimulationDistance()) {
                keys.add("simulation-distance");
            }
            if (hasOnlineMode()) {
                keys.add("online-mode");
            }
            if (hasAllowFlight()) {
                keys.add("allow-flight");
            }
            if (hasGameMode()) {
                keys.add("gamemode");
            }
            if (hasDifficulty()) {
                keys.add("difficulty");
            }
            if (hasLevelName()) {
                keys.add("level-name");
            }
            if (hasWhiteList()) {
                keys.add("white-list");
            }
            if (hasEnableCommandBlock()) {
                keys.add("enable-command-block");
            }
            if (hasPvp()) {
                keys.add("pvp");
            }
            return java.util.Collections.unmodifiableList(keys);
        }

        @Override
        public String toString() {
            return "ServerProperties{status=" + status + ", path=" + path + ", keys="
                    + configuredKeys() + "}";
        }
    }
}
