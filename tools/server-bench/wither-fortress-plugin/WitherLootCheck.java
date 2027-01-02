package com.mcchajian.rt.bukkit;

import java.util.random.RandomGenerator;
import org.bukkit.Material;

/** Boundary checks against the runtime fallback. Never packaged in the Paper plugin. */
public final class WitherLootCheck {
    record Fixed(double value) implements RandomGenerator {
        @Override public long nextLong() { throw new AssertionError("Unexpected draw"); }
        @Override public float nextFloat() { return Math.nextDown(1.f); }
        @Override public double nextDouble() { return value; }
        @Override public int nextInt(int origin, int bound) { return bound-1; }
        @Override public int nextInt(int bound) { return bound-1; }
    }

    static void roll(boolean killer, int looting, double sample, int skulls) {
        int coal=0,bones=0,heads=0;
        var items=WitherSkeletonRules.fallback(killer,looting,new Fixed(sample));
        for (var item:items) {
            int n=item.getAmount();
            if (n<1 || n>64) throw new AssertionError("Overflow "+item);
            if (item.getType()==Material.COAL) coal+=n;
            else if (item.getType()==Material.BONE) bones+=n;
            else if (item.getType()==Material.WITHER_SKELETON_SKULL) heads+=n;
            else throw new AssertionError(item);
        }
        int bonus=killer?looting:0;
        if (coal!=1+bonus || bones!=2+bonus || heads!=skulls)
            throw new AssertionError(killer+"/"+looting+"/"+sample+" -> "+items);
    }

    public static void main(String[] args) {
        for (int level=0;level<=3;++level) {
            double chance=(25+10*level)/1000.;
            roll(true,level,chance-.0000001,1);
            roll(true,level,chance+.0000001,0);
        }
        roll(false,255,0.,0);
        roll(true,255,.9999999,1);
        System.out.println("PASS 10 Wither skeleton loot boundaries");
    }
}
