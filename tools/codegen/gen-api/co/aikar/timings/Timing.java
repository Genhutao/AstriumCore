package co.aikar.timings;

public interface Timing extends java.lang.AutoCloseable {
    co.aikar.timings.Timing startTiming();
    void stopTiming();
    co.aikar.timings.Timing startTimingIfSync();
    void stopTimingIfSync();
    void abort();
    co.aikar.timings.TimingHandler getTimingHandler();
    void close();
}
