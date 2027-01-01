package com.mcchajian.rt.permission;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McOfflinePlayer;
import com.mcchajian.rt.bukkit.McServer;

/**
 * L-P2-06（权限写回持久化）自测入口：<b>独立 JVM 运行</b>，全部数据落真实临时目录。
 *
 * <p>运行方式（仓库根）：
 * <pre>{@code
 * java -cp "java/rt/build/classes;<deps>" com.mcchajian.rt.permission.PermissionSelfTest
 * }</pre>
 *
 * <p>覆盖判据：
 * <ol>
 *   <li>{@code ops.json} 写回：写前/写后 JSON、重启（子 JVM）后仍生效、未知字段保留、
 *       原子写（无 {@code .tmp} 残留）、跨线程并发写不丢条目；</li>
 *   <li>{@code permissions.yml}：组定义生效（含负权限覆盖 OP 默认值）、组继承、
 *       继承环检测；</li>
 *   <li>{@link org.bukkit.permissions.PermissionAttachment}：add → true、remove → false，
 *       且不落盘（内存态）；</li>
 *   <li>{@code Bukkit.getPluginManager().getPermissions()}：注册/未注册权限；</li>
 *   <li>{@code hasPermission} ns/op（热路径）+ 裸 HashMap 理论下限对照。</li>
 * </ol>
 *
 * <p><b>为什么用 PermissibleBase / OfflinePlayer 做写回主角</b>：{@code McPlayer} 构造时
 * 需要 native 实体池（{@code RegisterNatives} 只有宿主进程提供），独立 JVM 无法创建。
 * {@code McPlayer.setOp}/{@code addAttachment} 的实现就是把调用<b>一行</b>委托给同一个
 * {@link PermissibleBase}，因此本自测对 {@link PermissibleBase#setOp} 与
 * {@link OfflinePlayer#setOp} 的实测等价覆盖了 {@code Player.setOp} 的真实路径
 * （报告里如实标注这一限制，不伪造一个假 Player）。
 *
 * <p>输出格式：{@code [perm] selftest NN <名称> PASS|FAIL (detail)}，末行
 * {@code [perm] selftest RESULT: PASS (n/n, Xms)}；失败返回非 0 退出码。
 */
public final class PermissionSelfTest {

    /** 测试根目录（相对仓库根；自测会先清空再创建）。 */
    public static final String TEST_ROOT = "tmp/perm-selftest";

    private static final UUID ALICE =
            UUID.fromString("0f3a1b2c-4d5e-6789-abcd-ef0123456789");
    private static final UUID BOB =
            UUID.fromString("1a2b3c4d-5e6f-789a-bcde-f01234567890");
    private static final UUID DAVE =
            UUID.fromString("2b3c4d5e-6f70-89ab-cdef-012345678901");
    private static final UUID EVE =
            UUID.fromString("3c4d5e6f-7081-9abc-def0-123456789012");
    private static final UUID RACER =
            UUID.fromString("4d5e6f70-8192-abcd-ef01-234567890123");

    private static int passed;
    private static int failed;
    private static int caseIndex;

    private PermissionSelfTest() {
    }

    /** 独立 JVM 入口。 */
    public static void main(final String[] args) throws Exception {
        final String mode = (args.length > 0) ? args[0] : "all";
        if ("verify".equals(mode)) {
            final int failures = runRestartVerify();
            System.exit(failures == 0 ? 0 : 1);
            return;
        }
        final int failures = runAll();
        System.exit(failures == 0 ? 0 : 1);
    }

    // ==================================================================
    // 全量自测
    // ==================================================================

    /** 跑全部用例。 */
    public static int runAll() throws Exception {
        passed = 0;
        failed = 0;
        caseIndex = 0;
        final long started = System.nanoTime();
        System.out.println("[perm] selftest begin (L-P2-06 ops.json/permissions.yml/attachments)");

        final Path base = prepareRoot();
        final Path opsFile = base.resolve(OpsJsonSource.DEFAULT_FILE);
        final Path permFile = base.resolve(PermissionsYml.DEFAULT_FILE);
        writeInitialOps(opsFile);
        // 数据源路径必须在任何权限访问之前设定（PermissionService 懒加载）。
        System.setProperty(OpsJsonSource.PROP_PATH, opsFile.toString());
        System.setProperty(PermissionsYml.PROP_PATH, permFile.toString());

        final PermissionsYml initialGroups = PermissionService.permissionsYml();
        System.out.println("[perm] selftest groups-config=" + initialGroups.getDetail());
        final PluginManager pm = new SimplePluginManager();
        Bukkit.setServer(new McServer(pm, "perm-selftest"));

        testOpsWriteBack(opsFile, pm);
        testOpsRestart(opsFile);
        testOpsUnknownFields(opsFile);
        testOpsAtomicAndConcurrency(opsFile);
        testServerOperators(pm);
        testPermissionsYml(permFile);
        testPermissionAttachment(pm);
        testGetPermissions(pm);
        testPublishedPermissions(pm);
        testPerformance();

        final double ms = (System.nanoTime() - started) / 1e6;
        System.out.printf(Locale.ROOT, "[perm] selftest RESULT: %s (%d/%d, %.1fms)%n",
                (failed == 0) ? "PASS" : "FAIL", passed, passed + failed, ms);
        return failed;
    }

    // ------------------------------------------------------------------
    // 01 ops.json 写回（Player/OfflinePlayer setOp）
    // ------------------------------------------------------------------

    private static void testOpsWriteBack(final Path opsFile, final PluginManager pm) throws Exception {
        final String before = readText(opsFile);
        System.out.println("[perm] selftest ops-before=" + oneLine(before));
        final OpsJsonSource loaded = PermissionService.reload();
        check("ops-before-load", loaded.isConfigured() && loaded.size() == 2,
                "configured=" + loaded.isConfigured() + " entries=" + loaded.size());

        // Permissible.setOp：与 McPlayer.setOp 委托到同一个方法（真实路径）。
        final Permissible permissible =
                new PermissibleBase(new OpsOperator("Dave", DAVE));
        check("ops-before-dave-nonop", !permissible.isOp(), "isOp=" + permissible.isOp());
        permissible.setOp(true);
        final OpsJsonSource afterPermissible = PermissionService.reload();
        check("ops-permissible-setop-true", afterPermissible.find("Dave", DAVE) != null
                && afterPermissible.isOp("Dave", DAVE),
                "entries=" + afterPermissible.size() + " daveOp="
                        + afterPermissible.isOp("Dave", DAVE));

        // OfflinePlayer.setOp：同样落到 PermissionService.setOp（写回磁盘）。
        final OfflinePlayer dave = new McOfflinePlayer(DAVE, "Dave");
        check("ops-offlineplayer-isop-after-write", dave.isOp(), "dave.isOp=" + dave.isOp());
        final OfflinePlayer eve = new McOfflinePlayer(EVE, "Eve");
        eve.setOp(true);
        final OpsJsonSource afterEve = PermissionService.reload();
        check("ops-offlineplayer-add-new", afterEve.find("Eve", EVE) != null
                && afterEve.isOp("Eve", EVE),
                "entries=" + afterEve.size() + " eveOp=" + afterEve.isOp("Eve", EVE));

        // deop：从名单移除且写回磁盘。
        eve.setOp(false);
        final OpsJsonSource afterDeop = PermissionService.reload();
        check("ops-deop-removed", afterDeop.find("Eve", EVE) == null,
                "entries=" + afterDeop.size() + " eve=" + afterDeop.find("Eve", EVE));

        final String after = readText(opsFile);
        System.out.println("[perm] selftest ops-after=" + oneLine(after));
        check("ops-file-changed", !before.equals(after),
                "bytes " + before.length() + " -> " + after.length());
        check("ops-file-contains-dave", after.contains("\"name\": \"Dave\"")
                || after.contains("\"name\":\"Dave\""), "contains Dave entry");
        check("ops-no-tmp-left", noTmpLeft(opsFile.getParent()), "tmp files="
                + listTmp(opsFile.getParent()));
        final String readers = "pm=" + (pm.getPermission("bukkit.command.give") != null);
        System.out.println("[perm] selftest readers " + readers);
    }

    // ------------------------------------------------------------------
    // 02 重启后仍生效（子 JVM 重新加载 ops.json）
    // ------------------------------------------------------------------

    private static void testOpsRestart(final Path opsFile) throws Exception {
        final ProcessBuilder builder = new ProcessBuilder(
                javaExecutable(), "-cp", System.getProperty("java.class.path"),
                "-D" + OpsJsonSource.PROP_PATH + "=" + opsFile,
                "-D" + PermissionsYml.PROP_PATH + "=" + SettingsSupport.permissionsPath(),
                PermissionSelfTest.class.getName(), "verify");
        builder.redirectErrorStream(true);
        final Process process = builder.start();
        final String output = new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        final int exit = process.waitFor();
        System.out.println("[perm] selftest restart-child-exit=" + exit);
        System.out.print(output);
        check("ops-restart-effective", exit == 0
                && output.contains("daveOp=true") && output.contains("bobOp=false"),
                "child exit=" + exit + " daveOp=" + output.contains("daveOp=true")
                        + " bobOp=" + output.contains("bobOp=false"));
    }

    /** 子 JVM：新进程重新加载 ops.json，复核写回后的 OP 状态（= "重启后仍生效"）。 */
    private static int runRestartVerify() throws Exception {
        final boolean alice = PermissionService.isOp("Alice", ALICE);
        final boolean dave = PermissionService.isOp("Dave", DAVE);
        final boolean bob = PermissionService.isOp("Bob", BOB);
        System.out.println("[perm] selftest restart aliceOp=" + alice + " daveOp=" + dave
                + " bobOp=" + bob + " path=" + PermissionService.ops().getPath());
        final boolean ok = alice && dave && !bob;
        System.out.println("[perm] selftest restart " + (ok ? "PASS" : "FAIL"));
        return ok ? 0 : 1;
    }

    // ------------------------------------------------------------------
    // 03 未知字段保留（读→改→写）
    // ------------------------------------------------------------------

    private static void testOpsUnknownFields(final Path opsFile) throws Exception {
        final OpsJsonSource before = PermissionService.reload();
        final OpsJsonSource.Entry aliceBefore = before.find("Alice", ALICE);
        final OpsJsonSource.Entry bobBefore = before.find("Bob", BOB);
        final int aliceFields = aliceBefore.rawFields().size();
        final int bobFields = (bobBefore == null) ? 0 : bobBefore.rawFields().size();
        final boolean aliceHasCustom = aliceBefore.rawFields().containsKey("customTag")
                && aliceBefore.rawFields().containsKey("note");
        final String customRaw = aliceBefore.rawFields().get("customTag");
        System.out.println("[perm] selftest fields-before alice=" + aliceFields
                + " bob=" + bobFields + " customTag=" + customRaw);

        // 改 Alice（已是 OP → 写回时 level 不变但会触发一次成功写回路径）：
        // 更严格的做法是 deop 再 op 一个新名字，确保写回整份文件。
        PermissionService.setOp("Alice", ALICE, true);
        PermissionService.setOp("Bob", BOB, true); // Bob 原 level=0 → 升级为 4
        final OpsJsonSource after = PermissionService.reload();
        final OpsJsonSource.Entry aliceAfter = after.find("Alice", ALICE);
        final OpsJsonSource.Entry bobAfter = after.find("Bob", BOB);
        final int aliceAfterFields = aliceAfter.rawFields().size();
        final int bobAfterFields = bobAfter.rawFields().size();
        final boolean aliceCustomKept = aliceAfter.rawFields().containsKey("customTag")
                && aliceAfter.rawFields().containsKey("note");
        final String customAfterRaw = aliceAfter.rawFields().get("customTag");
        final String text = readText(opsFile);
        System.out.println("[perm] selftest fields-after alice=" + aliceAfterFields
                + " bob=" + bobAfterFields + " customTag=" + customAfterRaw);
        check("ops-unknown-fields-count-preserved", aliceAfterFields == aliceFields
                && aliceCustomKept, "before=" + aliceFields + " after=" + aliceAfterFields);
        check("ops-unknown-fields-raw-preserved",
                (customRaw == null && customAfterRaw == null)
                        || (customRaw != null && customRaw.equals(customAfterRaw)),
                "customTag raw=" + customAfterRaw);
        check("ops-unknown-fields-on-disk", text.contains("\"customTag\"")
                && text.contains("\"note\""), "json contains customTag/note");
        check("ops-level-upgraded", bobAfter != null && bobAfter.getLevel() == 4,
                "bobLevel=" + (bobAfter == null ? "absent" : bobAfter.getLevel()));
        check("ops-idempotent-rewrite", noTmpLeft(opsFile.getParent()),
                "tmp files=" + listTmp(opsFile.getParent()));
    }

    // ------------------------------------------------------------------
    // 04 原子写 + 并发写
    // ------------------------------------------------------------------

    private static void testOpsAtomicAndConcurrency(final Path opsFile) throws Exception {
        // 重建一个并发测试文件：Alice（带未知字段）/Dave（已 OP）+ 8 个待加入玩家 + 1 个反复切换者。
        final StringBuilder json = new StringBuilder("[\n");
        json.append("  {\"uuid\":\"").append(ALICE)
                .append("\",\"name\":\"Alice\",\"level\":4,"
                        + "\"bypassesPlayerLimit\":false,\"customTag\":{\"a\": [1, 2]},"
                        + "\"note\":\"keep-me\"},\n");
        json.append("  {\"uuid\":\"").append(DAVE)
                .append("\",\"name\":\"Dave\",\"level\":4,\"bypassesPlayerLimit\":false},\n");
        for (int i = 0; i < 8; i++) {
            json.append("  {\"uuid\":\"").append(uuidFor("Conc" + i))
                    .append("\",\"name\":\"Conc").append(i)
                    .append("\",\"level\":0,\"bypassesPlayerLimit\":false"
                    ).append(i == 0 ? ",\"tag\":\"keep-0\"" : "").append("}");
            json.append(i + 1 < 8 ? ",\n" : "\n");
        }
        json.append("]\n");
        Files.write(opsFile, json.toString().getBytes(StandardCharsets.UTF_8));
        PermissionService.reload();

        final int threads = 8;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final AtomicReferenceArray<String> errors = new AtomicReferenceArray<>(threads);
        for (int i = 0; i < threads; i++) {
            final int id = i;
            final Thread worker = new Thread(() -> {
                try {
                    start.await();
                    PermissionService.setOp("Conc" + id, uuidFor("Conc" + id), true);
                } catch (Throwable t) {
                    errors.set(id, t.getClass().getSimpleName() + ": " + t.getMessage());
                } finally {
                    done.countDown();
                }
            }, "perm-conc-" + i);
            worker.setDaemon(true);
            worker.start();
        }
        start.countDown();
        check("ops-concurrent-join", done.await(30, java.util.concurrent.TimeUnit.SECONDS),
                "threads=" + threads);

        final OpsJsonSource reloaded = PermissionService.reload();
        int opCount = 0;
        boolean tagKept = false;
        for (final OpsJsonSource.Entry entry : reloaded.getEntries()) {
            if (entry.isOp()) {
                ++opCount;
            }
            if ("Conc0".equals(entry.getName())) {
                tagKept = entry.rawFields().containsKey("tag");
            }
        }
        String firstError = null;
        for (int i = 0; i < threads; i++) {
            if (errors.get(i) != null) {
                firstError = errors.get(i);
                break;
            }
        }
        check("ops-concurrent-no-exception", firstError == null, "error=" + firstError);
        check("ops-concurrent-all-8-entries", opCount == 10 && reloaded.size() == 10,
                "opEntries=" + opCount + " total=" + reloaded.size());
        check("ops-concurrent-unknown-field-kept", tagKept, "Conc0 tag kept=" + tagKept);
        check("ops-concurrent-no-tmp", noTmpLeft(opsFile.getParent()),
                "tmp files=" + listTmp(opsFile.getParent()));

        // 同一目标反复切换：文件必须始终是合法 JSON，且最终内存 == 文件。
        final int rounds = 40;
        final CountDownLatch start2 = new CountDownLatch(1);
        final CountDownLatch done2 = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            final int id = i;
            final Thread worker = new Thread(() -> {
                try {
                    start2.await();
                    for (int r = 0; r < rounds; r++) {
                        PermissionService.setOp("Racer", RACER,
                                ((id + r) & 1) == 0);
                    }
                } catch (Throwable t) {
                    errors.set(id, t.getClass().getSimpleName() + ": " + t.getMessage());
                } finally {
                    done2.countDown();
                }
            }, "perm-racer-" + i);
            worker.setDaemon(true);
            worker.start();
        }
        start2.countDown();
        done2.await(60, java.util.concurrent.TimeUnit.SECONDS);
        final OpsJsonSource racerReload = PermissionService.reload();
        final boolean racerInMemory = PermissionService.isOp("Racer", RACER);
        final boolean racerOnDisk = racerReload.isOp("Racer", RACER);
        String raceError = null;
        for (int i = 0; i < threads; i++) {
            if (errors.get(i) != null) {
                raceError = errors.get(i);
                break;
            }
        }
        check("ops-race-no-exception", raceError == null, "error=" + raceError);
        check("ops-race-memory-equals-disk", racerInMemory == racerOnDisk,
                "memory=" + racerInMemory + " disk=" + racerOnDisk);
        check("ops-race-valid-json-no-tmp", noTmpLeft(opsFile.getParent()),
                "tmp files=" + listTmp(opsFile.getParent()));
        System.out.println("[perm] selftest concurrency threads=" + threads
                + " rounds=" + rounds + " racerInMemory=" + racerInMemory);
    }

    // ------------------------------------------------------------------
    // 05 Server.getOperators
    // ------------------------------------------------------------------

    private static void testServerOperators(final PluginManager pm) {
        final java.util.Set<OfflinePlayer> operators = Bukkit.getServer().getOperators();
        final List<String> names = new ArrayList<>();
        for (final OfflinePlayer player : operators) {
            names.add(player.getName() + ":" + player.isOp());
        }
        check("server-getoperators", operators.size() >= 9 && names.contains("Alice:true")
                && names.contains("Dave:true"),
                "size=" + operators.size() + " names=" + names);
        // Server.getOperators 与 PermissionService 同源：每个条目 isOp=true。
        boolean allOp = true;
        for (final OfflinePlayer player : operators) {
            if (!player.isOp()) {
                allOp = false;
            }
        }
        check("server-getoperators-all-op", allOp, "size=" + operators.size());
    }

    // ------------------------------------------------------------------
    // 06 permissions.yml（组定义/负权限/继承/环检测）
    // ------------------------------------------------------------------

    private static void testPermissionsYml(final Path permFile) throws Exception {
        writeText(permFile, ""
                + "groups:\n"
                + "  helper:\n"
                + "    default: false\n"
                + "    permissions:\n"
                + "      - bukkit.command.kick\n"
                + "  moderator:\n"
                + "    default: true\n"
                + "    inheritance:\n"
                + "      - helper\n"
                + "    permissions:\n"
                + "      - bukkit.command.ban\n"
                + "      - -bukkit.command.stop\n"
                + "  admin:\n"
                + "    default: false\n"
                + "    permissions:\n"
                + "      - bukkit.command.give\n"
                // 映射写法的组必须是 default:true 才会注入未显式分组的 Permissible；
                // default:false 组按契约只供 getGroup 查询，不自动应用。
                + "  mapper:\n"
                + "    default: true\n"
                + "    permissions:\n"
                + "      bukkit.command.help: false\n");
        final PermissionsYml groups = PermissionService.reloadPermissionsYml();
        check("yml-load", groups.isConfigured() && groups.size() == 4,
                "configured=" + groups.isConfigured() + " groups=" + groups.size()
                        + " defaultGroups=" + groups.defaultGroupCount());

        final PermissionGroup moderator = PermissionService.getGroup("moderator");
        check("yml-getgroup", moderator != null, "moderator=" + moderator);
        check("yml-inheritance",
                moderator != null && moderator.getInheritance().contains("helper")
                        && moderator.getEffectivePermissions()
                                .get("bukkit.command.kick") == Boolean.TRUE
                        && moderator.getEffectivePermissions()
                                .get("bukkit.command.ban") == Boolean.TRUE
                        && moderator.getEffectivePermissions()
                                .get("bukkit.command.stop") == Boolean.FALSE,
                "effective=" + (moderator == null ? "null"
                        : moderator.getEffectivePermissions()));
        final PermissionGroup admin = PermissionService.getGroup("admin");
        check("yml-non-default-group",
                admin != null && admin.getEffectivePermissions()
                        .get("bukkit.command.give") == Boolean.TRUE,
                "admin=" + (admin == null ? "null" : admin.getEffectivePermissions()));
        check("yml-case-insensitive", moderator != null
                && PermissionService.getGroup("MODERATOR") == moderator,
                "lowercase lookup returns same group");

        // 组定义真实生效到非 OP 玩家（default:true 组自动注入）。
        final Permissible newbie = new PermissibleBase(new OpsOperator("Newbie",
                UUID.fromString("5e6f7081-92a3-bcde-f012-345678901234")));
        final boolean kick = newbie.hasPermission("bukkit.command.kick");
        final boolean ban = newbie.hasPermission("bukkit.command.ban");
        final boolean stop = newbie.hasPermission("bukkit.command.stop");
        final boolean give = newbie.hasPermission("bukkit.command.give");
        final boolean helpNegativeGroup = newbie.hasPermission("bukkit.command.help");
        System.out.println("[perm] selftest yml-hasPermission newbie kick=" + kick
                + " ban=" + ban + " stop=" + stop + " give=" + give
                + " help=" + helpNegativeGroup);
        check("yml-default-group-effective", kick && ban, "kick=" + kick + " ban=" + ban);
        check("yml-negative-overrides-default", !stop, "stop=" + stop);
        check("yml-non-default-not-applied", !give, "give=" + give);
        final PermissionGroup mapper = PermissionService.getGroup("mapper");
        final Permissible mapperPlayer = new PermissibleBase(new OpsOperator("Mapper",
                UUID.fromString("6f708192-a3b4-cdef-0123-456789012345")));
        check("yml-map-style-negative",
                mapper != null && mapper.getEffectivePermissions()
                        .get("bukkit.command.help") == Boolean.FALSE
                        && !mapperPlayer.hasPermission("bukkit.command.help"),
                "group=" + (mapper == null ? "null"
                        : mapper.getEffectivePermissions()) + " playerHelp="
                        + mapperPlayer.hasPermission("bukkit.command.help"));

        // 负权限对 OP 同样生效（覆盖 PermissionDefault.OP 的 true）。
        final Permissible opPlayer = new PermissibleBase(new OpsOperator("Alice", ALICE));
        final boolean opStop = opPlayer.hasPermission("bukkit.command.stop");
        check("yml-negative-overrides-op-default", opPlayer.isOp() && !opStop,
                "op=" + opPlayer.isOp() + " stop=" + opStop);

        // 继承环检测：加载期抛异常且不静默。
        writeText(permFile, ""
                + "groups:\n"
                + "  a:\n"
                + "    default: false\n"
                + "    inheritance:\n"
                + "      - b\n"
                + "    permissions:\n"
                + "      - perm.a\n"
                + "  b:\n"
                + "    default: false\n"
                + "    inheritance:\n"
                + "      - a\n"
                + "    permissions:\n"
                + "      - perm.b\n");
        String cycleMessage = null;
        try {
            PermissionService.reloadPermissionsYml();
        } catch (IllegalStateException expected) {
            cycleMessage = expected.getMessage();
        }
        check("yml-cycle-detected", cycleMessage != null
                && cycleMessage.contains("循环"), "message=" + cycleMessage);
        System.out.println("[perm] selftest yml-cycle message=" + cycleMessage);

        // 恢复合法配置（供后续用例与子进程使用）。
        writeText(permFile, ""
                + "groups:\n"
                + "  helper:\n"
                + "    default: false\n"
                + "    permissions:\n"
                + "      - bukkit.command.kick\n"
                + "  moderator:\n"
                + "    default: true\n"
                + "    inheritance:\n"
                + "      - helper\n"
                + "    permissions:\n"
                + "      - bukkit.command.ban\n"
                + "      - -bukkit.command.stop\n");
        PermissionService.reloadPermissionsYml();
        check("yml-recover-load", PermissionService.getGroup("moderator") != null,
                "groups=" + PermissionService.getGroupCount());
    }

    // ------------------------------------------------------------------
    // 07 PermissionAttachment（内存态，不落盘）
    // ------------------------------------------------------------------

    private static void testPermissionAttachment(final PluginManager pm) throws Exception {
        final String opsBefore = readText(SettingsSupport.opsPath());
        final Plugin plugin = fakePlugin("perm-attach");
        final Permissible permissible = new PermissibleBase(new OpsOperator("Newbie",
                UUID.fromString("5e6f7081-92a3-bcde-f012-345678901234")));
        check("attach-before-false", !permissible.hasPermission("perm.dyn.feature"),
                "has=false");

        final PermissionAttachment attachment =
                permissible.addAttachment(plugin, "perm.dyn.feature", true);
        check("attach-add-true", permissible.hasPermission("perm.dyn.feature"),
                "has=true attachment=" + attachment);
        check("attach-is-set", permissible.isPermissionSet("perm.dyn.feature"), "isSet=true");
        check("attach-effective-listed",
                permissible.getEffectivePermissions().stream().anyMatch(
                        info -> info.getPermission().equals("perm.dyn.feature")
                                && info.getValue()), "effective contains feature");

        permissible.removeAttachment(attachment);
        check("attach-remove-false", !permissible.hasPermission("perm.dyn.feature"),
                "has=false after remove");
        check("attach-remove-not-set", !permissible.isPermissionSet("perm.dyn.feature"),
                "isSet=false after remove");

        // 负附件覆盖默认 true 的权限（bukkit.command.help 默认 TRUE）。
        final PermissionAttachment negative =
                permissible.addAttachment(plugin, "bukkit.command.help", false);
        final boolean helpBefore = permissible.hasPermission("bukkit.command.help");
        check("attach-negative-overrides-default", !helpBefore, "help=" + helpBefore);
        permissible.removeAttachment(negative);
        check("attach-negative-removed", permissible.hasPermission("bukkit.command.help"),
                "help restored=" + permissible.hasPermission("bukkit.command.help"));

        // 内存态：附件操作不得写 ops.json（字节级不变）。
        final String opsAfter = readText(SettingsSupport.opsPath());
        check("attach-not-persisted", opsBefore.equals(opsAfter),
                "ops bytes " + opsBefore.length() + " -> " + opsAfter.length());
    }

    // ------------------------------------------------------------------
    // 08 PluginManager.getPermissions（Permission 对象）
    // ------------------------------------------------------------------

    private static void testGetPermissions(final PluginManager pm) {
        final Map<String, Boolean> children = new LinkedHashMap<>();
        children.put("acme.child.one", Boolean.TRUE);
        children.put("acme.child.two", Boolean.FALSE);
        final Permission custom = new Permission("acme.custom", "自测注册的权限",
                PermissionDefault.TRUE, children);
        pm.addPermission(custom);
        final java.util.Set<Permission> all = Bukkit.getPluginManager().getPermissions();
        Permission found = null;
        for (final Permission permission : all) {
            if ("acme.custom".equals(permission.getName())) {
                found = permission;
            }
        }
        check("getpermissions-registered",
                found != null && pm.getPermissions().contains(found),
                "registered=" + (found != null) + " total=" + all.size());
        check("getpermissions-fields",
                found != null
                        && "自测注册的权限".equals(found.getDescription())
                        && found.getDefault() == PermissionDefault.TRUE
                        && found.getChildren().equals(children),
                "description/default/children");
        check("getpermissions-unregistered-null",
                pm.getPermission("acme.not.registered") == null,
                "getPermission(acme.not.registered)==null");
        check("getpermissions-builtin-count",
                all.size() >= 168, "total=" + all.size());
    }

    // ------------------------------------------------------------------
    // 09 性能：hasPermission ns/op + 裸 HashMap 理论下限
    // ------------------------------------------------------------------

    private static void testPublishedPermissions(final PluginManager pm) throws Exception {
        final PermissibleBase player = new PermissibleBase(new OpsOperator("unknown", UUID.randomUUID()));
        Permission enabled = new Permission("Test.Live", PermissionDefault.TRUE);
        pm.addPermission(enabled);
        check("registered-default", player.isPermissionSet("test.LIVE") && player.hasPermission("Test.Live"),
                "new defaults visible");
        final var attachment = player.addAttachment(fakePlugin("publish"), "TEST.Live", false);
        final var done = new java.util.concurrent.atomic.AtomicBoolean();
        final var started = new java.util.concurrent.CountDownLatch(1);
        final var errors = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var reader = Thread.ofPlatform().start(() -> {
            started.countDown();
            try {
                while (!done.get()) {
                    if (player.hasPermission("test.live") || player.hasPermission("TeSt.Live")
                            || !player.isPermissionSet("test.live")) {
                        throw new AssertionError("Observed incomplete permissions");
                    }
                }
            } catch (Throwable failure) {
                errors.set(failure);
            }
        });
        try {
            started.await();
            for (int i = 0; i < 512; i++) player.recalculatePermissions();
        } finally {
            done.set(true);
            reader.join();
        }
        check("publish-complete", errors.get() == null, "error=" + errors.get());
        player.removeAttachment(attachment);
        pm.removePermission("TEST.LIVE");
        check("remove-default", !player.isPermissionSet("test.live") && !player.hasPermission("Test.Live"),
                "no stale grants");
        var replaced = new Permission("test.live", PermissionDefault.FALSE);
        pm.addPermission(replaced);
        enabled.setDefault(PermissionDefault.TRUE);
        check("ignore-removed-instance", !player.hasPermission("TEST.LIVE"), "new registration kept");
        pm.removePermission(replaced);
        var toggled = new PermissibleBase(new OpsOperator("toggle", UUID.randomUUID()));
        var flip = toggled.addAttachment(fakePlugin("toggle"));
        String mixed = "Plugin.Mixed.Case";
        boolean stable = true;
        for (int i = 0; i < 32; ++i) {
            boolean value = (i & 1) == 0;
            flip.setPermission("plugin.mixed.case", value);
            stable &= toggled.hasPermission(mixed) == value && toggled.isPermissionSet(mixed)
                    && toggled.hasPermission(mixed) == value && toggled.hasPermission(new String(mixed)) == value
                    && toggled.hasPermission("PLUGIN.MIXED.CASE") == value;
        }
        toggled.removeAttachment(flip);
        stable &= !toggled.isPermissionSet(mixed) && !toggled.hasPermission(mixed);
        check("explicit-grants-and-denials-use-current-snapshot", stable, "revoke and re-grant");
        final var named = new OpsOperator("aLiCe", null);
        check("case-folded-operator", named.isOp() && named.getName().equals("aLiCe"),
                "lookup name independent of display");
    }

    private static void testPerformance() {
        final int warmup = 2_000_000;
        final int ops = 10_000_000;

        // 命中路径：OP 玩家的默认权限表（bukkit.command.give 默认 OP → 对 OP 为 true）。
        final Permissible opPlayer = new PermissibleBase(new OpsOperator("Alice", ALICE));
        final Permissible nonOp = new PermissibleBase(new OpsOperator("Newbie",
                UUID.fromString("5e6f7081-92a3-bcde-f012-345678901234")));

        long sink = 0L;
        for (int i = 0; i < warmup; i++) {
            if (opPlayer.hasPermission("bukkit.command.give")) {
                ++sink;
            }
            if (newbieHas(nonOp)) {
                ++sink;
            }
        }
        long start = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            if (opPlayer.hasPermission("bukkit.command.give")) {
                ++sink;
            }
        }
        final double hitNs = (System.nanoTime() - start) / (double) ops;

        start = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            if (newbieHas(nonOp)) {
                ++sink;
            }
        }
        final double missNs = (System.nanoTime() - start) / (double) ops;

        // 裸 HashMap 对照（同等 key 分布，测 hash 查表本身的理论下限）。
        final Map<String, Boolean> raw = hashMapFloorBaseline();
        raw.put("bukkit.command.give", Boolean.TRUE);
        raw.put("bukkit.command.help", Boolean.TRUE);
        for (int i = 0; i < warmup; i++) {
            if (raw.get("bukkit.command.give") != null) {
                ++sink;
            }
        }
        start = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            if (raw.get("bukkit.command.give") != null) {
                ++sink;
            }
        }
        final double floorNs = (System.nanoTime() - start) / (double) ops;

        // 组权限命中路径（permissions.yml 默认组注入后同样是 explicit 表命中）。
        final PermissionGroup moderator = PermissionService.getGroup("moderator");
        final Map<String, Boolean> groupMap = (moderator == null)
                ? Collections.<String, Boolean>emptyMap() : moderator.getEffectivePermissions();
        final Permissible groupPlayer = new PermissibleBase(new OpsOperator("GroupGuy",
                UUID.fromString("708192a3-b4cd-ef01-2345-678901234567")));
        for (int i = 0; i < warmup; i++) {
            if (groupPlayer.hasPermission("bukkit.command.kick")) {
                ++sink;
            }
        }
        start = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            if (groupPlayer.hasPermission("bukkit.command.kick")) {
                ++sink;
            }
        }
        final double groupNs = (System.nanoTime() - start) / (double) ops;

        System.out.printf(Locale.ROOT,
                "[perm] perf hasPermission ns_per_op hit=%.2f default-miss=%.2f"
                        + " group-hit=%.2f hashmap-floor=%.2f ops=%d (sink=%d, groupPerms=%d)%n",
                Double.valueOf(hitNs), Double.valueOf(missNs), Double.valueOf(groupNs),
                Double.valueOf(floorNs), Integer.valueOf(ops), Long.valueOf(sink & 1L),
                Integer.valueOf(groupMap.size()));
        check("perf-hit-path", hitNs <= 40.0, "ns/op=" + hitNs + " (threshold 40)");
        check("perf-default-miss-path", missNs <= 100.0, "ns/op=" + missNs + " (threshold 100)");
        check("perf-floor-near-lower-bound", floorNs <= 30.0,
                "ns/op=" + floorNs + " (理论下限 10-20 ns, 阈值 30)");
        check("perf-group-path", groupNs <= 40.0, "ns/op=" + groupNs + " (threshold 40)");
    }

    /** 未注册权限（走默认兜底）的 miss 路径查询，可防止 JIT 折叠常量。 */
    private static boolean newbieHas(final Permissible permissible) {
        return permissible.hasPermission("bukkit.command.give");
    }

    /** 裸 HashMap 对照基线（理论下限：一次 hash 查表 + 判空）。 */
    private static Map<String, Boolean> hashMapFloorBaseline() {
        return new HashMap<>();
    }

    // ==================================================================
    // 文件/环境辅助
    // ==================================================================

    private static Path prepareRoot() throws IOException {
        final Path base = absolute(TEST_ROOT);
        deleteRecursively(base);
        Files.createDirectories(base);
        return base;
    }

    private static void writeInitialOps(final Path opsFile) throws IOException {
        writeText(opsFile, ""
                + "[\n"
                + "  {\n"
                + "    \"uuid\": \"0f3a1b2c-4d5e-6789-abcd-ef0123456789\",\n"
                + "    \"name\": \"Alice\",\n"
                + "    \"level\": 4,\n"
                + "    \"bypassesPlayerLimit\": false,\n"
                + "    \"customTag\": {\"a\": [1, 2]},\n"
                + "    \"note\": \"keep-me\"\n"
                + "  },\n"
                + "  {\n"
                + "    \"uuid\": \"1a2b3c4d-5e6f-789a-bcde-f01234567890\",\n"
                + "    \"name\": \"Bob\",\n"
                + "    \"level\": 0,\n"
                + "    \"bypassesPlayerLimit\": false\n"
                + "  }\n"
                + "]\n");
    }

    private static void check(final String name, final boolean ok, final String detail) {
        ++caseIndex;
        if (ok) {
            ++passed;
        } else {
            ++failed;
        }
        System.out.printf(Locale.ROOT, "[perm] selftest %02d %s %s (%s)%n",
                Integer.valueOf(caseIndex), name, ok ? "PASS" : "FAIL", detail);
    }

    private static String readText(final Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static void writeText(final Path file, final String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String oneLine(final String text) {
        return text.replace("\r", "").replace("\n", " ").replaceAll("  +", " ").trim();
    }

    private static boolean noTmpLeft(final Path dir) throws IOException {
        return listTmp(dir).isEmpty();
    }

    /** 列出目录下残留的 .tmp 文件（原子写正常路径必须为空）。 */
    private static List<String> listTmp(final Path dir) throws IOException {
        final List<String> out = new ArrayList<>();
        if (dir == null || !Files.exists(dir)) {
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*" + OpsJsonSource.TMP_SUFFIX)) {
            for (final Path item : stream) {
                out.add(item.getFileName().toString());
            }
        }
        return out;
    }

    private static Path absolute(final String relative) {
        return Paths.get(relative).toAbsolutePath().normalize();
    }

    private static void deleteRecursively(final Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        if (Files.isDirectory(root)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
                for (final Path child : stream) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(root);
    }

    private static String javaExecutable() {
        final String home = System.getProperty("java.home");
        final Path bin = Paths.get(home, "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                        ? "java.exe" : "java");
        return bin.toString();
    }

    /** 测试用 {@link Plugin} 代理（enabled=true；权限附件只要求 isEnabled/getName）。 */
    private static Plugin fakePlugin(final String name) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(final Object proxy, final Method method,
                                         final Object[] args) {
                        final String methodName = method.getName();
                        if ("getName".equals(methodName)) {
                            return name;
                        }
                        if ("isEnabled".equals(methodName)) {
                            return Boolean.TRUE;
                        }
                        if ("getLogger".equals(methodName)) {
                            return Logger.getLogger("permtest." + name);
                        }
                        if ("toString".equals(methodName)) {
                            return "Plugin{" + name + '}';
                        }
                        if ("hashCode".equals(methodName)) {
                            return Integer.valueOf(System.identityHashCode(proxy));
                        }
                        if ("equals".equals(methodName)) {
                            return Boolean.valueOf(proxy == (args != null && args.length == 1
                                    ? args[0] : null));
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    private static Object defaultValue(final Class<?> type) {
        if (type == void.class || !type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (type == short.class) {
            return Short.valueOf((short) 0);
        }
        if (type == char.class) {
            return Character.valueOf('\0');
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0.0f);
        }
        if (type == double.class) {
            return Double.valueOf(0.0d);
        }
        return null;
    }

    private static UUID uuidFor(final String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** 自测用路径（避免在其它类里复制系统属性读取逻辑）。 */
    private static final class SettingsSupport {
        static Path opsPath() {
            return Paths.get(System.getProperty(OpsJsonSource.PROP_PATH));
        }

        static String permissionsPath() {
            return System.getProperty(PermissionsYml.PROP_PATH);
        }
    }
}
