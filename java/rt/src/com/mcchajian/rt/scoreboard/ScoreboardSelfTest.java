package com.mcchajian.rt.scoreboard;

import java.util.Arrays;
import java.util.Collections;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import org.bukkit.ChatColor;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.NameTagVisibility;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.RenderType;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;

/**
 * <b>计分板 + Tab 列表名（Player Info）自测</b>（纯 Java，可独立运行）：
 * <pre>
 *   java -cp "java/rt/build/classes;tools/codegen/gen-api-classes;$(cat tools/codegen/deps-cp.txt)" \
 *        com.mcchajian.rt.scoreboard.ScoreboardSelfTest
 * </pre>
 *
 * <p><b>逐字节 golden</b>直接取自 {@code build/tmp/p108/p108.txt}（paper-1.21.11.jar 的真实
 * STREAM_CODEC 输出，经 {@code VerifyP108} 再用同一 codec 解码逐字段核对）：
 * <pre>
 *   objective add    = 03 6F 62 6A 00 08 00 05 "Hello" 00 00
 *   set_score     42 = 05 53 74 65 76 65（"Steve"） 03 6F 62 6A（"obj"） 2A 00 00
 *   team add         = 02 74 31（"t1"） 00 params... 00
 * </pre>
 *
 * <p>覆盖：objective 增删改查 + 显示槽、分数 set/reset/自定义名、team 参数与成员、
 * 明确异常（重复名/注销后/只读准则）、准则与显示槽枚举真实值、Tab 显示名 UUID 派生、
 * 性能（编码 ns/op）。
 *
 * <p>输出 {@code [P108-SB] PASS/FAIL ...}，末行 {@code RESULT: PASS (n/n)} / {@code FAIL}。
 */
public final class ScoreboardSelfTest {

    private static final java.util.UUID PLAYER_ID =
            java.util.UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private static int passed;
    private static int failed;
    private static final java.util.List<String> FAILURES = new java.util.ArrayList<>();

    private ScoreboardSelfTest() {
    }

    public static void main(final String[] args) {
        testObjectiveGolden();
        testDisplayGolden();
        testScoreGolden();
        testTeamGolden();
        testPlayerInfoGolden();

        testObjectiveSemantics();
        testScoreSemantics();
        testTriggerSemantics();
        testTeamSemantics();
        testCriteriaAndSlots();
        testManager();

        bench();

        System.out.println();
        if (failed == 0) {
            System.out.println("RESULT: PASS (" + passed + "/" + passed + ")");
            return;
        }
        System.out.println("RESULT: FAIL (passed=" + passed + ", failed=" + failed + ")");
        for (final String failure : FAILURES) {
            System.out.println("  - " + failure);
        }
        System.exit(1);
    }

    // ==================================================================
    // golden
    // ==================================================================

    private static void testObjectiveGolden() {
        assertHex("golden/objective_add", ScoreboardWire.objective("obj",
                ScoreboardWire.OBJECTIVE_ADD, Component.text("Hello"), 0),
                "03 6F 62 6A 00 08 00 05 48 65 6C 6C 6F 00 00");
        assertHex("golden/objective_change", ScoreboardWire.objective("obj",
                ScoreboardWire.OBJECTIVE_CHANGE, Component.text("Hello"), 0),
                "03 6F 62 6A 02 08 00 05 48 65 6C 6C 6F 00 00");
        assertHex("golden/objective_remove", ScoreboardWire.objectiveRemove("obj"),
                "03 6F 62 6A 01");
    }

    private static void testDisplayGolden() {
        assertHex("golden/display_list",
                ScoreboardWire.displayObjective(DisplaySlot.PLAYER_LIST.wireOrdinal(), "obj"),
                "00 03 6F 62 6A");
        assertHex("golden/display_sidebar",
                ScoreboardWire.displayObjective(DisplaySlot.SIDEBAR.wireOrdinal(), "obj"),
                "01 03 6F 62 6A");
        assertHex("golden/display_below_name",
                ScoreboardWire.displayObjective(DisplaySlot.BELOW_NAME.wireOrdinal(), "obj"),
                "02 03 6F 62 6A");
        assertHex("golden/display_team_red",
                ScoreboardWire.displayObjective(DisplaySlot.SIDEBAR_TEAM_RED.wireOrdinal(), "obj"),
                "0F 03 6F 62 6A");
        assertHex("golden/display_clear",
                ScoreboardWire.displayObjective(DisplaySlot.SIDEBAR.wireOrdinal(), ""),
                "01 00");
    }

    private static void testScoreGolden() {
        assertHex("golden/set_score", ScoreboardWire.score("Steve", "obj", 42, null),
                "05 53 74 65 76 65 03 6F 62 6A 2A 00 00");
        assertHex("golden/set_score_negative", ScoreboardWire.score("Steve", "obj", -7, null),
                "05 53 74 65 76 65 03 6F 62 6A F9 FF FF FF 0F 00 00");
        assertHex("golden/set_score_custom_name",
                ScoreboardWire.score("Steve", "obj", 42, Component.text("hi")),
                "05 53 74 65 76 65 03 6F 62 6A 2A 01 08 00 02 68 69 00");
        assertHex("golden/reset_score", ScoreboardWire.resetScore("Steve", "obj"),
                "05 53 74 65 76 65 01 03 6F 62 6A");
        assertHex("golden/reset_score_all", ScoreboardWire.resetScore("Steve", null),
                "05 53 74 65 76 65 00");
    }

    private static void testTeamGolden() {
        final TeamParameters parameters = new TeamParameters(Component.text("Team1"),
                Component.text("["), Component.text("]"), true, false,
                NameTagVisibility.ALWAYS, Team.OptionStatus.FOR_OTHER_TEAMS, ChatColor.RED);
        assertHex("golden/team_add", ScoreboardWire.teamUpsert("t1", true, parameters),
                "02 74 31 00 08 00 05 54 65 61 6D 31 01 00 02 0C "
                + "08 00 01 5B 08 00 01 5D 00");
        assertHex("golden/team_modify", ScoreboardWire.teamUpsert("t1", false, parameters),
                "02 74 31 02 08 00 05 54 65 61 6D 31 01 00 02 0C "
                + "08 00 01 5B 08 00 01 5D");
        assertHex("golden/team_join", ScoreboardWire.teamEntries("t1", true,
                Collections.singletonList("Steve")),
                "02 74 31 03 01 05 53 74 65 76 65");
        assertHex("golden/team_leave", ScoreboardWire.teamEntries("t1", false,
                Collections.singletonList("Steve")),
                "02 74 31 04 01 05 53 74 65 76 65");
        assertHex("golden/team_remove", ScoreboardWire.teamRemove("t1"), "02 74 31 01");
    }

    private static void testPlayerInfoGolden() {
        assertHex("golden/playerinfo_display_name",
                PlayerInfoWire.updateDisplayName(PLAYER_ID, Component.text("[VIP] Steve")),
                "20 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 B2 01 "
                + "08 00 0B 5B 56 49 50 5D 20 53 74 65 76 65");
        assertHex("golden/playerinfo_clear",
                PlayerInfoWire.updateDisplayName(PLAYER_ID, null),
                "20 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 B2 00");

        // 离线 UUID 派生：与 native/src/net/login.cpp 的 mc_net_offline_uuid 同算法
        final java.util.UUID uuid = PlayerInfoWire.offlineUuid("McPlayer");
        check("playerinfo/offline_uuid_version3", uuid.version() == 3,
                "uuid=" + uuid + " version=" + uuid.version());
    }

    // ==================================================================
    // 语义
    // ==================================================================

    private static void testObjectiveSemantics() {
        final McScoreboard board = new McScoreboard();
        final Objective obj = board.registerNewObjective("obj", "dummy", Component.text("Title"),
                RenderType.INTEGER);
        check("objective/register", board.getObjective("obj") == obj
                && obj.getScoreboard() == board, "name=" + obj.getName());

        // 校验异常（文案与 CraftScoreboard 对齐）
        try {
            board.registerNewObjective("obj", "dummy", Component.text("dup"), RenderType.INTEGER);
            check("objective/duplicate_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("objective/duplicate_rejected", true, expected.getMessage());
        }
        try {
            board.registerNewObjective(null, "dummy", Component.text("x"), RenderType.INTEGER);
            check("objective/null_name_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("objective/null_name_rejected", true, expected.getMessage());
        }
        try {
            board.registerNewObjective("n", "dummy", Component.text("x"), null);
            check("objective/null_renderType_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("objective/null_renderType_rejected", true, expected.getMessage());
        }

        // 显示槽 + 双向状态
        obj.setDisplaySlot(DisplaySlot.SIDEBAR);
        check("objective/display_slot", obj.getDisplaySlot() == DisplaySlot.SIDEBAR
                && board.getObjective(DisplaySlot.SIDEBAR) == obj
                && board.occupiedSlots().contains(DisplaySlot.SIDEBAR),
                "slot=" + obj.getDisplaySlot());

        // 另一个 objective 抢占同一槽：旧 objective 的 slot 被清
        final Objective second = board.registerNewObjective("obj2", "dummy",
                Component.text("Title2"));
        second.setDisplaySlot(DisplaySlot.SIDEBAR);
        check("objective/display_slot_steal", obj.getDisplaySlot() == null
                && board.getObjective(DisplaySlot.SIDEBAR) == second,
                "old slot=" + obj.getDisplaySlot());

        // clearSlot
        board.clearSlot(DisplaySlot.SIDEBAR);
        check("objective/clear_slot", second.getDisplaySlot() == null
                && board.getObjective(DisplaySlot.SIDEBAR) == null
                && board.occupiedSlots().isEmpty(), "occupied=" + board.occupiedSlots().size());

        // renderType / displayName 变更（映射到 0x68 method=CHANGE）
        obj.setRenderType(RenderType.HEARTS);
        check("objective/renderType", obj.getRenderType() == RenderType.HEARTS
                && board.getObjective("obj") != null, "renderType=" + obj.getRenderType());
        obj.setDisplayName("\u00A7cRed Title");
        check("objective/setDisplayName_legacy",
                obj.getDisplayName().contains("Red Title"), "legacy=" + obj.getDisplayName());

        // 注销：之后操作明确抛 IllegalStateException
        obj.unregister();
        check("objective/unregister", board.getObjective("obj") == null,
                "剩余=" + board.objectiveCount());
        try {
            obj.setDisplaySlot(DisplaySlot.BELOW_NAME);
            check("objective/unregistered_rejected", false, "未抛异常");
        } catch (final IllegalStateException expected) {
            check("objective/unregistered_rejected", true, expected.getMessage());
        }
        try {
            obj.unregister();
            check("objective/double_unregister_rejected", false, "未抛异常");
        } catch (final IllegalStateException expected) {
            check("objective/double_unregister_rejected", true, expected.getMessage());
        }

        // 只读准则（health）→ 不可修改分数
        final Objective health = board.registerNewObjective("hp", Criteria.HEALTH,
                Component.text("HP"));
        check("objective/health_readonly", !health.isModifiable()
                && Criteria.HEALTH.isReadOnly() && board.getObjectivesByCriteria("health").contains(health),
                "modifiable=" + health.isModifiable());
    }

    private static void testScoreSemantics() {
        final McScoreboard board = new McScoreboard();
        final Objective obj = board.registerNewObjective("obj", "dummy", Component.text("T"));
        final Score score = obj.getScore("Steve");
        check("score/getScore_unset", !score.isScoreSet() && score.getScore() == 0
                && score.getEntry().equals("Steve") && score.getObjective() == obj,
                "entry=" + score.getEntry());

        score.setScore(42);
        check("score/setScore", score.isScoreSet() && score.getScore() == 42
                && board.setScoreCount() == 1, "value=" + score.getScore());

        // 自定义显示名（随 0x6C 下发）
        score.customName(Component.text("hi"));
        check("score/customName", score.customName() != null
                && score.customName().toString().contains("hi"),
                "customName=" + score.customName());

        // 负分数（VarInt 5 字节路径）
        score.setScore(-7);
        check("score/negative", score.getScore() == -7, "value=" + score.getScore());

        // reset：发出 0x4D
        score.resetScore();
        check("score/resetScore", !score.isScoreSet() && score.getScore() == 0
                && board.setScoreCount() == 0, "set=" + score.isScoreSet());
        try {
            score.resetScore();
            check("score/reset_unset_rejected", false, "未抛异常");
        } catch (final IllegalStateException expected) {
            check("score/reset_unset_rejected", true, expected.getMessage());
        }

        // getScores / resetScores（快照含已设置的分数）
        final Score again = obj.getScore("Steve");
        again.setScore(7);
        check("score/getScores", board.getScores("Steve").size() == 1,
                "size=" + board.getScores("Steve").size());
        board.resetScores("Steve");
        check("score/resetScores", board.getScores("Steve").isEmpty(),
                "size=" + board.getScores("Steve").size());

        // objective 注销 → 写分数抛 IllegalStateException
        final Score doomed = obj.getScore("Alex");
        doomed.setScore(1);
        obj.unregister();
        try {
            doomed.setScore(2);
            check("score/unregistered_rejected", false, "未抛异常");
        } catch (final IllegalStateException expected) {
            check("score/unregistered_rejected", true, expected.getMessage());
        }
    }

    private static void testTriggerSemantics() {
        final var board = new McScoreboard();
        final var objective = board.registerNewObjective("gate", "trigger", "Gate");
        final var score = objective.getScore("A");
        check("trigger/new_locked", !score.isScoreSet() && !score.isTriggerable(), "locked");
        board.registerNewTeam("only").addEntry("B");
        check("score/wildcard_initial", board.scoredEntries().isEmpty(), board.scoredEntries().toString());
        score.setTriggerable(true);
        check("trigger/unlock", score.isTriggerable() && score.isScoreSet() && score.getScore() == 0,
                "unlocked and initialized");
        score.setScore(-9);
        check("trigger/write_keeps_permission", score.isTriggerable() && score.getScore() == -9, "write");
        score.setTriggerable(false);
        check("trigger/relock", !score.isTriggerable() && score.getScore() == -9, "locked");
        score.setTriggerable(true);
        check("score/wildcard_scores_only", board.scoredEntries().equals(java.util.Set.of("A")),
                board.scoredEntries().toString());
        board.resetScores("A");
        check("trigger/reset_locks", !score.isTriggerable() && !score.isScoreSet(), "reset");
        final var dummy = board.registerNewObjective("plain", "dummy", "Plain").getScore("A");
        try {
            dummy.setTriggerable(true);
            check("trigger/non_trigger", false, "accepted");
        } catch (IllegalArgumentException expected) {
            check("trigger/non_trigger", !dummy.isTriggerable(), expected.getMessage());
        }
        objective.unregister();
        try {
            score.isTriggerable();
            check("trigger/unregistered", false, "unregistered accepted");
        } catch (IllegalStateException expected) {
            check("trigger/unregistered", true, expected.getMessage());
        }
    }

    private static void testTeamSemantics() {
        final McScoreboard board = new McScoreboard();
        final Team team = board.registerNewTeam("t1");
        check("team/register", board.getTeam("t1") == team && board.teamCount() == 1,
                "name=" + team.getName());
        try {
            board.registerNewTeam("t1");
            check("team/duplicate_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("team/duplicate_rejected", true, expected.getMessage());
        }

        // 成员加入/离开（0x6B join/leave）
        team.addEntry("Steve");
        team.addEntry("Alex");
        check("team/addEntry", team.getSize() == 2 && team.hasEntry("Steve")
                && board.getEntryTeam("Steve") == team,
                "size=" + team.getSize());
        check("team/removeEntry", team.removeEntry("Alex") && !team.hasEntry("Alex"),
                "size=" + team.getSize());
        team.addEntries(Arrays.asList("A", "B"));
        check("team/addEntries", team.getSize() == 3 && team.hasEntry("A"), "size=" + team.getSize());
        check("team/removeEntries", team.removeEntries(Arrays.asList("A", "B"))
                && team.getSize() == 1, "size=" + team.getSize());

        final Team second = board.registerNewTeam("move");
        second.addEntry("Steve");
        check("team/transfer", !team.hasEntry("Steve") && board.getEntryTeam("Steve") == second,
                "size=" + team.getSize());
        team.addEntries(Arrays.asList("A", "B", "C"));
        second.addEntries(Arrays.asList("A", "B", "Steve", "A"));
        check("team/bulk_transfer", team.getSize() == 1 && second.getSize() == 3
                && board.getEntryTeam("A") == second && board.getEntryTeam("B") == second
                && board.getEntryTeam("C") == team, "size=" + second.getSize());
        try {
            team.addEntries(Arrays.asList("A", null));
            check("team/invalid_batch_add", false, "accepted null entry");
        } catch (IllegalArgumentException expected) {
            check("team/invalid_batch_add", !team.hasEntry("A") && board.getEntryTeam("A") == second, "changed");
        }
        try {
            second.removeEntries(Arrays.asList("A", null));
            check("team/invalid_batch_remove", false, "accepted null entry");
        } catch (IllegalArgumentException expected) {
            check("team/invalid_batch_remove", second.hasEntry("A") && board.getEntryTeam("A") == second, "changed");
        }
        team.addEntry("Steve");
        second.unregister();
        check("team/index_unregister", board.getEntryTeam("A") == null && board.getEntryTeam("B") == null
                && board.getEntryTeam("Steve") == team, "owner after unregister");
        team.removeEntry("C");
        check("team/index_remove", board.getEntryTeam("C") == null && team.getSize() == 1, "index after remove");

        // 参数：options / 可见性 / 碰撞 / 颜色（映射到 0x6B Parameters）
        team.setAllowFriendlyFire(false);
        team.setCanSeeFriendlyInvisibles(true);
        team.setNameTagVisibility(NameTagVisibility.HIDE_FOR_OWN_TEAM);
        team.setColor(ChatColor.AQUA);
        check("team/params", !team.allowFriendlyFire() && team.canSeeFriendlyInvisibles()
                && team.getNameTagVisibility() == NameTagVisibility.HIDE_FOR_OWN_TEAM
                && team.getColor() == ChatColor.AQUA && team.hasColor(),
                "color=" + team.getColor());

        // Option 映射（NAME_TAG_VISIBILITY / COLLISION_RULE 双向；DEATH_MESSAGE 只本地）
        team.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
        check("team/option_collision", team.getOption(Team.Option.COLLISION_RULE)
                == Team.OptionStatus.NEVER, "collision="
                + team.getOption(Team.Option.COLLISION_RULE));
        team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.FOR_OTHER_TEAMS);
        check("team/option_nametag", team.getOption(Team.Option.NAME_TAG_VISIBILITY)
                == Team.OptionStatus.FOR_OTHER_TEAMS
                && team.getNameTagVisibility() == NameTagVisibility.HIDE_FOR_OTHER_TEAMS,
                "visibility=" + team.getNameTagVisibility());
        team.setOption(Team.Option.DEATH_MESSAGE_VISIBILITY, Team.OptionStatus.NEVER);
        check("team/option_death_message", team.getOption(Team.Option.DEATH_MESSAGE_VISIBILITY)
                == Team.OptionStatus.NEVER, "death=" + team.getOption(
                        Team.Option.DEATH_MESSAGE_VISIBILITY));

        // 颜色校验：格式码不是颜色
        try {
            team.setColor(ChatColor.BOLD);
            check("team/format_color_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("team/format_color_rejected", true, expected.getMessage());
        }

        // 注销：之后操作抛 IllegalStateException
        team.unregister();
        check("team/unregister", board.getTeam("t1") == null && board.teamCount() == 0,
                "teams=" + board.teamCount());
        try {
            team.addEntry("X");
            check("team/unregistered_rejected", false, "未抛异常");
        } catch (final IllegalStateException expected) {
            check("team/unregistered_rejected", true, expected.getMessage());
        }
    }

    private static void testCriteriaAndSlots() {
        // Criteria 真实值（名字/只读/默认 RenderType 与 vanilla ObjectiveCriteria 对齐）
        check("criteria/dummy", "dummy".equals(Criteria.DUMMY.getName())
                && !Criteria.DUMMY.isReadOnly()
                && Criteria.DUMMY.getDefaultRenderType() == RenderType.INTEGER,
                "dummy=" + Criteria.DUMMY.getName());
        check("criteria/health_hearts", "health".equals(Criteria.HEALTH.getName())
                && Criteria.HEALTH.isReadOnly()
                && Criteria.HEALTH.getDefaultRenderType() == RenderType.HEARTS,
                "health renderType=" + Criteria.HEALTH.getDefaultRenderType());
        check("criteria/singleton", Criteria.DUMMY == Criteria.create("dummy"),
                "内置名返回同一实例");
        check("criteria/custom", !Criteria.create("my_custom").isReadOnly(),
                "自定义准则 readOnly=false");
        try {
            Criteria.statistic(org.bukkit.Statistic.WALK_ONE_CM);
            check("criteria/statistic_rejected", false, "未抛异常");
        } catch (final UnsupportedOperationException expected) {
            check("criteria/statistic_rejected",
                    expected.getMessage().contains("缺 Statistic→准则名"),
                    expected.getMessage());
        }
        try {
            Criteria.create(null);
            check("criteria/null_rejected", false, "未抛异常");
        } catch (final IllegalArgumentException expected) {
            check("criteria/null_rejected", true, expected.getMessage());
        }

        // DisplaySlot：id 表 + NAMES 索引 + 线缆序数（0x60）
        check("display/id_table", "sidebar".equals(DisplaySlot.SIDEBAR.getId())
                && "below_name".equals(DisplaySlot.BELOW_NAME.getId())
                && "list".equals(DisplaySlot.PLAYER_LIST.getId())
                && "sidebar.team.red".equals(DisplaySlot.SIDEBAR_TEAM_RED.getId()),
                "SIDEBAR=" + DisplaySlot.SIDEBAR.getId());
        check("display/toString_is_id", DisplaySlot.SIDEBAR.toString().equals("sidebar"),
                "toString=" + DisplaySlot.SIDEBAR);
        check("display/names_index", DisplaySlot.NAMES.value("sidebar.team.yellow")
                == DisplaySlot.SIDEBAR_TEAM_YELLOW,
                "index 反查");
        check("display/by_id", DisplaySlot.byId("below_name") == DisplaySlot.BELOW_NAME
                && DisplaySlot.byId("nope") == null, "byId");
        check("display/wire_ordinals", DisplaySlot.PLAYER_LIST.wireOrdinal() == 0
                && DisplaySlot.SIDEBAR.wireOrdinal() == 1
                && DisplaySlot.BELOW_NAME.wireOrdinal() == 2
                && DisplaySlot.SIDEBAR_TEAM_RED.wireOrdinal() == 15
                && DisplaySlot.SIDEBAR_TEAM_WHITE.wireOrdinal() == 18,
                "0,1,2,15,18");
    }

    private static void testManager() {
        final ScoreboardManager manager = McScoreboardManager.instance();
        final Scoreboard main = manager.getMainScoreboard();
        check("manager/main_singleton", main == manager.getMainScoreboard(),
                "同一实例");
        final Scoreboard fresh = manager.getNewScoreboard();
        check("manager/new_scoreboard", fresh != main && fresh != manager.getNewScoreboard(),
                "每次新实例");
        check("manager/resend_no_crash", resend((McScoreboard) fresh),
                "resendToClient 无异常（无客户端时写出 0 连接）");
    }

    private static boolean resend(final McScoreboard board) {
        final Objective obj = board.registerNewObjective("side", "dummy", Component.text("Side"));
        obj.setDisplaySlot(DisplaySlot.SIDEBAR);
        obj.getScore("Steve").setScore(1);
        board.registerNewTeam("tz").addEntry("Steve");
        try {
            board.resendToClient();
            return true;
        } catch (final RuntimeException unexpected) {
            System.out.println("[P108-SB] resend exception: " + unexpected);
            return false;
        }
    }

    // ==================================================================
    // 性能
    // ==================================================================

    /** 编码性能（ns/op）：单 objective/score/team 包 + 理论下限（固定长度一次分配）。 */
    private static void bench() {
        benchPayload("set_objective", 1_000_000, () ->
                ScoreboardWire.objective("obj", ScoreboardWire.OBJECTIVE_CHANGE,
                        Component.text("Hello"), 0));
        benchPayload("set_score", 1_000_000, () -> ScoreboardWire.score("Steve", "obj", 42, null));
        benchPayload("set_display_objective", 1_000_000, () ->
                ScoreboardWire.displayObjective(1, "obj"));
    }

    private static void benchPayload(final String tag, final int iterations, final Runnable action) {
        for (int i = 0; i < iterations / 5; i++) {
            action.run();
        }
        final long[] samples = new long[5];
        for (int round = 0; round < samples.length; round++) {
            final long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                action.run();
            }
            samples[round] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(samples);
        final long median = samples[samples.length / 2];
        System.out.println("[P108-SB] bench tag=ScoreboardWire." + tag + " iters=" + iterations
                + " total_ns=" + median + " ns_per_op="
                + String.format("%.2f", (double) median / (double) iterations));
    }

    // ==================================================================
    // 断言工具
    // ==================================================================

    private static void assertHex(final String name, final byte[] actual, final String expectedHex) {
        final String actualHex = ScoreboardWire.hex(actual);
        check(name, actualHex.equals(expectedHex),
                "actual=" + actualHex + " expected=" + expectedHex);
    }

    private static void check(final String name, final boolean ok, final String detail) {
        if (ok) {
            passed++;
            System.out.println("[P108-SB] PASS " + name + " :: " + detail);
        } else {
            failed++;
            FAILURES.add(name + " :: " + detail);
            System.out.println("[P108-SB] FAIL " + name + " :: " + detail);
        }
    }

}
