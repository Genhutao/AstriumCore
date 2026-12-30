package com.mcchajian.rt.bukkit;

/**
 * The experience bar (level + progress) and historical XpTotal are independent.
 * A plugin or /xp may set the level without touching the historical counter.
 */
record ExperiencePoints(int level, float progress, int total) {
    // At higher command-supplied levels the public int cost saturates. Extend the
    // cumulative curve linearly there so all intermediates remain exact longs.
    private static final int COST_LIMIT = (int) ((Integer.MAX_VALUE + 158L) / 9L);

    static int next(final int level) {
        if (level > COST_LIMIT) return Integer.MAX_VALUE;
        if (level >= 31) return (int) (9L * level - 158);
        if (level >= 16) return 5 * level - 38;
        return 2 * level + 7;
    }

    private static long minimum(final int level) {
        if (level <= 16) return (long) level * (level + 6);
        if (level <= 31) return (5L * level * level - 81L * level + 720) / 2;
        final long n = Math.min(level, COST_LIMIT + 1);
        return (9 * n * n - 325 * n + 4440) / 2 + (level - n) * Integer.MAX_VALUE;
    }

    private static int bounded(final long value) {
        return (int) Math.clamp(value, 0L, Integer.MAX_VALUE);
    }

    static int total(final int level, final float progress) {
        return bounded(minimum(level) + Math.round((double) progress * next(level)));
    }

    static ExperiencePoints fromPoints(final int points) {
        return split(Math.max(0, points), Math.max(0, points), 0.0d);
    }

    static ExperiencePoints add(int level, float progress, int total, int delta) {
        level = Math.max(0, level);
        final int cost = next(level);
        final double bar = (double) progress * cost;
        final double nearest = Math.rint(bar);
        // Recover exact integer points sent through a float progress bar. A
        // plugin-supplied fractional point (e.g. setExp(0.5f) at level 0)
        // must survive subsequent changes, including crossing a level.
        final double exact = Math.abs(bar - nearest) <= 0.5d * Math.ulp(progress) * cost ? nearest : bar;
        final double offset = exact + delta;
        final int updated = bounded((long) Math.max(0, total) + delta);
        if (offset >= 0 && offset < cost) {
            return new ExperiencePoints(level, (float) (offset / cost), updated);
        }
        // Keep large cumulative totals in integer space. A double cannot
        // distinguish adjacent points near Integer.MAX_VALUE levels.
        final long whole = (long) Math.floor(offset);
        final long points = minimum(level) + whole;
        if (points < 0) return new ExperiencePoints(0, 0f, 0);
        return split(points, updated, offset - whole);
    }

    private static ExperiencePoints split(final long points, final int total, final double fraction) {
        int lo = 0, hi = points <= Integer.MAX_VALUE ? 32768 : Integer.MAX_VALUE;
        while (lo < hi) {
            final int mid = lo + (int) (((long) hi - lo + 1) / 2);
            if (minimum(mid) <= points) lo = mid;
            else hi = mid - 1;
        }
        final long remainder = points - minimum(lo);
        return new ExperiencePoints(lo, Math.min(1f, (float) ((remainder + fraction) / next(lo))), total);
    }
}
