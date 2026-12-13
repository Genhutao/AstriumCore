package com.mcchajian.rt.playerdata;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * L-P1-04 自测入口（独立 JVM 运行；真实数据源 = {@code tmp/pd-server} 里的真存档拷贝）。
 *
 * <p>运行方式（在仓库根）：
 * <pre>{@code
 * MCCHAJIAN_SERVER_PROPS=tmp/pd-server/server.properties \
 * MCCHAJIAN_LEVEL_NAME=world \
 * MCCHAJIAN_WHITE_LIST=true \
 * MCCHAJIAN_BRIDGE_LIB=build/native/msvc-x64-debug/mcchajian_bridge.dll \
 * java -cp java/rt/build/classes com.mcchajian.rt.playerdata.PlayerDataSelfTest probe
 * }</pre>
 *
 * <p>模式：
 * <ul>
 *   <li>{@code probe}：打印 OfflinePlayer 真实返回值 / 封禁检查 / 过期语义 / 白名单 /
 *       统计真值 / 存档字段 / 基准（ns·op⁻¹）；</li>
 *   <li>{@code addban}：经 Bukkit {@code BanList.addBan} 写回 banned-players.json
 *       （供"重启后仍生效"验证）；</li>
 *   <li>{@code verify}：新进程重新装载后复核持久化封禁。</li>
 * </ul>
 */
public final class PlayerDataSelfTest {

    private static final UUID STEVE =
            UUID.fromString("5627dd98-e6be-3c21-b8a8-e92344183641");
    private static final UUID BANNED =
            UUID.fromString("251e8dd0-8ea7-30ba-82df-e16f1241a141");
    private static final UUID EXPIRED =
            UUID.fromString("1d5dd4eb-b555-3041-abda-86717c98fc6d");
    private static final UUID NOT_LISTED =
            UUID.fromString("2644a612-6618-38f1-831c-f70b3502d2a2");
    private static final UUID PERSIST =
            UUID.fromString("87e41988-e8a9-3e5d-b2d4-e90e81be7c1e");

    private PlayerDataSelfTest() {
    }

    public static void main(final String[] args) throws Exception {
        final String mode = args.length > 0 ? args[0] : "probe";
        System.out.println("[pd] native bind: " + NativePlayerData.bindStatus());
        System.out.println("[pd] server-dir=" + NativePlayerData.serverDir()
                                   + " level=" + NativePlayerData.levelName());
        installBukkitServer();
        System.out.println("[pd] init rc=" + NativePlayerData.ensureInitialized());
        final int[] counts = PlayerBans.counts();
        System.out.println("[pd] counts players=" + counts[0] + " ips=" + counts[1]
                                   + " whitelist=" + counts[2]
                                   + " white-list-enabled=" + PlayerBans.whiteListEnabled());
        switch (mode) {
            case "addban":
                runAddBan();
                break;
            case "verify":
                runVerify();
                break;
            case "pardon":
                runPardon();
                break;
            default:
                runProbe();
                break;
        }
    }

    private static void installBukkitServer() {
        // 真实 Server 实现（插件管理器不在本自测范围 → null）
        org.bukkit.Bukkit.setServer(new com.mcchajian.rt.bukkit.McServer(null, "selftest"));
    }

    // ------------------------------------------------------------------ probe
    private static void runProbe() {
        System.out.println("[pd] ---- 封禁 / 过期 / 白名单（登录判定码）----");
        printLogin("BannedGuy", BANNED);
        printLogin("ExpiredGuy", EXPIRED);
        printLogin("NotListed", NOT_LISTED);
        printLogin("Steve", STEVE);

        System.out.println("[pd] ---- Bukkit BanList（真实列表 + 写回）----");
        final org.bukkit.BanList<?> nameBans =
                org.bukkit.Bukkit.getBanList(org.bukkit.BanList.Type.NAME);
        final org.bukkit.BanList<?> ipBans =
                org.bukkit.Bukkit.getBanList(org.bukkit.BanList.Type.IP);
        System.out.println("[pd] banlist.name entries=" + nameBans.getBanEntries().size()
                                   + " isBanned(BannedGuy)=" + nameBans.isBanned("BannedGuy")
                                   + " isBanned(ExpiredGuy)="
                                   + nameBans.isBanned("ExpiredGuy")
                                   + " isBanned(Steve)=" + nameBans.isBanned("Steve"));
        System.out.println("[pd] banlist.ip entries=" + ipBans.getBanEntries().size());

        System.out.println("[pd] ---- OfflinePlayer（Bukkit.getOfflinePlayer）----");
        final org.bukkit.OfflinePlayer steve =
                org.bukkit.Bukkit.getOfflinePlayer(STEVE);
        printOffline("Steve", steve);
        final org.bukkit.OfflinePlayer bannedPlayer =
                org.bukkit.Bukkit.getOfflinePlayer("BannedGuy");
        printOffline("BannedGuy", bannedPlayer);
        final org.bukkit.OfflinePlayer notListed =
                org.bukkit.Bukkit.getOfflinePlayer(NOT_LISTED);
        printOffline("NotListed", notListed);
        final org.bukkit.OfflinePlayer[] offlinePlayers =
                org.bukkit.Bukkit.getOfflinePlayers();
        System.out.println("[pd] Bukkit.getOfflinePlayers count=" + offlinePlayers.length);
        for (final org.bukkit.OfflinePlayer player : offlinePlayers) {
            System.out.println("[pd]   offline-player uuid=" + player.getUniqueId()
                                       + " name=" + player.getName());
        }
        final Set<org.bukkit.OfflinePlayer> whitelisted =
                ((com.mcchajian.rt.bukkit.McServer) org.bukkit.Bukkit.getServer())
                        .getWhitelistedPlayers();
        final Set<org.bukkit.OfflinePlayer> bannedPlayers =
                ((com.mcchajian.rt.bukkit.McServer) org.bukkit.Bukkit.getServer())
                        .getBannedPlayers();
        System.out.println("[pd] Server.getWhitelistedPlayers=" + whitelisted.size()
                                   + " Server.getBannedPlayers=" + bannedPlayers.size());

        System.out.println("[pd] ---- 统计（真实 stats/<uuid>.json）----");
        final org.bukkit.OfflinePlayer statsPlayer =
                org.bukkit.Bukkit.getOfflinePlayer(STEVE);
        for (final org.bukkit.Statistic statistic : new org.bukkit.Statistic[] {
                org.bukkit.Statistic.LEAVE_GAME,
                org.bukkit.Statistic.PLAY_ONE_MINUTE,
                org.bukkit.Statistic.TIME_SINCE_DEATH,
                org.bukkit.Statistic.TIME_SINCE_REST,
                org.bukkit.Statistic.TOTAL_WORLD_TIME}) {
            System.out.println("[pd] stat " + statistic.name() + "="
                                       + statsPlayer.getStatistic(statistic)
                                       + " (key=" + statistic.getKey() + ", type="
                                       + statistic.getType() + ")");
        }
        final int countBefore = PlayerStatistics.statsEntryCount(STEVE);
        final int oldTotal = statsPlayer.getStatistic(org.bukkit.Statistic.TOTAL_WORLD_TIME);
        statsPlayer.setStatistic(org.bukkit.Statistic.TOTAL_WORLD_TIME, oldTotal + 42);
        final int afterSet =
                statsPlayer.getStatistic(org.bukkit.Statistic.TOTAL_WORLD_TIME);
        final int countAfter = PlayerStatistics.statsEntryCount(STEVE);
        statsPlayer.setStatistic(org.bukkit.Statistic.TOTAL_WORLD_TIME, oldTotal);
        System.out.println("[pd] stats write: set=" + (oldTotal + 42) + " readback=" + afterSet
                                   + " entries_before=" + countBefore + " entries_after="
                                   + countAfter + " restored="
                                   + statsPlayer.getStatistic(org.bukkit.Statistic.TOTAL_WORLD_TIME));

        System.out.println("[pd] ---- 玩家存档（真实 playerdata/<uuid>.dat）----");
        System.out.println("[pd] " + PlayerAccounts.describe(STEVE));
        System.out.println("[pd] playerdata path=" + PlayerAccounts.playerdataPath(STEVE));
        System.out.println("[pd] stats path=" + PlayerStatistics.statsPath(STEVE));

        System.out.println("[pd] ---- 性能 ----");
        // 封禁检查：登录路径（含 native 入口 + shared_lock + 哈希查表）
        final int iterations = 1_000_000;
        final long allowNs = NativePlayerData.benchLoginCheck(
                STEVE.toString(), "Steve", "127.0.0.1", iterations);
        final long denyNs = NativePlayerData.benchLoginCheck(
                BANNED.toString(), "BannedGuy", "127.0.0.1", iterations);
        System.out.printf(Locale.ROOT,
                "[pd] bench ban-check allow=%.2f ns/op deny=%.2f ns/op ops=%d%n",
                allowNs / (double) iterations, denyNs / (double) iterations, iterations);
        // 存档读取：gzip + NBT 解析整档（退服写/进服读路径）
        final String datPath = PlayerAccounts.playerdataPath(STEVE);
        final int readOps = 200;
        final long readNs = NativePlayerData.benchPlayerdataRead(datPath, readOps);
        System.out.printf(Locale.ROOT, "[pd] bench playerdata-read=%.2f us/op ops=%d%n",
                          readNs / (double) readOps / 1000.0, readOps);
        System.out.println("[pd] probe done");
    }

    private static void printLogin(final String name, final UUID uuid) {
        final int code = PlayerBans.loginCheck(uuid, name, "127.0.0.1");
        final String denial = PlayerBans.describeDenial(code, uuid, name, "127.0.0.1");
        System.out.println("[pd] login " + name + " code=" + code + " ("
                                   + codeName(code) + ") denial=\"" + oneLine(denial)
                                   + "\"");
    }

    private static String codeName(final int code) {
        switch (code) {
            case PlayerBans.ALLOW:
                return "ALLOW";
            case PlayerBans.DENY_PLAYER_BANNED:
                return "PLAYER_BANNED";
            case PlayerBans.DENY_IP_BANNED:
                return "IP_BANNED";
            case PlayerBans.DENY_NOT_WHITELISTED:
                return "NOT_WHITELISTED";
            default:
                return "NO_DATA";
        }
    }

    private static void printOffline(final String label,
                                     final org.bukkit.OfflinePlayer player) {
        final org.bukkit.Location bed = player.getBedSpawnLocation();
        System.out.println("[pd] OfflinePlayer " + label + " name=" + player.getName()
                                   + " uuid=" + player.getUniqueId()
                                   + " online=" + player.isOnline()
                                   + " hasPlayedBefore=" + player.hasPlayedBefore()
                                   + " whitelisted=" + player.isWhitelisted()
                                   + " banned=" + player.isBanned()
                                   + " firstPlayed=" + player.getFirstPlayed()
                                   + " lastPlayed=" + player.getLastPlayed()
                                   + " lastLogin=" + player.getLastLogin()
                                   + " lastSeen=" + player.getLastSeen()
                                   + " bedSpawn=" + (bed == null ? "null"
                                                                 : String.format(Locale.ROOT,
                                                                                 "(%.1f,%.1f,%.1f)",
                                                                                 bed.getX(),
                                                                                 bed.getY(),
                                                                                 bed.getZ())));
    }

    // ------------------------------------------------------------------ 持久化
    private static void runAddBan() {
        final org.bukkit.BanList<?> bans =
                org.bukkit.Bukkit.getBanList(org.bukkit.BanList.Type.NAME);
        final org.bukkit.BanEntry entry =
                bans.addBan("PersistGuy", "persistence test", (Date) null, "Console");
        System.out.println("[pd] addban entry=" + entry + " target=" + entry.getTarget());
        System.out.println("[pd] addban isBanned(PersistGuy)="
                                   + bans.isBanned("PersistGuy")
                                   + " loginCheck(PersistGuy)=" + PlayerBans.loginCheck(
                                           PERSIST, "PersistGuy", "127.0.0.1"));
        System.out.println("[pd] addban done");
    }

    private static void runVerify() {
        final org.bukkit.BanList<?> bans =
                org.bukkit.Bukkit.getBanList(org.bukkit.BanList.Type.NAME);
        final int check = PlayerBans.loginCheck(PERSIST, "PersistGuy", "127.0.0.1");
        System.out.println("[pd] verify fresh-process loginCheck(PersistGuy)=" + check
                                   + " isBanned=" + bans.isBanned("PersistGuy"));
        final List<PlayerBans.Record> records = PlayerBans.listPlayerBans();
        for (final PlayerBans.Record record : records) {
            System.out.println("[pd] verify record uuid=" + record.getTarget() + " name="
                                       + record.getName() + " reason="
                                       + record.getReason() + " expires="
                                       + record.getExpiresMs());
        }
        System.out.println("[pd] verify done");
    }

    private static void runPardon() {
        final org.bukkit.BanList<?> bans =
                org.bukkit.Bukkit.getBanList(org.bukkit.BanList.Type.NAME);
        bans.pardon("PersistGuy");
        final int check = PlayerBans.loginCheck(PERSIST, "PersistGuy", "127.0.0.1");
        System.out.println("[pd] pardon fresh-process isBanned="
                                   + bans.isBanned("PersistGuy")
                                   + " loginCheck(PersistGuy)=" + check
                                   + " playerBans=" + PlayerBans.listPlayerBans().size());
        System.out.println("[pd] pardon done");
    }

    private static String oneLine(final String text) {
        return text == null ? "" : text.replace("\n", "\\n");
    }
}
