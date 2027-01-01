package com.mcchajian.rt.bukkit;

import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerFishEvent.State;

/** Does not require an attached world or a running server. */
public final class FishingTest {
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static void reject(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Accepted an invalid hook parameter");
        } catch (IllegalArgumentException expected) {}
    }

    private static void timing() {
        var rng = new Random(2);
        var t = new FishingTimers(1);
        t.waitRange(101, 101);
        t.lureRange(2, 2);
        t.angles(180, 180);
        t.reset(rng);
        check(t.wait == 1 && t.approach == 0 && t.bite == 0, "lure reduction");
        check(t.advance(FishingTimers.progress(false, true), rng) == null && t.wait == 1, "shade");
        check(t.advance(FishingTimers.progress(true, true), rng) == State.LURED, "lured");
        check(t.approach == 2 && t.angle == 180, "approach");
        check(t.advance(FishingTimers.progress(true, false), rng) == State.BITE, "rain advances by two");
        t.bite = 2;
        check(t.advance(2, rng) == null && t.bite == 1, "fixed bite duration");
        check(t.advance(0, rng) == State.FAILED_ATTEMPT && t.bite == 0, "missed bite");
        t.applyLure = false;
        t.reset(rng);
        check(t.wait == 101 && t.advance(1, rng) == null && t.wait == 100, "no lure");
        t.setApproach(2, rng);
        check(t.wait == 0 && t.approach == 2, "explicit bite");
        t.waitRange(0, Integer.MAX_VALUE);
        for (int i = 0; i < 500; i++) {
            t.reset(rng);
            check(t.wait >= 0, "maximum duration overflowed");
        }
        reject(() -> t.setApproach(0, rng));
        reject(() -> t.waitRange(2, 1));
        reject(() -> t.lureRange(-1, 60));
        reject(() -> t.angles(Float.NaN, 60));
        reject(() -> t.chance(1.1));
        reject(() -> t.chance(Double.NaN));
        var event = new PlayerFishEvent(null, null, null, State.FAILED_ATTEMPT);
        event.setExpToDrop(27);
        event.setCancelled(true);
        check(event.getExpToDrop() == 27 && event.isCancelled() && event.getHand() == null
                && event.getHandlers() == PlayerFishEvent.getHandlerList(), "event");
    }

    private static void water() {
        int clear = -1, flowing = -1, obstacle = -1;
        for (int i = 0; i < BlockShapes.stateCount(); ++i) {
            if (!FishingWater.water(i)) continue;
            if (!BlockShapes.source(i)) flowing = i;
            else if (BlockShapes.hasCollision(i)) obstacle = i;
            else clear = i;
        }
        check(clear > 0 && flowing > 0 && obstacle > 0, "water states");
        long[] rows = new long[200];
        for (int n = 0; n < 100; n++) {
            rows[2*n] = n < 50 ? clear : 0;
            rows[2*n+1] = -1;
        }
        check(FishingWater.open(rows), "source pond");
        for (int n = 0; n < 100; n++) {
            long original = rows[2*n];
            for (long bad : new long[]{-1, obstacle, flowing, n < 50 ? 0 : clear}) {
                rows[2*n] = bad;
                check(!FishingWater.open(rows), "invalid cell " + n);
            }
            rows[2*n] = original;
        }
        for (int n = 75; n < 100; n++) rows[2*n] = clear;
        check(!FishingWater.open(rows), "water above air");
        for (int n = 50; n < 75; n++) rows[2*n] = clear;
        check(FishingWater.open(rows), "deep pond");
        for (int n = 0; n < 25; n++) rows[2*n] = 0;
        check(!FishingWater.open(rows), "air below water");
    }

    public static void main(String[] args) {
        timing();
        water();
        var eye = new Location(null, 0, 5, 0, -90, 0);
        var speed = Fishing.cast(eye, ThreadLocalRandom.current());
        check(speed.getX() > 1.08 && speed.getX() < 1.12 && Math.abs(eye.getX() - .3) < .0001, "aim");
        eye.setPitch(90);
        check(Fishing.cast(eye, ThreadLocalRandom.current()).getY() < -2.9, "downwards cast");
        System.out.println("PASS fishing timers, open water, event state and launch");
    }
}
