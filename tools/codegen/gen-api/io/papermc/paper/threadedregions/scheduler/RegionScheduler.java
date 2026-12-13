package io.papermc.paper.threadedregions.scheduler;

public interface RegionScheduler {
    void execute(org.bukkit.plugin.Plugin p0, org.bukkit.World p1, int p2, int p3, java.lang.Runnable p4);
    default void execute(org.bukkit.plugin.Plugin p0, org.bukkit.Location p1, java.lang.Runnable p2) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.threadedregions.scheduler.ScheduledTask run(org.bukkit.plugin.Plugin p0, org.bukkit.World p1, int p2, int p3, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p4);
    default io.papermc.paper.threadedregions.scheduler.ScheduledTask run(org.bukkit.plugin.Plugin p0, org.bukkit.Location p1, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p2) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runDelayed(org.bukkit.plugin.Plugin p0, org.bukkit.World p1, int p2, int p3, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p4, long p5);
    default io.papermc.paper.threadedregions.scheduler.ScheduledTask runDelayed(org.bukkit.plugin.Plugin p0, org.bukkit.Location p1, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p2, long p3) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtFixedRate(org.bukkit.plugin.Plugin p0, org.bukkit.World p1, int p2, int p3, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p4, long p5, long p6);
    default io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtFixedRate(org.bukkit.plugin.Plugin p0, org.bukkit.Location p1, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p2, long p3, long p4) { throw new UnsupportedOperationException("stub"); }
}
