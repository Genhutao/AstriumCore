package com.mcchajian.rt.playerdata;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * L-P1-04：离线玩家数据门面（{@link org.bukkit.OfflinePlayer} 的真实数据源）。
 *
 * <p>全部字段来自磁盘真实数据（native 解析，Java 不重复实现解析器）：
 * <ul>
 *   <li>{@code usercache.json} → UUID ↔ 名字；</li>
 *   <li>{@code world/playerdata/<uuid>.dat} → 首末登录/位置/血量/重生点/名字；</li>
 *   <li>{@code world/stats/<uuid>.json} → 统计（见 {@link PlayerStatistics}）。</li>
 * </ul>
 *
 * <p>{@link #profile(UUID)} 无存档时返回 {@link Profile#absent()}（不是编造默认值）；
 * 文件损坏时 native 返回错误文本，{@link Profile#getError()} 如实携带。
 */
public final class PlayerAccounts {

    private PlayerAccounts() {
    }

    /** 玩家档案快照（不可变值对象）。 */
    public static final class Profile {
        private static final Profile ABSENT = new Profile(new String[0], 1);

        private final boolean valid;
        private final String name;
        private final boolean hasName;
        private final long firstPlayedMs;
        private final boolean hasFirstPlayed;
        private final long lastPlayedMs;
        private final boolean hasLastPlayed;
        private final long lastLoginMs;
        private final boolean hasLastLogin;
        private final long lastSeenMs;
        private final boolean hasLastSeen;
        private final double health;
        private final boolean hasHealth;
        private final int foodLevel;
        private final boolean hasFoodLevel;
        private final int xpLevel;
        private final boolean hasXpLevel;
        private final double[] pos;
        private final boolean hasPos;
        private final int tagCount;
        private final boolean hasSpawn;
        private final int spawnX;
        private final int spawnY;
        private final int spawnZ;
        private final String spawnWorld;
        private final int gameType;
        private final boolean hasGameType;
        private final long nbtBytes;
        private final long fileSize;
        private final long fileMtimeMs;
        private final int xpTotal;
        private final boolean hasXpTotal;
        private final double xpP;
        private final boolean hasXpP;
        private final double[] rotation;
        private final boolean hasRotation;
        private final double foodSaturation;
        private final boolean hasFoodSaturation;
        private final int dimensionId;
        private final boolean hasDimension;
        private final String error;

        private Profile(final String[] flat, final int rc) {
            // 布局见 native playerdata.cpp append_profile_fields：
            // [0]=rc，之后依次为字段值/显式 has_* 标记（29 项），末位 = error。
            this.valid = rc == 0 && at(flat, 1, "0").equals("1");
            this.name = at(flat, 2, "");
            this.firstPlayedMs = parseLong(at(flat, 3, "0"));
            this.lastPlayedMs = parseLong(at(flat, 4, "0"));
            this.lastLoginMs = parseLong(at(flat, 5, "0"));
            this.lastSeenMs = parseLong(at(flat, 6, "0"));
            this.health = parseDouble(at(flat, 7, "0"));
            this.foodLevel = (int) parseLong(at(flat, 8, "0"));
            this.xpLevel = (int) parseLong(at(flat, 9, "0"));
            final double x = parseDouble(at(flat, 10, "0"));
            final double y = parseDouble(at(flat, 11, "0"));
            final double z = parseDouble(at(flat, 12, "0"));
            this.pos = new double[] {x, y, z};
            this.tagCount = (int) parseLong(at(flat, 13, "0"));
            this.hasSpawn = at(flat, 14, "0").equals("1");
            this.spawnX = (int) parseLong(at(flat, 15, "0"));
            this.spawnY = (int) parseLong(at(flat, 16, "0"));
            this.spawnZ = (int) parseLong(at(flat, 17, "0"));
            this.spawnWorld = at(flat, 18, "");
            this.gameType = (int) parseLong(at(flat, 19, "0"));
            this.nbtBytes = parseLong(at(flat, 20, "0"));
            this.fileSize = parseLong(at(flat, 21, "0"));
            this.fileMtimeMs = parseLong(at(flat, 22, "0"));
            this.xpTotal = (int) parseLong(at(flat, 23, "0"));
            this.xpP = parseDouble(at(flat, 24, "0"));
            final double yaw = parseDouble(at(flat, 25, "0"));
            final double pitch = parseDouble(at(flat, 26, "0"));
            this.rotation = new double[] {yaw, pitch};
            this.foodSaturation = parseDouble(at(flat, 27, "0"));
            this.error = at(flat, 28, "");
            this.hasName = at(flat, 29, "0").equals("1");
            this.hasFirstPlayed = at(flat, 30, "0").equals("1");
            this.hasLastPlayed = at(flat, 31, "0").equals("1");
            this.hasLastLogin = at(flat, 32, "0").equals("1");
            this.hasLastSeen = at(flat, 33, "0").equals("1");
            this.hasHealth = at(flat, 34, "0").equals("1");
            this.hasFoodLevel = at(flat, 35, "0").equals("1");
            this.hasXpLevel = at(flat, 36, "0").equals("1");
            this.hasPos = at(flat, 37, "0").equals("1");
            this.hasGameType = at(flat, 38, "0").equals("1");
            this.hasXpTotal = at(flat, 39, "0").equals("1");
            this.hasXpP = at(flat, 40, "0").equals("1");
            this.hasRotation = at(flat, 41, "0").equals("1");
            this.hasFoodSaturation = at(flat, 42, "0").equals("1");
            this.hasDimension = at(flat, 43, "0").equals("1");
            this.dimensionId = (int) parseLong(at(flat, 44, "0"));
        }

        private static String at(final String[] flat, final int index, final String fallback) {
            return flat != null && index < flat.length && flat[index] != null ? flat[index]
                                                                              : fallback;
        }

        public static Profile absent() {
            return ABSENT;
        }

        public boolean isValid() {
            return valid;
        }

        public String getNameOrNull() {
            return hasName && !name.isEmpty() ? name : null;
        }

        public String getName() {
            return name;
        }

        public boolean hasName() {
            return hasName;
        }

        public long getFirstPlayed() {
            return hasFirstPlayed ? firstPlayedMs : 0L;
        }

        public long getLastPlayed() {
            return hasLastPlayed ? lastPlayedMs : 0L;
        }

        public long getLastLogin() {
            return hasLastLogin ? lastLoginMs : 0L;
        }

        public long getLastSeen() {
            return hasLastSeen ? lastSeenMs : 0L;
        }

        public double getHealth() {
            return health;
        }

        public boolean hasHealth() {
            return hasHealth;
        }

        public int getFoodLevel() {
            return foodLevel;
        }

        public boolean hasFoodLevel() {
            return hasFoodLevel;
        }

        public int getXpLevel() {
            return xpLevel;
        }

        public boolean hasXpLevel() {
            return hasXpLevel;
        }

        public double[] getPos() {
            return pos;
        }

        public boolean hasPos() {
            return hasPos;
        }

        public int getTagCount() {
            return tagCount;
        }

        public boolean hasSpawn() {
            return hasSpawn;
        }

        public int getSpawnX() {
            return spawnX;
        }

        public int getSpawnY() {
            return spawnY;
        }

        public int getSpawnZ() {
            return spawnZ;
        }

        public String getSpawnWorld() {
            return spawnWorld;
        }

        public int getGameType() {
            return gameType;
        }

        public boolean hasGameType() {
            return hasGameType;
        }

        public long getNbtBytes() {
            return nbtBytes;
        }

        public long getFileSize() {
            return fileSize;
        }

        public long getFileMtimeMs() {
            return fileMtimeMs;
        }

        public int getXpTotal() {
            return xpTotal;
        }

        public double getXpP() {
            return xpP;
        }

        public double[] getRotation() {
            return rotation;
        }

        public double getFoodSaturation() {
            return foodSaturation;
        }

        public int getDimensionId() {
            return dimensionId;
        }

        public String getError() {
            return error;
        }
    }

    // ------------------------------------------------------------------ UUID / 名字
    /** 按名字查 UUID：先 usercache，再存档 lastKnownName 扫描；没有 = null（不编造）。 */
    public static UUID resolveUuid(final String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        final String cached = NativePlayerData.usercacheUuid(name);
        if (cached != null) {
            final UUID parsed = PlayerBans.parseUuid(cached);
            if (parsed != null) {
                return parsed;
            }
        }
        // 扫描 playerdata 的 lastKnownName（真实存档里有名字；不需要 usercache 完整）
        for (final UUID uuid : knownPlayerIds()) {
            final Profile profile = profile(uuid);
            if (profile.hasName() && profile.getName().equalsIgnoreCase(name)) {
                return uuid;
            }
        }
        return null;
    }

    /** 按 UUID 查名字：usercache → 存档 lastKnownName；没有 = null。 */
    public static String resolveName(final UUID uuid) {
        if (uuid == null) {
            return null;
        }
        final String cached = NativePlayerData.usercacheName(PlayerBans.uuidText(uuid));
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        final Profile profile = profile(uuid);
        return profile.getNameOrNull();
    }

    // ------------------------------------------------------------------ 档案
    /** 读存档档案（无存档 = {@link Profile#absent()}；损坏 = valid=false + error）。 */
    public static Profile profile(final UUID uuid) {
        final String uuidText = PlayerBans.uuidText(uuid);
        if (uuidText == null) {
            return Profile.absent();
        }
        final String[] flat = NativePlayerData.playerdataRead(uuidText);
        if (flat == null || flat.length < 2) {
            return Profile.absent();
        }
        final int rc = (int) parseLong(flat[0]);
        return new Profile(flat, rc);
    }

    /** 是否有 playerdata 存档（hasPlayedBefore 的数据源）。 */
    public static boolean hasPlayedBefore(final UUID uuid) {
        final String uuidText = PlayerBans.uuidText(uuid);
        return uuidText != null && NativePlayerData.playerdataExists(uuidText);
    }

    /** playerdata 目录（诊断/扫描；未配置时可能是相对路径）。 */
    public static String playerdataDir() {
        final String dir = NativePlayerData.playerdataDir();
        return dir == null ? "" : dir;
    }

    /** playerdata 档案路径（诊断）。 */
    public static io.papermc.paper.persistence.PersistentDataContainerView savedData(final UUID uuid) {
        byte[] values = NativePlayerData.playerdataValues(PlayerBans.uuidText(uuid));
        var data = new com.mcchajian.rt.entity.EntityValues(values);
        return new com.mcchajian.rt.inventory.PdcView(data.data());
    }

    public static String playerdataPath(final UUID uuid) {
        return NativePlayerData.playerdataPath(PlayerBans.uuidText(uuid));
    }

    /**
     * 扫描 playerdata 目录得到所有有存档的玩家 UUID（真实文件列表；目录不存在 = 空）。
     */
    public static List<UUID> knownPlayerIds() {
        final List<UUID> out = new ArrayList<>();
        final String dir = playerdataDir();
        if (dir.isEmpty()) {
            return out;
        }
        final Path path;
        try {
            path = Path.of(dir);
        } catch (final RuntimeException invalid) {
            return out;
        }
        if (!Files.isDirectory(path)) {
            return out;
        }
        try (java.util.stream.Stream<Path> stream = Files.list(path)) {
            final LinkedHashSet<UUID> unique = new LinkedHashSet<>();
            stream.forEach(file -> {
                final String fileName = file.getFileName().toString();
                if (!fileName.endsWith(".dat") || fileName.endsWith(".dat_old")) {
                    return;
                }
                final UUID uuid =
                        PlayerBans.parseUuid(fileName.substring(0, fileName.length() - 4));
                if (uuid != null) {
                    unique.add(uuid);
                }
            });
            out.addAll(unique);
        } catch (final java.io.IOException io) {
            // 目录读失败 → 返回已发现部分（不编造）
        }
        return out;
    }

    /** 全部已知玩家：playerdata 存档 ∪ usercache（去重，稳定顺序）。 */
    public static List<UUID> knownPlayers() {
        final LinkedHashSet<UUID> out = new LinkedHashSet<>(knownPlayerIds());
        for (final String[] entry : PlayerBans.whitelistEntries()) {
            final UUID parsed = PlayerBans.parseUuid(entry[0]);
            if (parsed != null) {
                out.add(parsed);
            }
        }
        return new ArrayList<>(out);
    }

    /** 档案诊断字符串（自测/日志用；不用于 API 返回值）。 */
    public static String describe(final UUID uuid) {
        final Profile profile = profile(uuid);
        if (!profile.isValid()) {
            return "Profile{uuid=" + uuid + ", absent/err=" + profile.getError() + "}";
        }
        final double[] pos = profile.getPos();
        return String.format(Locale.ROOT,
                "Profile{uuid=%s, name=%s, pos=(%.2f,%.2f,%.2f), health=%.2f, "
                        + "food=%d, xp=%d, first=%d, last=%d, login=%d, seen=%d, tags=%d, "
                        + "nbt=%d, file=%d}",
                uuid, profile.getName(), pos[0], pos[1], pos[2], profile.getHealth(),
                profile.getFoodLevel(), profile.getXpLevel(), profile.getFirstPlayed(),
                profile.getLastPlayed(), profile.getLastLogin(), profile.getLastSeen(),
                profile.getTagCount(), profile.getNbtBytes(), profile.getFileSize());
    }

    private static long parseLong(final String text) {
        try {
            return Long.parseLong(text);
        } catch (final RuntimeException invalid) {
            return 0L;
        }
    }

    private static double parseDouble(final String text) {
        try {
            return Double.parseDouble(text);
        } catch (final RuntimeException invalid) {
            return 0.0;
        }
    }
}
