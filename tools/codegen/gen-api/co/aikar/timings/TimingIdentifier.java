package co.aikar.timings;

final class TimingIdentifier {
    static final java.util.Map<java.lang.String, co.aikar.timings.TimingIdentifier.TimingGroup> GROUP_MAP = null;
    private static final co.aikar.timings.TimingIdentifier.TimingGroup DEFAULT_GROUP = null;
    final java.lang.String group = null;
    final java.lang.String name = null;
    final co.aikar.timings.TimingHandler groupHandler = null;
    private final int hashCode = 0;
    public TimingIdentifier() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    static co.aikar.timings.TimingIdentifier.TimingGroup getGroup(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public int hashCode() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public static class TimingGroup {
        private static java.util.concurrent.atomic.AtomicInteger idPool = null;
        final int id = 0;
        final java.lang.String name = null;
        final java.util.List<co.aikar.timings.TimingHandler> handlers = null;
        public TimingGroup() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
        public int hashCode() { throw new UnsupportedOperationException("stub"); }
    }
}
