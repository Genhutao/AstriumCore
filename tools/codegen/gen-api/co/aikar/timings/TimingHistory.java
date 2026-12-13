package co.aikar.timings;

public class TimingHistory {
    public static long lastMinuteTime = 0L;
    public static long timedTicks = 0L;
    public static long playerTicks = 0L;
    public static long entityTicks = 0L;
    public static long tileEntityTicks = 0L;
    public static long activatedEntityTicks = 0L;
    private static int worldIdPool = 0;
    static java.util.Map<java.lang.String, java.lang.Integer> worldMap = null;
    private final long endTime = 0L;
    private final long startTime = 0L;
    private final long totalTicks = 0L;
    private final long totalTime = 0L;
    private final co.aikar.timings.TimingHistory.MinuteReport[] minuteReports = null;
    private final co.aikar.timings.TimingHistoryEntry[] entries = null;
    final java.util.Set<org.bukkit.Material> tileEntityTypeSet = null;
    final java.util.Set<org.bukkit.entity.EntityType> entityTypeSet = null;
    private final java.util.Map<java.lang.Object, java.lang.Object> worlds = null;
    public TimingHistory() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    static void resetTicks(boolean p0) { throw new UnsupportedOperationException("stub"); }
    java.lang.Object export() { throw new UnsupportedOperationException("stub"); }
    public static class MinuteReport {
        final long time = 0L;
        final co.aikar.timings.TimingHistory.TicksRecord ticksRecord = null;
        final co.aikar.timings.TimingHistory.PingRecord pingRecord = null;
        final co.aikar.timings.TimingData fst = null;
        final double tps = 0d;
        final double usedMemory = 0d;
        final double freeMemory = 0d;
        final double loadAvg = 0d;
        public MinuteReport() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        java.util.List<java.lang.Object> export() { throw new UnsupportedOperationException("stub"); }
    }
    public static class TicksRecord {
        final long timed = 0L;
        final long player = 0L;
        final long entity = 0L;
        final long tileEntity = 0L;
        final long activatedEntity = 0L;
        public TicksRecord() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    }
    public static class Counter {
        private int count = 0;
        public Counter() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public int increment() { throw new UnsupportedOperationException("stub"); }
        public int count() { throw new UnsupportedOperationException("stub"); }
    }
    public static class PingRecord {
        final double avg = 0d;
        public PingRecord() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    }
    public static class RegionData {
        final co.aikar.timings.TimingHistory.RegionData.RegionId regionId = null;
        static com.google.common.base.Function<co.aikar.timings.TimingHistory.RegionData.RegionId, co.aikar.timings.TimingHistory.RegionData> LOADER = null;
        final java.util.Map<org.bukkit.entity.EntityType, co.aikar.timings.TimingHistory.Counter> entityCounts = null;
        final java.util.Map<org.bukkit.Material, co.aikar.timings.TimingHistory.Counter> tileEntityCounts = null;
        public RegionData() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
        public int hashCode() { throw new UnsupportedOperationException("stub"); }
        public static class RegionId {
            final int x = 0;
            final int z = 0;
            final long regionId = 0L;
            public RegionId() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
            public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
            public int hashCode() { throw new UnsupportedOperationException("stub"); }
        }
    }
}
