package com.mcchajian.rt.bukkit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.event.entity.EntityExplodeEvent;

/** Pure protocol and plugin proposal checks. The ghast probe exercises native callbacks. */
public final class FireballTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void snapshots() {
        int immune = 0;
        for (var type : org.bukkit.entity.EntityType.values())
            if (com.mcchajian.rt.entity.CombatMob.fireImmune(type)) immune++;
        check(immune == 12 && com.mcchajian.rt.entity.CombatMob.fireImmune(org.bukkit.entity.EntityType.BLAZE)
                && !com.mcchajian.rt.entity.CombatMob.fireImmune(org.bukkit.entity.EntityType.ENDERMAN),
                "living fire immunity registry");
        double[] row = {485, 1, 65535, 0, -2.5, 94, -99, -.25, 0, .8, 1, 12, 1};
        check(FireballView.valid(row, 0, 1), "valid row");
        check(!FireballView.valid(row, 0, 2) && !FireballView.valid(row, 1, 1) &&
                !FireballView.valid(row, -1, 1) && !FireballView.valid(null, 0, 0), "bounds");
        for (int i = 0; i < row.length; i++) {
            double[] bad = row.clone();
            bad[i] = Double.NaN;
            check(!FireballView.valid(bad, 0, 1), "NaN at " + i);
            bad[i] = Double.POSITIVE_INFINITY;
            check(!FireballView.valid(bad, 0, 1), "infinite at " + i);
        }
        for (int i : new int[]{0, 1, 2, 3, 10, 11, 12}) {
            double[] bad = row.clone();
            bad[i] = -1;
            check(!FireballView.valid(bad, 0, 1), "negative at " + i);
        }
        row[2] = 12;
        row[3] = 1;
        row[12] = 0;
        check(FireballView.valid(row, 0, 1), "reflected, non-incendiary");
        double[] typed = Arrays.copyOf(row, 14);
        for (int type : new int[]{118, 52, 0, 119, -1}) {
            typed[13] = type;
            check(FireballView.valid(typed, 0, 1) == (type == 52 || type == 118), "type " + type);
        }
        typed[13] = 118;
        for (var template : List.of(row, typed)) {
            var ambiguous = new double[13 * 14];
            for (int offset = 0; offset < ambiguous.length; offset += template.length) {
                System.arraycopy(template, 0, ambiguous, offset, template.length);
                ambiguous[offset] += offset;
            }
            check(FireballView.stride(ambiguous, 1) == template.length, "ambiguous legacy row width");
            check(FireballView.valid(ambiguous, template.length, 1), "second shot");
        }
        check(FireballEvents.fireTicks(5f) == 100 && FireballEvents.fireTicks(1.25f) == 25 &&
                FireballEvents.fireTicks(-1f) == 0 && FireballEvents.fireTicks(Float.NaN) == 0 &&
                FireballEvents.fireTicks(Float.POSITIVE_INFINITY) == 0 &&
                FireballEvents.fireTicks(Float.MAX_VALUE) == 1_000_000, "bounded combustion");
    }

    private static void selection() {
        McWorld world = new McWorld(1);
        int[] xyz = {-31, 100, 90, 0, -64, -7, 29999999, 40, -120, 0, -64, -7};
        var first = new McBlock(world, -31, 100, 90);
        var second = new McBlock(world, 0, -64, -7);
        var third = new McBlock(world, 29999999, 40, -120);
        List<Block> list = new ArrayList<>(List.of(first, second, third));
        var event = new EntityExplodeEvent(null, new Location(world, 2, 3, 4), list, 1f,
                ExplosionResult.DESTROY_WITH_DECAY);
        check(event.getHandlers() == EntityExplodeEvent.getHandlerList() &&
                event.getExplosionResult() == ExplosionResult.DESTROY_WITH_DECAY && !event.isCancelled(), "handlers");
        event.getLocation().setY(808);
        check(event.getLocation().getY() == 3, "location alias");
        event.setCancelled(true);
        event.setYield(.375f);
        var blocks = event.blockList();
        blocks.removeFirst();
        blocks.addFirst(new McBlock(new McWorld(0), -31, 100, 90));
        blocks.addFirst(new McBlock(world, -31, 1124, 90)); // collision with first in packed block key
        blocks.add(new McBlock(world, 50, 40, 9));
        blocks.add(third);
        blocks.add(null);
        int bits = Float.floatToIntBits(.375f);
        check(event.isCancelled() && Arrays.equals(FireballEvents.approved(world, xyz, blocks, event.getYield()),
                new int[]{bits, 1, 2}), "filter, duplicate, foreign world, additions and packed-key aliases");
        check(Arrays.equals(FireballEvents.approved(world, xyz, List.of(third, second, first), .375f),
                new int[]{bits, 2, 1, 0}), "order");
        check(Arrays.equals(FireballEvents.approved(world, xyz, List.of(), 0), new int[]{0}), "all removed");
        check(FireballEvents.approved(world, xyz, blocks, Float.NaN) == null &&
                FireballEvents.approved(world, xyz, blocks, Float.POSITIVE_INFINITY) == null &&
                FireballEvents.approved(world, xyz, blocks, -2) == null, "invalid yield");
        check(FireballEvents.blocks(1, 23, 0, 0, 0, 0, 1, new int[2]) == null &&
                FireballEvents.blocks(1, 23, 0, 0, 0, 0, 1, new int[3 * 65537]) == null, "invalid shape");
    }

    public static void main(String[] args) {
        snapshots();
        selection();
        System.out.println("PASS ghast and blaze snapshots, combustion, bounded same-world EntityExplodeEvent edits");
    }
}
