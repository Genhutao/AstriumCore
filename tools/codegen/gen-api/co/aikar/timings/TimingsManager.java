package co.aikar.timings;

public final class TimingsManager {
    static final java.util.Map<co.aikar.timings.TimingIdentifier, co.aikar.timings.TimingHandler> TIMING_MAP = null;
    public static final co.aikar.timings.FullServerTickHandler FULL_SERVER_TICK = null;
    public static final co.aikar.timings.TimingHandler TIMINGS_TICK = null;
    public static final co.aikar.timings.Timing PLUGIN_GROUP_HANDLER = null;
    public static java.lang.String url = null;
    public static java.util.List<java.lang.String> hiddenConfigs = null;
    public static boolean privacy = false;
    static final java.util.List<co.aikar.timings.TimingHandler> HANDLERS = null;
    static final java.util.List<co.aikar.timings.TimingHistory.MinuteReport> MINUTE_REPORTS = null;
    static com.google.common.collect.EvictingQueue<co.aikar.timings.TimingHistory> HISTORY = null;
    static long timingStart = 0L;
    static long historyStart = 0L;
    static boolean needsFullReset = false;
    static boolean needsRecheckEnabled = false;
    public TimingsManager() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    static void reset() { throw new UnsupportedOperationException("stub"); }
    static void tick() { throw new UnsupportedOperationException("stub"); }
    static void stopServer() { throw new UnsupportedOperationException("stub"); }
    static void recheckEnabled() { throw new UnsupportedOperationException("stub"); }
    static void resetTimings() { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.TimingHandler getHandler(java.lang.String p0, java.lang.String p1, co.aikar.timings.Timing p2) { throw new UnsupportedOperationException("stub"); }
    public static co.aikar.timings.Timing getCommandTiming(java.lang.String p0, org.bukkit.command.Command p1) { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.plugin.Plugin getPluginByClassloader(java.lang.Class<?> p0) { throw new UnsupportedOperationException("stub"); }
}
