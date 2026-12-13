package co.aikar.timings;

public final class Timings {
    static final java.util.List<org.bukkit.command.CommandSender> requestingReport = null;
    private static final int MAX_HISTORY_FRAMES = 12;
    public static final co.aikar.timings.Timing NULL_HANDLER = null;
    static boolean timingsEnabled = false;
    static boolean verboseEnabled = false;
    private static int historyInterval = 0;
    private static int historyLength = 0;
    private static boolean warnedAboutDeprecationOnEnable = false;
    public Timings() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static co.aikar.timings.Timing of(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public static co.aikar.timings.Timing of(org.bukkit.plugin.Plugin p0, java.lang.String p1, co.aikar.timings.Timing p2) { throw new UnsupportedOperationException("stub"); }
    public static co.aikar.timings.Timing ofStart(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public static co.aikar.timings.Timing ofStart(org.bukkit.plugin.Plugin p0, java.lang.String p1, co.aikar.timings.Timing p2) { throw new UnsupportedOperationException("stub"); }
    public static boolean isTimingsEnabled() { throw new UnsupportedOperationException("stub"); }
    public static void setTimingsEnabled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public static net.kyori.adventure.text.Component deprecationMessage() { throw new UnsupportedOperationException("stub"); }
    public static boolean isVerboseTimingsEnabled() { throw new UnsupportedOperationException("stub"); }
    public static void setVerboseTimingsEnabled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public static int getHistoryInterval() { throw new UnsupportedOperationException("stub"); }
    public static void setHistoryInterval(int p0) { throw new UnsupportedOperationException("stub"); }
    public static int getHistoryLength() { throw new UnsupportedOperationException("stub"); }
    public static void setHistoryLength(int p0) { throw new UnsupportedOperationException("stub"); }
    public static void reset() { throw new UnsupportedOperationException("stub"); }
    public static void generateReport(org.bukkit.command.CommandSender p0) { throw new UnsupportedOperationException("stub"); }
    public static void generateReport(co.aikar.timings.TimingsReportListener p0) { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.TimingHandler ofSafe(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.Timing ofSafe(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.TimingHandler ofSafe(java.lang.String p0, co.aikar.timings.Timing p1) { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.TimingHandler ofSafe(java.lang.String p0, java.lang.String p1, co.aikar.timings.Timing p2) { throw new UnsupportedOperationException("stub"); }
}
