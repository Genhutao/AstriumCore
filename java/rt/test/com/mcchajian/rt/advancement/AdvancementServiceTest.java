package com.mcchajian.rt.advancement;

import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class AdvancementServiceTest {
    private static final String TABLE = "minecraft:recipes/decorations/crafting_table";
    private static final String ROOT = "minecraft:recipes/root";
    private static final String TICK = "unlock_right_away";
    private static final String RECIPE = "minecraft:crafting_table";
    private static final String STORY_ROOT = "minecraft:story/root";
    private static final String MINE_STONE = "minecraft:story/mine_stone";
    private static final Set<String> STONE_TOOL_MATERIALS = Set.of("minecraft:cobblestone", "minecraft:blackstone", "minecraft:cobbled_deepslate");
    private static final Instant PAPER_TIME = Instant.ofEpochMilli(1797010317301L);
    private static final Instant BUKKIT_TIME = Instant.ofEpochMilli(1797010367917L);
    // Paper R7 op-1 conn01 packet 71, excluding the packet ID and its eight-byte timestamp.
    private static final String BEFORE_TIMESTAMP = "01022c6d696e6563726166743a726563697065732f6465636f726174696f6e732f6372616674696e675f7461626c65"
            + "01166d696e6563726166743a726563697065732f726f6f740001020e6861735f7468655f72656369706511756e6c6f636b5f72696768745f6177617900"
            + "166d696e6563726166743a726563697065732f726f6f74000001010a696d706f737369626c65000002"
            + "2c6d696e6563726166743a726563697065732f6465636f726174696f6e732f6372616674696e675f7461626c650211756e6c6f636b5f72696768745f6177617901";
    private static final String AFTER_TIMESTAMP = "0e6861735f7468655f72656369706500166d696e6563726166743a726563697065732f726f6f74010a696d706f737369626c650001";

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("mcchajian-r7-advancement-test");
        try {
            archiveMatch(temp.resolve("paper"), PAPER_TIME);
            archiveMatch(temp.resolve("bukkit"), BUKKIT_TIME);
            progressAndPersistence(temp.resolve("persistence"));
            recipeTrigger(temp.resolve("recipe-trigger"));
            loadVanillaSave(temp.resolve("vanilla-save"));
            storyProgress(temp.resolve("story"));
            System.out.println("R7 ADVANCEMENT SELF-TEST OK (Paper and Bukkit packet bytes, reward retry, persistence, story triggers/displays/deltas, tab validation)");
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path entry : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(entry);
                }
            }
        }
    }

    private static void archiveMatch(Path directory, Instant timestamp) throws IOException {
        var service = new AdvancementService(directory, (uuid, rewards) -> true, Clock.fixed(timestamp, ZoneOffset.UTC));
        var player = service.open(UUID.randomUUID());
        check(player.tick(), "tick succeeded");
        byte[] captured = HexFormat.of().parseHex(BEFORE_TIMESTAMP + HexFormat.of().toHexDigits(timestamp.toEpochMilli()) + AFTER_TIMESTAMP);
        byte[] actual = player.flush().payload();
        check(actual.length == 275 && Arrays.equals(captured, actual), "matches archived 0x80 for " + timestamp);
    }

    private static void progressAndPersistence(Path directory) throws IOException {
        UUID uuid = UUID.randomUUID();
        UUID otherUuid = UUID.randomUUID();
        int[] attempts = {0};
        var service = new AdvancementService(directory, (who, recipes) -> {
            check(uuid.equals(who) && recipes.equals(List.of(RECIPE)), "recipe callback UUID and reward definition");
            return ++attempts[0] > 1;
        }, Clock.fixed(PAPER_TIME, ZoneOffset.UTC));
        Files.createDirectories(directory);
        Path file = directory.resolve(uuid + ".json");
        String initial = """
                {
                  "minecraft:adventure/adventuring_time": {"criteria":{"minecraft:plains":"2026-12-12 01:31:58 +0800"},"done":false},
                  "custom:unknown": {"v":null,"nested":[1,true,"雪"]},
                  "minecraft:recipes/decorations/crafting_table": {"criteria":{"future":"opaque"},"extra":{"foo":13},"done":false},
                  "DataVersion":4671
                }
                """;
        Files.writeString(file, initial);
        var player = service.open(uuid);
        check(!player.isDone(TABLE) && !player.isDone(ROOT), "fresh player is incomplete");
        check(player.flush() == null, "empty visibility has no packet");
        check(!player.tick(), "reward send failure is retryable");
        check(player.obtainedAt(TABLE, TICK) == null && player.flush() == null, "failed reward is invisible");
        player.save();
        check(Files.readString(file).equals(initial), "failed reward did not dirty storage");
        check(player.tick(), "reward retry succeeded");
        check(player.tick() && attempts[0] == 2, "tick grants once");
        check(!player.grant(TABLE, TICK), "duplicate grant rejected");
        check(player.obtainedAt(TABLE, TICK).equals(PAPER_TIME), "wire timestamp has millisecond precision");
        check(player.isDone(TABLE) && !player.isDone(ROOT), "either criterion is sufficient without completing the parent");
        var pending = player.flush();
        check(pending == player.flush() && pending.payload()[0] == 1, "failed native send retries the reset snapshot");
        pending.payload()[0] = 0;
        check(pending.payload()[0] == 1, "caller cannot mutate snapshot bytes");
        player.acknowledge(pending);
        check(player.flush() == null, "acknowledged snapshot is clean");

        check(player.grant(TABLE, "has_the_recipe") && attempts[0] == 2, "explicit grant on done advancement cannot duplicate reward");
        var progressOnly = player.flush();
        check(Arrays.equals(Arrays.copyOf(progressOnly.payload(), 4), new byte[] {0, 0, 0, 1}), "progress-only delta");
        check(player.revoke(TABLE, "has_the_recipe"), "revoke between snapshot and acknowledgement");
        player.acknowledge(progressOnly);
        var correction = player.flush();
        check(correction != null && !Arrays.equals(correction.payload(), progressOnly.payload()), "acknowledging an earlier snapshot keeps later mutations dirty");
        player.acknowledge(correction);
        player.save();

        var before = JsonParser.parseString(initial).getAsJsonObject();
        var saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        for (String key : List.of("minecraft:adventure/adventuring_time", "custom:unknown", "DataVersion")) {
            check(saved.get(key).equals(before.get(key)), "preserve " + key);
        }
        var savedTable = saved.getAsJsonObject(TABLE);
        check(savedTable.getAsJsonObject("criteria").get(TICK).getAsString().equals("2026-12-11 17:31:57 +0000"), "vanilla JSON timestamp");
        check(savedTable.getAsJsonObject("criteria").get("future").getAsString().equals("opaque"), "preserve unknown criterion");
        check(savedTable.get("extra").equals(before.getAsJsonObject(TABLE).get("extra")), "preserve unknown progress fields");
        check(savedTable.get("done").getAsBoolean(), "persist requirement completion");

        var restarted = new AdvancementService(directory, (who, rewards) -> {
            throw new AssertionError("already done after load, no reward replay");
        });
        var reopened = restarted.open(uuid);
        check(reopened.obtainedAt(TABLE, TICK).equals(PAPER_TIME.truncatedTo(ChronoUnit.SECONDS)), "restart uses vanilla second precision");
        check(reopened.tick() && reopened.flush().payload()[0] == 1, "reconnect full reset without duplicate reward");
        var other = restarted.open(otherUuid);
        check(!other.isDone(TABLE) && other.obtainedAt(TABLE, TICK) == null, "isolated by UUID");

        player.resetClient();
        var reset = player.flush();
        check(reset.payload()[0] == 1, "manual reset");
        player.acknowledge(reset);
        check(player.revoke(TABLE, TICK) && !player.revoke(TABLE, TICK), "revoke is idempotent");
        var removal = player.flush();
        check(Arrays.equals(Arrays.copyOf(removal.payload(), 3), new byte[] {0, 0, 2}), "remove child and parent when no completion remains");
        player.acknowledge(removal);
        player.save();
        var afterRevoke = JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject(TABLE);
        check(!afterRevoke.get("done").getAsBoolean() && afterRevoke.getAsJsonObject("criteria").has("future"), "save revoked progress alongside unknown criterion");

        // Saving a revoke and regrant together must replace the old persisted timestamp.
        Files.writeString(file, saved.toString());
        Instant later = PAPER_TIME.plusSeconds(42);
        var timeShifted = new AdvancementService(directory, (who, recipes) -> true, Clock.fixed(later, ZoneOffset.UTC));
        var regrant = timeShifted.open(uuid);
        check(regrant.revoke(TABLE, TICK) && regrant.tick(), "regrant after revoke");
        regrant.save();
        check(timeShifted.open(uuid).obtainedAt(TABLE, TICK).equals(later.truncatedTo(ChronoUnit.SECONDS)), "regrant updates persisted time");
    }

    private static void recipeTrigger(Path directory) throws IOException {
        var service = new AdvancementService(directory, (uuid, recipes) -> recipes.equals(List.of(RECIPE)), Clock.fixed(PAPER_TIME, ZoneOffset.UTC));
        var player = service.open(UUID.randomUUID());
        check(player.recipeUnlocked("minecraft:furnace") && !player.isDone(TABLE), "recipe condition filters unrelated recipes");
        check(player.recipeUnlocked(RECIPE) && player.isDone(TABLE), "recipe-unlocked criterion completes the advancement");
        check(player.tick() && player.obtainedAt(TABLE, TICK) == null, "completed advancement has no tick listener");
        player.save();
    }

    private static void loadVanillaSave(Path directory) throws IOException {
        Files.createDirectories(directory);
        UUID uuid = UUID.randomUUID();
        Path file = directory.resolve(uuid + ".json");
        // The archived Paper entry uses the server's +0800 zone.
        String archive = """
                {"minecraft:recipes/decorations/crafting_table":{"criteria":{"unlock_right_away":"2026-12-12 01:31:57 +0800"},"done":true},"minecraft:adventure/adventuring_time":{"criteria":{"minecraft:plains":"2026-12-12 01:31:58 +0800"},"done":false},"DataVersion":4671}
                """;
        Files.writeString(file, archive);
        var service = new AdvancementService(directory, (who, recipes) -> {
            throw new AssertionError("saved criteria must not replay rewards");
        });
        var loaded = service.open(uuid);
        check(loaded.tick() && loaded.isDone(TABLE), "load the archived Paper save");
        check(loaded.obtainedAt(TABLE, TICK).equals(PAPER_TIME.truncatedTo(ChronoUnit.SECONDS)), "load vanilla timestamp with nonzero offset");
        loaded.save();
        check(Files.readString(file).equals(archive), "unchanged vanilla save retains original bytes");
    }

    private static void storyProgress(Path directory) throws IOException {
        UUID uuid = UUID.randomUUID();
        var service = new AdvancementService(directory, (who, recipes) -> true, Clock.fixed(PAPER_TIME, ZoneOffset.UTC));
        check(service.trackedInventoryItems().equals(Set.of(RECIPE, "minecraft:cobblestone", "minecraft:blackstone", "minecraft:cobbled_deepslate")),
                "indexed predicates match the Mojang item selector and tag");
        check(!service.tracksInventoryItem("minecraft:stone") && !service.tracksInventoryItem(null), "exclude unrelated items");
        for (String stoneMaterial : STONE_TOOL_MATERIALS) {
            var mineFirst = service.open(UUID.randomUUID());
            check(mineFirst.inventoryChanged(stoneMaterial) && mineFirst.isDone(MINE_STONE) && !mineFirst.isDone(STORY_ROOT),
                    "stone tool material completes child independently: " + stoneMaterial);
            var update = mineFirst.flush();
            check(update != null && update.payload()[0] == 1, "child completion reveals ancestry on initial snapshot");
            mineFirst.acknowledge(update);
            check(mineFirst.selectTab(STORY_ROOT) != null, "visible unfinished root can be selected");
        }

        var player = service.open(uuid);
        check(player.tick(), "recipe tick grants before story");
        player.acknowledge(player.flush());
        check(player.selectTab(STORY_ROOT) == null && player.selectTab(ROOT) == null, "reject invisible story and displayless recipe roots");
        check(!player.inventoryChanged(null) && !player.inventoryChanged("minecraft:stone") && player.flush() == null,
                "nonmatching inventory changes leave state and packet clean");
        check(player.inventoryChanged(RECIPE) && player.isDone(STORY_ROOT) && !player.isDone(MINE_STONE), "crafting table grants story root");
        var story = player.flush();
        var input = payloadReader(story.payload());
        check(!input.readBoolean() && varInt(input) == 2, "story root and preview child are an addition delta");
        assertDisplayDefinition(input, MINE_STONE, STORY_ROOT, "mine_stone", 913, 2, null, 1.0F, "get_stone");
        assertDisplayDefinition(input, STORY_ROOT, null, "root", 27, 1, "minecraft:gui/advancements/backgrounds/stone", 0.0F, "crafting_table");
        check(varInt(input) == 0 && varInt(input) == 2, "story addition has two progress entries, no removals");
        assertProgress(input, MINE_STONE, "get_stone", null);
        assertProgress(input, STORY_ROOT, "crafting_table", PAPER_TIME);
        check(input.readBoolean() && input.read() == -1, "story packet toast flag and exact end");
        check(player.selectTab(STORY_ROOT) == null, "unacknowledged definition cannot be selected");
        player.acknowledge(story);
        check(player.selectTab("custom:unknown") == null && player.selectTab(MINE_STONE) == null, "reject unknown and child tabs");
        byte[] selected = player.selectTab(STORY_ROOT);
        check(Arrays.equals(selected, player.selectTab(STORY_ROOT)), "unacknowledged tab reply is retryable");
        input = payloadReader(selected);
        check(input.readBoolean() && readString(input).equals(STORY_ROOT) && input.read() == -1, "selected-tab packet carries nullable identifier");
        player.acknowledgeTab(STORY_ROOT);
        check(player.selectTab(STORY_ROOT) == null && player.selectTab(MINE_STONE) == null && player.selectTab(ROOT) == null,
                "duplicate and invalid tab requests keep selection unchanged");
        check(Arrays.equals(player.selectTab(null), new byte[] {0}), "clear selection packet");
        player.acknowledgeTab(null);
        check(Arrays.equals(selected, player.selectTab(STORY_ROOT)), "selection can be restored after clear");
        player.acknowledgeTab(STORY_ROOT);

        check(player.inventoryChanged("minecraft:blackstone") && player.isDone(MINE_STONE), "previewed node completes on matching stack");
        check(!player.inventoryChanged("minecraft:cobbled_deepslate") && !player.inventoryChanged(RECIPE), "story grants are idempotent");
        var delta = player.flush();
        input = payloadReader(delta.payload());
        check(!input.readBoolean() && varInt(input) == 0 && varInt(input) == 0 && varInt(input) == 1, "mine stone progress-only delta");
        assertProgress(input, MINE_STONE, "get_stone", PAPER_TIME);
        check(input.readBoolean() && input.read() == -1, "mine stone delta end");
        player.acknowledge(delta);
        player.save();
        var reopened = service.open(uuid);
        check(reopened.isDone(STORY_ROOT) && reopened.isDone(MINE_STONE), "story triggers persist across sessions");

        check(player.revoke(STORY_ROOT, "crafting_table") && player.revoke(MINE_STONE, "get_stone"), "revoke both story criteria");
        var removal = player.flush();
        input = payloadReader(removal.payload());
        check(!input.readBoolean() && varInt(input) == 0 && varInt(input) == 2
                && readString(input).equals(MINE_STONE) && readString(input).equals(STORY_ROOT), "only story nodes removed");
        check(varInt(input) == 0 && input.readBoolean() && input.read() == -1, "story removal carries no progress");
        player.acknowledge(removal);
        check(player.selectTab(STORY_ROOT) == null && player.selectTab(null) == null, "removal clears acknowledged selection");
    }

    private static void assertDisplayDefinition(DataInputStream input, String id, String parent, String translationName,
                                                int iconId, int flags, String background, float x, String criterion) throws IOException {
        check(readString(input).equals(id) && input.readBoolean() == (parent != null), "displayed advancement ID and parent flag");
        if (parent != null) {
            check(readString(input).equals(parent), "displayed advancement parent");
        }
        check(input.readBoolean(), "display flag");
        assertTranslation(input, "advancements.story." + translationName + ".title");
        assertTranslation(input, "advancements.story." + translationName + ".description");
        check(varInt(input) == 1 && varInt(input) == iconId && varInt(input) == 0 && varInt(input) == 0, "icon stack and empty patch");
        check(varInt(input) == 0 && input.readInt() == flags, "task type and display flags");
        if (background != null) {
            check(readString(input).equals(background), "root background texture identifier");
        }
        check(input.readFloat() == x && input.readFloat() == 0.0F, "display coordinates for the supported story branch");
        check(varInt(input) == 1 && varInt(input) == 1 && readString(input).equals(criterion) && input.readBoolean(), "requirements and telemetry");
    }

    private static void assertTranslation(DataInputStream input, String expected) throws IOException {
        check(input.readUnsignedByte() == 10 && input.readUnsignedByte() == 8 && input.readUTF().equals("translate")
                && input.readUTF().equals(expected) && input.readUnsignedByte() == 0, "network NBT translation " + expected);
    }

    private static void assertProgress(DataInputStream input, String id, String criterion, Instant timestamp) throws IOException {
        check(readString(input).equals(id) && varInt(input) == 1 && readString(input).equals(criterion)
                && input.readBoolean() == (timestamp != null), "criterion progress " + id);
        if (timestamp != null) {
            check(input.readLong() == timestamp.toEpochMilli(), "progress timestamp " + id);
        }
    }

    private static DataInputStream payloadReader(byte[] payload) {
        return new DataInputStream(new ByteArrayInputStream(payload));
    }

    private static String readString(DataInputStream input) throws IOException {
        return new String(input.readNBytes(varInt(input)), StandardCharsets.UTF_8);
    }

    private static int varInt(DataInputStream input) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int next = input.readUnsignedByte();
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("Test encountered an oversized VarInt");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
