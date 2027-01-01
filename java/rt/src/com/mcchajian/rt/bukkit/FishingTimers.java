package com.mcchajian.rt.bukkit;

import java.util.random.RandomGenerator;
import org.bukkit.event.player.PlayerFishEvent.State;

/** One hook has three independent countdowns. Plugin time setters operate in server ticks. */
final class FishingTimers {
    int minWait = 100, maxWait = 600, minLure = 20, maxLure = 80;
    float minAngle, maxAngle = 360, angle;
    boolean applyLure = true, sky = true, rain = true;
    double chance = -1;
    int wait, approach, bite;
    boolean open = true;
    final int reduction;

    FishingTimers(int lure) {
        reduction = Math.max(0, Math.min(255, lure)) * 100;
    }

    void waitRange(int min, int max) {
        if (min < 0 || max < min) throw new IllegalArgumentException("Expected 0 <= minimum <= maximum wait");
        minWait = min;
        maxWait = max;
    }

    void lureRange(int min, int max) {
        if (min < 0 || max < min) throw new IllegalArgumentException("Expected 0 <= minimum <= maximum lure");
        minLure = min;
        maxLure = max;
    }

    void angles(float min, float max) {
        if (!Float.isFinite(min) || !Float.isFinite(max) || min > max)
            throw new IllegalArgumentException("Invalid fishing angle range");
        minAngle = min;
        maxAngle = max;
    }

    void chance(double value) {
        if (!(value >= 0 && value <= 1)) throw new IllegalArgumentException("Bite chance outside 0..1");
        chance = value;
    }

    void setApproach(int ticks, RandomGenerator random) {
        if (ticks < 1) throw new IllegalArgumentException("Time until bite must be positive");
        if (approach <= 0 || wait > 0) angle = angle(random);
        approach = ticks;
        wait = 0;
    }

    private float angle(RandomGenerator random) {
        return (float) (minAngle + ((double) maxAngle - minAngle) * random.nextDouble());
    }

    private static int between(RandomGenerator random, int min, int max) {
        return min == max ? min : (int) random.nextLong(min, (long) max + 1);
    }

    void reset(RandomGenerator random) {
        int duration = between(random, minWait, maxWait);
        wait = applyLure ? reduction >= maxWait ? 1 : duration - reduction : duration;
        approach = 0;
        open = true;
    }

    static int progress(boolean wet, boolean dark) {
        return (wet ? 2 : 1) - (dark ? 1 : 0);
    }

    /** The bite window always advances in real ticks, regardless of sky or weather. */
    State advance(int progress, RandomGenerator random) {
        if (bite > 0) {
            if (--bite == 0) {
                wait = approach = 0;
                return State.FAILED_ATTEMPT;
            }
        } else if (approach > 0) {
            approach = Math.max(0, approach - progress);
            if (approach == 0) return State.BITE;
        } else if (wait > 0) {
            wait = Math.max(0, wait - progress);
            if (wait == 0) {
                angle = angle(random);
                approach = between(random, minLure, maxLure);
                return State.LURED;
            }
        } else reset(random);
        return null;
    }
}
