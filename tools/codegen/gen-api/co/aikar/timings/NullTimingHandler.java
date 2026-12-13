package co.aikar.timings;

public final class NullTimingHandler implements co.aikar.timings.Timing {
    public static final co.aikar.timings.Timing NULL = null;
    public NullTimingHandler() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.Timing startTiming() { throw new UnsupportedOperationException("stub"); }
    public void stopTiming() { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.Timing startTimingIfSync() { throw new UnsupportedOperationException("stub"); }
    public void stopTimingIfSync() { throw new UnsupportedOperationException("stub"); }
    public void abort() { throw new UnsupportedOperationException("stub"); }
    public co.aikar.timings.TimingHandler getTimingHandler() { throw new UnsupportedOperationException("stub"); }
    public void close() { throw new UnsupportedOperationException("stub"); }
}
