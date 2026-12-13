package net.minecraft.test;

/**
 * Class-file index fixture for the shadow-memory end-to-end test.
 *
 * <p>Deliberately covers every primitive slot the shadow layer supports (i8/i16/i32/i64,
 * f32/f64, boolean, char), three reference slots (instance x2 + static x1), one static slot, one
 * inherited slot (from {@link Base}) and one C-category method (not wired).</p>
 */
public class Probe extends Base {
    private byte probeByte;
    private short probeShort;
    private int probeInt;
    private long probeLong;
    private float probeFloat;
    private double probeDouble;
    private boolean probeBool;
    private char probeChar;
    private Object probeRef;
    private Object probeRef2;
    private static Object probeStaticRef;
    private static int probeStaticInt;

    public byte getProbeByte() {
        return probeByte;
    }

    public void setProbeByte(byte value) {
        probeByte = value;
    }

    public short getProbeShort() {
        return probeShort;
    }

    public void setProbeShort(short value) {
        probeShort = value;
    }

    public int getProbeInt() {
        return probeInt;
    }

    public void setProbeInt(int value) {
        probeInt = value;
    }

    public long getProbeLong() {
        return probeLong;
    }

    public void setProbeLong(long value) {
        probeLong = value;
    }

    public float getProbeFloat() {
        return probeFloat;
    }

    public void setProbeFloat(float value) {
        probeFloat = value;
    }

    public double getProbeDouble() {
        return probeDouble;
    }

    public void setProbeDouble(double value) {
        probeDouble = value;
    }

    public boolean getProbeBool() {
        return probeBool;
    }

    public void setProbeBool(boolean value) {
        probeBool = value;
    }

    public char getProbeChar() {
        return probeChar;
    }

    public void setProbeChar(char value) {
        probeChar = value;
    }

    public Object getProbeRef() {
        return probeRef;
    }

    public void setProbeRef(Object value) {
        probeRef = value;
    }

    public Object getProbeRef2() {
        return probeRef2;
    }

    public void setProbeRef2(Object value) {
        probeRef2 = value;
    }

    public static Object getProbeStaticRef() {
        return probeStaticRef;
    }

    public static void setProbeStaticRef(Object value) {
        probeStaticRef = value;
    }

    public static int getProbeStaticInt() {
        return probeStaticInt;
    }

    public static void setProbeStaticInt(int value) {
        probeStaticInt = value;
    }

    public void tick() {
        // C-category shadow method: stays an explicit "not wired" placeholder.
    }
}
