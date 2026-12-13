package co.aikar.timings;

class TimingHandler implements co.aikar.timings.Timing {
    private static java.util.concurrent.atomic.AtomicInteger idPool = null;
    private static java.util.Deque<co.aikar.timings.TimingHandler> TIMING_STACK = null;
    final int id = 0;
    final co.aikar.timings.TimingIdentifier identifier = null;
    private final boolean verbose = false;
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<co.aikar.timings.TimingData> children = null;
    final co.aikar.timings.TimingData record = null;
    private co.aikar.timings.TimingHandler startParent = null;
    private final co.aikar.timings.TimingHandler groupHandler = null;
    private long start = 0L;
    private int timingDepth = 0;
    private boolean added = false;
    private boolean timed = false;
    private boolean enabled = false;
    public TimingHandler() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    final void checkEnabled() { throw new UnsupportedOperationException("stub"); }
    void processTick(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.Timing startTimingIfSync() { throw new UnsupportedOperationException("stub"); }
    public void stopTimingIfSync() { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.Timing startTiming() { throw new UnsupportedOperationException("stub"); }
    public void stopTiming() { throw new UnsupportedOperationException("stub"); }
    private void popTimingStack() { throw new UnsupportedOperationException("stub"); }
    public final void abort() { throw new UnsupportedOperationException("stub"); }
    void addDiff(long p0, co.aikar.timings.TimingHandler p1) { throw new UnsupportedOperationException("stub"); }
    void reset(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.TimingHandler getTimingHandler() { throw new UnsupportedOperationException("stub"); }
    public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public int hashCode() { throw new UnsupportedOperationException("stub"); }
    public void close() { throw new UnsupportedOperationException("stub"); }
    public boolean isSpecial() { throw new UnsupportedOperationException("stub"); }
    boolean isTimed() { throw new UnsupportedOperationException("stub"); }
    public boolean isEnabled() { throw new UnsupportedOperationException("stub"); }
    co.aikar.timings.TimingData[] cloneChildren() { throw new UnsupportedOperationException("stub"); }
}
