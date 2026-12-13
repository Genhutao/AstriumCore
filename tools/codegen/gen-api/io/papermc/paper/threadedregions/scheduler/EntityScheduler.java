package io.papermc.paper.threadedregions.scheduler;

public interface EntityScheduler {
    boolean execute(org.bukkit.plugin.Plugin p0, java.lang.Runnable p1, java.lang.Runnable p2, long p3);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask run(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, java.lang.Runnable p2);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runDelayed(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, java.lang.Runnable p2, long p3);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtFixedRate(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, java.lang.Runnable p2, long p3, long p4);
}
