package com.mcchajian.rt.bukkit;

import com.google.gson.JsonParser;
import com.mcchajian.rt.boss.BossWire;
import com.mcchajian.rt.command.LootTables;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipInputStream;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EntityType;

/** Independent checks for the protocol 774 battle data and the public dragon boss event. */
public final class DragonBattleTest {
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static void packet() throws Exception {
        var bar = McDragonBattle.newBar();
        check(!bar.isVisible() && bar.getPlayers().isEmpty() && bar.getProgress() == 0,
                "hidden before a live binding");
        check(bar.getColor() == BarColor.PINK && bar.getStyle() == BarStyle.SOLID && bar.flagsBits() == 6,
                "dragon bar style");
        byte[] bytes = BossWire.add(bar.id(), bar.title(), .375f, bar.getColor(), bar.getStyle(), bar.flagsBits());
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            check(input.readLong() == bar.id().getMostSignificantBits()
                    && input.readLong() == bar.id().getLeastSignificantBits() && input.readByte() == 0, "ADD");
            check(input.readByte() == 10 && input.readByte() == 8 && input.readUTF().equals("translate")
                    && input.readUTF().equals("entity.minecraft.ender_dragon") && input.readByte() == 0,
                    "localized anonymous NBT");
            check(input.readFloat() == .375f && input.readByte() == 0 && input.readByte() == 0
                    && input.readByte() == 6 && input.read() == -1, "progress, overlay, music and fog");
        }
    }

    private static int emptyLoot() throws Exception {
        int checked = 0;
        String prefix = "data/minecraft/loot_table/";
        try (var tables = new ZipInputStream(DragonBattleTest.class.getResourceAsStream("/vanilla-data.zip"))) {
            for (var next = tables.getNextEntry(); next != null; next = tables.getNextEntry()) {
                var name = next.getName();
                if (!name.startsWith(prefix) || !name.endsWith(".json")) continue;
                var source = JsonParser.parseString(new String(tables.readAllBytes(), StandardCharsets.UTF_8));
                if (source.getAsJsonObject().has("pools")) continue;
                String key = "minecraft:" + name.substring(prefix.length(), name.length() - 5);
                check(LootTables.evaluate(key).isEmpty(), "nonempty roll for " + key);
                ++checked;
            }
        }
        check(checked == 43, "774 omitted pools count " + checked);
        return checked;
    }

    public static void main(String[] args) throws Exception {
        check(EntityType.ENDER_DRAGON.getEntityClass() == EnderDragon.class, "dragon API");
        check(new McWorld().getEnderDragonBattle() == null && new McWorld(1).getEnderDragonBattle() == null,
                "non-End dimension");
        check(!McDragonBattle.valid(null) && !McDragonBattle.valid(new long[6]), "truncated battle");
        check(McDragonBattle.valid(new long[]{0, 1, 1, 0, 100, 0, 10}), "defeated record");
        for (int phase = 0; phase < 11; phase++) {
            check(McDragonBattle.valid(new long[]{1, 0, 0, 0, 100, 0, phase}), "phase " + phase);
        }
        check(!McDragonBattle.valid(new long[]{1, 0, 0, 0, 100, 0, 11})
                && !McDragonBattle.valid(new long[]{1, 2, 0, 0, 100, 0, 0})
                && !McDragonBattle.valid(new long[]{-1, 0, 0, 0, 100, 0, 0}), "corrupt battle");
        check(McDragonBattle.withinRange(192, 128, 0) && McDragonBattle.withinRange(0, -64, 0)
                && !McDragonBattle.withinRange(192, 129, 0) && !McDragonBattle.withinRange(0, 128, 192.001)
                && !McDragonBattle.withinRange(Double.NaN, 128, 0), "viewer boundary");
        check(PlayerMelee.damageAtPart(1, 301) == 301 && PlayerMelee.damageAtPart(0, 301) == 301,
                "dragon head and old hosts");
        for (int part = 2; part <= 8; ++part) {
            check(PlayerMelee.damageAtPart(part, 301) == 76.25 && PlayerMelee.damageAtPart(part, .25) == .3125,
                    "dragon body scaling " + part);
        }
        check(PlayerMelee.damageAtPart(1, .009) == 0 && PlayerMelee.damageAtPart(2, Double.NaN) == 0
                && PlayerMelee.damageAtPart(9, 301) == 0 && PlayerMelee.damageAtPart(-1, 301) == 0,
                "invalid part or damage");
        packet();
        int tables = emptyLoot();
        System.out.println("PASS dragon phase, dimensions, viewer boundaries, localized bar, part damage, empty tables=" + tables);
    }
}
