import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import gen_nms.shadow.ShadowMemory;
import net.minecraft.test.Probe;

/**
 * End-to-end test for the shadow-memory brick: C++ memory <-> Java shadow object.
 *
 * <p>Usage: {@code java ShadowMemoryTest <shadowmem_test.dll> <shadow-layout.tsv>}</p>
 *
 * <p>The test class lives in the default package so the JNI helper symbols are the plain
 * {@code Java_ShadowMemoryTest_*} names.  The generated shadow classes and the generated
 * runtime ({@code gen_nms.shadow.*}) are produced by the generator from
 * {@code test/shadow/probe.tiny} plus the class-file index fixture.</p>
 */
public final class ShadowMemoryTest {

    private static int passed;
    private static int failed;

    private static final Map<String, int[]> SLOTS = new HashMap<String, int[]>();

    private ShadowMemoryTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ShadowMemoryTest <shadowmem-test-dll> <shadow-layout.tsv>");
            System.exit(2);
        }
        System.load(args[0]);
        loadLayout(args[1]);

        System.out.println("=== shadow memory end-to-end test ===");
        System.out.println("dll        = " + args[0]);
        System.out.println("layout     = " + args[1]);
        System.out.println("static-bytes = " + ShadowMemory.SHADOW_STATIC_BYTES);

        // The static region is lazily allocated; allocate it first so the pool baseline is clean.
        long staticBase = ShadowMemory.staticBaseAddress();
        long baseline = ShadowMemory.poolUsed();
        System.out.println("static-base = 0x" + Long.toHexString(staticBase));
        System.out.println("pool-baseline = " + baseline + " bytes");

        Probe probe = new Probe();
        long ptr = probe.shadowPtr();
        check("object-allocated", probe.shadowBound() && ptr != 0L, "ptr=0x" + Long.toHexString(ptr));
        check("pool-used-grew", ShadowMemory.poolUsed() > baseline,
                "used=" + ShadowMemory.poolUsed() + " allocs=" + ShadowMemory.poolAllocs());

        // ---- 1. fresh C++ memory is zero-initialised, visible through Java getters
        check("zero-init-i8", probe.getProbeByte() == 0, "got=" + probe.getProbeByte());
        check("zero-init-i16", probe.getProbeShort() == 0, "got=" + probe.getProbeShort());
        check("zero-init-i32", probe.getProbeInt() == 0, "got=" + probe.getProbeInt());
        check("zero-init-i64", probe.getProbeLong() == 0L, "got=" + probe.getProbeLong());
        check("zero-init-f32", probe.getProbeFloat() == 0.0F, "got=" + probe.getProbeFloat());
        check("zero-init-f64", probe.getProbeDouble() == 0.0D, "got=" + probe.getProbeDouble());
        check("zero-init-z", !probe.getProbeBool(), "got=" + probe.getProbeBool());
        check("zero-init-c", probe.getProbeChar() == 0, "got=" + (int) probe.getProbeChar());
        check("zero-init-static", Probe.getProbeStaticInt() == 0, "got=" + Probe.getProbeStaticInt());

        // ---- 2. C++ writes -> Java shadow getters read (every primitive slot)
        final int i8 = -0x7B;                       // -123
        final short i16 = (short) 0xBEEF;           // -16657
        final int i32 = 0x12345678;
        final long i64 = 0x1122334455667788L;
        final float f32 = 3.5F;
        final double f64 = 2.25D;
        final boolean z = true;
        final char c = (char) 0x03A9;               // GREEK CAPITAL OMEGA

        nWriteI8(ptr, slot("net.minecraft.test.Probe", "instance", "probeByte"), i8);
        nWriteI16(ptr, slot("net.minecraft.test.Probe", "instance", "probeShort"), i16);
        nWriteI32(ptr, slot("net.minecraft.test.Probe", "instance", "probeInt"), i32);
        nWriteI64(ptr, slot("net.minecraft.test.Probe", "instance", "probeLong"), i64);
        nWriteF32(ptr, slot("net.minecraft.test.Probe", "instance", "probeFloat"), f32);
        nWriteF64(ptr, slot("net.minecraft.test.Probe", "instance", "probeDouble"), f64);
        nWriteZ(ptr, slot("net.minecraft.test.Probe", "instance", "probeBool"), z ? 1 : 0);
        nWriteC(ptr, slot("net.minecraft.test.Probe", "instance", "probeChar"), c);

        check("cpp->java-i8", probe.getProbeByte() == i8, "cpp=" + i8 + " java=" + probe.getProbeByte());
        check("cpp->java-i16", probe.getProbeShort() == i16, "cpp=" + i16 + " java=" + probe.getProbeShort());
        check("cpp->java-i32", probe.getProbeInt() == i32,
                "cpp=0x" + Integer.toHexString(i32) + " java=0x" + Integer.toHexString(probe.getProbeInt()));
        check("cpp->java-i64", probe.getProbeLong() == i64,
                "cpp=0x" + Long.toHexString(i64) + " java=0x" + Long.toHexString(probe.getProbeLong()));
        check("cpp->java-f32", probe.getProbeFloat() == f32, "cpp=" + f32 + " java=" + probe.getProbeFloat());
        check("cpp->java-f64", probe.getProbeDouble() == f64, "cpp=" + f64 + " java=" + probe.getProbeDouble());
        check("cpp->java-z", probe.getProbeBool() == z, "cpp=" + z + " java=" + probe.getProbeBool());
        check("cpp->java-c", probe.getProbeChar() == c,
                "cpp=0x" + Integer.toHexString(c) + " java=0x" + Integer.toHexString(probe.getProbeChar()));

        // ---- 3. Java shadow setters -> C++ reads back (every primitive slot)
        final byte wi8 = (byte) -5;
        final short wi16 = (short) 0x1234;
        final int wi32 = 0x0BADF00D;
        final long wi64 = 0x0FEDCBA987654321L;
        final float wf32 = -1.5F;
        final double wf64 = 1.0D / 3.0D;
        final boolean wz = false;
        final char wc = (char) 0x4E2D;              // CJK 中

        probe.setProbeByte(wi8);
        probe.setProbeShort(wi16);
        probe.setProbeInt(wi32);
        probe.setProbeLong(wi64);
        probe.setProbeFloat(wf32);
        probe.setProbeDouble(wf64);
        probe.setProbeBool(wz);
        probe.setProbeChar(wc);

        check("java->cpp-i8", nReadI8(ptr, slot("net.minecraft.test.Probe", "instance", "probeByte")) == wi8,
                "java=" + wi8 + " cpp=" + nReadI8(ptr, slot("net.minecraft.test.Probe", "instance", "probeByte")));
        check("java->cpp-i16", nReadI16(ptr, slot("net.minecraft.test.Probe", "instance", "probeShort")) == wi16,
                "java=" + wi16 + " cpp=" + nReadI16(ptr, slot("net.minecraft.test.Probe", "instance", "probeShort")));
        check("java->cpp-i32", nReadI32(ptr, slot("net.minecraft.test.Probe", "instance", "probeInt")) == wi32,
                "java=0x" + Integer.toHexString(wi32) + " cpp=0x"
                        + Integer.toHexString(nReadI32(ptr, slot("net.minecraft.test.Probe", "instance", "probeInt"))));
        check("java->cpp-i64", nReadI64(ptr, slot("net.minecraft.test.Probe", "instance", "probeLong")) == wi64,
                "java=0x" + Long.toHexString(wi64) + " cpp=0x"
                        + Long.toHexString(nReadI64(ptr, slot("net.minecraft.test.Probe", "instance", "probeLong"))));
        check("java->cpp-f32", nReadF32(ptr, slot("net.minecraft.test.Probe", "instance", "probeFloat")) == wf32,
                "java=" + wf32 + " cpp=" + nReadF32(ptr, slot("net.minecraft.test.Probe", "instance", "probeFloat")));
        check("java->cpp-f64", nReadF64(ptr, slot("net.minecraft.test.Probe", "instance", "probeDouble")) == wf64,
                "java=" + wf64 + " cpp=" + nReadF64(ptr, slot("net.minecraft.test.Probe", "instance", "probeDouble")));
        check("java->cpp-z", nReadZ(ptr, slot("net.minecraft.test.Probe", "instance", "probeBool")) == 0,
                "java=" + wz + " cpp=" + nReadZ(ptr, slot("net.minecraft.test.Probe", "instance", "probeBool")));
        check("java->cpp-c", nReadC(ptr, slot("net.minecraft.test.Probe", "instance", "probeChar")) == wc,
                "java=0x" + Integer.toHexString(wc) + " cpp=0x"
                        + Integer.toHexString(nReadC(ptr, slot("net.minecraft.test.Probe", "instance", "probeChar"))));

        // ---- 4. inherited slot from the generated superclass (object layout union)
        probe.setBaseInt(0x0BADC0DE);
        check("inherited-slot", nReadI32(ptr, slot("net.minecraft.test.Base", "instance", "baseInt")) == 0x0BADC0DE,
                "cpp=0x" + Integer.toHexString(nReadI32(ptr, slot("net.minecraft.test.Base", "instance", "baseInt"))));

        // ---- 5. global static slot: C++ writes to the static region, Java static getter reads
        int staticOff = slot("net.minecraft.test.Probe", "static", "probeStaticInt");
        nWriteI32(staticBase, staticOff, 0x0BADF00D);
        check("cpp->java-static", Probe.getProbeStaticInt() == 0x0BADF00D,
                "cpp=0x0BADF00D java=0x" + Integer.toHexString(Probe.getProbeStaticInt()));
        Probe.setProbeStaticInt(0x5EEDBEEF);
        check("java->cpp-static", nReadI32(staticBase, staticOff) == 0x5EEDBEEF,
                "java=0x5EEDBEEF cpp=0x" + Integer.toHexString(nReadI32(staticBase, staticOff)));

        // ---- 6. reference slots: Java-side handle table (strong refs, GC visible, 0 JNI)
        final int refSlot = slot("net.minecraft.test.Probe", "instance", "probeRef");
        final int refSlot2 = slot("net.minecraft.test.Probe", "instance", "probeRef2");
        final int staticRefSlot = slot("net.minecraft.test.Probe", "static", "probeStaticRef");
        final String payload = new String("probe-ref-payload");
        probe.setProbeRef(payload);
        check("ref-roundtrip", probe.getProbeRef() == payload,
                "identity=" + (probe.getProbeRef() == payload));
        int handle = ShadowMemory.readRefHandle(probe, refSlot);
        check("ref-handle-nonzero", handle != 0, "handle=0x" + Integer.toHexString(handle));
        check("ref-slot-holds-int-handle", nReadI32(ptr, refSlot) == handle,
                "cpp-int=0x" + Integer.toHexString(nReadI32(ptr, refSlot))
                        + " handle=0x" + Integer.toHexString(handle));

        // null == handle 0, and the raw C++ slot is cleared (no stale handle)
        probe.setProbeRef(null);
        check("ref-null-roundtrip", probe.getProbeRef() == null,
                "got=" + probe.getProbeRef());
        check("ref-null-handle-zero", ShadowMemory.readRefHandle(probe, refSlot) == 0
                && nReadI32(ptr, refSlot) == 0, "raw=0x" + Integer.toHexString(nReadI32(ptr, refSlot)));

        // two reference slots of the same object are independent
        final String payload2 = new String("probe-ref-payload-2");
        probe.setProbeRef(payload);
        probe.setProbeRef2(payload2);
        check("ref-two-slots", probe.getProbeRef() == payload && probe.getProbeRef2() == payload2
                && probe.getProbeRef() != payload2,
                "ref=" + probe.getProbeRef() + " ref2=" + probe.getProbeRef2());

        // GC visibility: the object is strongly reachable through the handle table while the
        // C++ slot points at it.  This is exactly what a raw pointer in C++ memory would break.
        System.gc();
        Thread.sleep(20L);
        check("ref-gc-visible", probe.getProbeRef() == payload && probe.getProbeRef2() == payload2,
                "ref=" + probe.getProbeRef() + " ref2=" + probe.getProbeRef2());

        // explicit release -> the handle is dead; reading the slot throws (never returns null)
        int releasedHandle = ShadowMemory.writeRef(probe, refSlot2, payload2);
        check("ref-write-returns-handle", releasedHandle != 0,
                "handle=0x" + Integer.toHexString(releasedHandle));
        ShadowMemory.refRelease(releasedHandle);
        try {
            Object value = probe.getProbeRef2();
            check("ref-released-read-throws", false, "returned " + value);
        } catch (IllegalStateException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("ref-released-read-throws",
                    message.contains("released") && message.contains("never returned as null"),
                    message);
        }
        try {
            ShadowMemory.refRelease(releasedHandle);
            check("ref-double-release-throws", false, "no exception");
        } catch (IllegalStateException e) {
            check("ref-double-release-throws", (e.getMessage() == null ? "" : e.getMessage())
                    .contains("released"), e.getMessage());
        }
        try {
            ShadowMemory.refRelease(0);
            check("ref-release-zero-throws", false, "no exception");
        } catch (IllegalArgumentException e) {
            check("ref-release-zero-throws", (e.getMessage() == null ? "" : e.getMessage())
                    .contains("null handle"), e.getMessage());
        }

        // static reference slot (process-wide static shadow region, same handle table)
        Probe.setProbeStaticRef(payload);
        check("ref-static-roundtrip", Probe.getProbeStaticRef() == payload,
                "identity=" + (Probe.getProbeStaticRef() == payload));
        int staticHandle = ShadowMemory.readRefHandle(staticRefSlot);
        check("ref-static-handle-nonzero", staticHandle != 0,
                "handle=0x" + Integer.toHexString(staticHandle));
        ShadowMemory.refRelease(staticHandle);
        try {
            Object value = Probe.getProbeStaticRef();
            check("ref-static-released-throws", false, "returned " + value);
        } catch (IllegalStateException e) {
            check("ref-static-released-throws", (e.getMessage() == null ? "" : e.getMessage())
                    .contains("released"), e.getMessage());
        }

        // 0-JNI proof for the reference read path: the handle table is pure Java + Unsafe.
        probe.setProbeRef(payload);
        long refJniBefore = ShadowMemory.jniCalls();
        Object refSink = null;
        for (int i = 0; i < 1_000_000; i++) {
            refSink = probe.getProbeRef();
        }
        long refJniAfter = ShadowMemory.jniCalls();
        check("ref-0-jni-read-loop", refJniAfter - refJniBefore == 0L && refSink == payload,
                "jni-delta=" + (refJniAfter - refJniBefore) + " reads=1000000");

        // ---- 6b. the GC cleaner releases the handles of a collected shadow object
        int liveBeforeCleaner = ShadowMemory.refLiveCount();
        makeGarbageProbe(payload);
        int liveAfterCreate = ShadowMemory.refLiveCount();
        boolean cleanerReleased = false;
        for (int i = 0; i < 200 && !cleanerReleased; i++) {
            System.gc();
            Thread.sleep(10L);
            cleanerReleased = ShadowMemory.refLiveCount() < liveAfterCreate;
        }
        check("ref-cleaner-releases-on-collect",
                liveAfterCreate == liveBeforeCleaner + 1 && cleanerReleased,
                "live " + liveBeforeCleaner + " -> " + liveAfterCreate + " -> "
                        + ShadowMemory.refLiveCount() + " (status="
                        + ShadowMemory.refTableStatus() + ")");

        // ---- 7. C-category methods stay explicit "not wired"
        try {
            probe.tick();
            check("c-method-throws", false, "no exception");
        } catch (UnsupportedOperationException e) {
            check("c-method-throws", true, e.getMessage());
        }

        // ---- 8/9. Verify and time the primitive getter on varying native addresses.
        checkRotatingReads();

        // ---- 10. free path returns the block to the C++ pool (no leak) and releases the ref
        //          handles held by the object's reference slots
        long usedBefore = ShadowMemory.poolUsed();
        long freesBefore = ShadowMemory.poolFrees();
        int refLiveBeforeFree = ShadowMemory.refLiveCount();
        probe.shadowRelease();
        check("free-releases-ref-handles", ShadowMemory.refLiveCount() == refLiveBeforeFree - 1,
                "live=" + refLiveBeforeFree + " -> " + ShadowMemory.refLiveCount()
                        + " (probe held one ref slot)");
        check("free-path",
                !probe.shadowBound() && ShadowMemory.poolFrees() == freesBefore + 1
                        && ShadowMemory.poolUsed() < usedBefore,
                "used=" + usedBefore + " -> " + ShadowMemory.poolUsed()
                        + " frees=" + ShadowMemory.poolFrees());
        check("free-returns-to-baseline", ShadowMemory.poolUsed() == baseline,
                "baseline=" + baseline + " now=" + ShadowMemory.poolUsed());

        // ---- 11. large allocation (tracked calloc path, > 256-byte pool block)
        long big = ShadowMemory.allocate(1024);
        check("large-alloc", big != 0L, "ptr=0x" + Long.toHexString(big));
        long usedBig = ShadowMemory.poolUsed();
        nWriteI64(big, 0, 0x1122334455667788L);
        check("large-alloc-rw", nReadI64(big, 0) == 0x1122334455667788L,
                "read=0x" + Long.toHexString(nReadI64(big, 0)));
        ShadowMemory.release(big);
        check("large-free", ShadowMemory.poolUsed() + 1024L == usedBig,
                "used=" + ShadowMemory.poolUsed() + " (was " + usedBig + ")");
        check("allocate-zero", ShadowMemory.allocate(0) == 0L, "0 bytes -> null pointer");

        System.out.println("pool: allocs=" + ShadowMemory.poolAllocs() + " frees=" + ShadowMemory.poolFrees()
                + " used=" + ShadowMemory.poolUsed() + " peak=" + ShadowMemory.poolPeak());
        System.out.println("jni calls total=" + ShadowMemory.jniCalls());
        System.out.println("RESULT: " + (failed == 0 ? "PASS" : "FAIL")
                + " (" + passed + "/" + (passed + failed) + ")");
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static int readLoop(Probe[] probes, int reads) {
        int sum = 0;
        for (int i = 0; i < reads; i++) {
            sum += probes[i & (probes.length - 1)].getProbeInt();
        }
        return sum;
    }

    private static void checkRotatingReads() {
        final int reads = 1_000_000;
        final int rounds = 5;
        Probe[] probes = new Probe[64]; // power of two; exactly divides reads
        try {
            int cycleSum = 0;
            for (int i = 0; i < probes.length; i++) {
                Probe sample = new Probe();
                probes[i] = sample;
                int value = (i * 7919) ^ 0x5a5a1234;
                sample.setProbeInt(value);
                cycleSum += value;
            }
            // int overflow is intentional: the expected sum uses the same mod-2^32 arithmetic.
            int expected = cycleSum * (reads / probes.length);
            for (int warmup = 0; warmup < 3; warmup++) {
                if (readLoop(probes, reads) != expected) {
                    throw new AssertionError("rotating read warmup checksum mismatch");
                }
            }
            long before = ShadowMemory.jniCalls();
            long best = Long.MAX_VALUE;
            long total = 0L;
            boolean checksumsMatch = true;
            for (int round = 0; round < rounds; round++) {
                long start = System.nanoTime();
                int observed = readLoop(probes, reads);
                long elapsed = System.nanoTime() - start;
                checksumsMatch &= observed == expected;
                best = Math.min(best, elapsed);
                total += elapsed;
            }
            long jniDelta = ShadowMemory.jniCalls() - before;
            check("0-jni-read-loop", jniDelta == 0L && checksumsMatch,
                    "jni-delta=" + jniDelta + " objects=" + probes.length
                            + " reads=" + (rounds * reads) + " checksum-ok=" + checksumsMatch);
            double bestNs = best / (double) reads;
            double avgNs = total / (double) (rounds * reads);
            String timing = String.format(Locale.ROOT, "best=%.2f ns/op avg=%.2f ns/op", bestNs, avgNs);
            System.out.println("perf: " + timing + " (" + probes.length + " rotating objects, "
                    + reads + " reads/round, checksum=" + Integer.toUnsignedString(expected) + ")");
            check("perf<=5ns", bestNs <= 5.0D, timing);
        } finally {
            for (Probe sample : probes) {
                if (sample != null) sample.shadowRelease();
            }
        }
    }

    /**
     * Allocates a shadow object, stores a reference in one of its ref slots and drops the Java
     * reference: only the GC cleaner can free the C++ block and release the handle afterwards.
     */
    private static void makeGarbageProbe(Object payload) {
        Probe garbage = new Probe();
        garbage.setProbeRef(payload);
    }

    // ------------------------------------------------------------------ layout lookup

    private static void loadLayout(String file) throws Exception {
        List<String> lines = Files.readAllLines(Paths.get(file), StandardCharsets.UTF_8);
        for (String line : lines) {
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length < 7) {
                continue;
            }
            int offset = Integer.parseInt(f[4]);
            int width = Integer.parseInt(f[5]);
            for (String member : f[6].split(",")) {
                if (member.isEmpty()) {
                    continue;
                }
                SLOTS.put(f[1] + "|" + f[2] + "|" + member, new int[] { offset, width });
            }
        }
    }

    private static int slot(String className, String storage, String member) {
        int[] s = SLOTS.get(className + "|" + storage + "|" + member);
        if (s == null) {
            throw new IllegalStateException("no shadow slot for " + className + "/" + storage + "/" + member);
        }
        return s[0];
    }

    // ------------------------------------------------------------------ assertions

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name + "  " + detail);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  " + detail);
        }
    }

    // ------------------------------------------------------------------ JNI helpers (test layer)

    private static native void nWriteI8(long ptr, int off, int value);

    private static native void nWriteI16(long ptr, int off, int value);

    private static native void nWriteI32(long ptr, int off, int value);

    private static native void nWriteI64(long ptr, int off, long value);

    private static native void nWriteF32(long ptr, int off, float value);

    private static native void nWriteF64(long ptr, int off, double value);

    private static native void nWriteZ(long ptr, int off, int value);

    private static native void nWriteC(long ptr, int off, int value);

    private static native int nReadI8(long ptr, int off);

    private static native int nReadI16(long ptr, int off);

    private static native int nReadI32(long ptr, int off);

    private static native long nReadI64(long ptr, int off);

    private static native float nReadF32(long ptr, int off);

    private static native double nReadF64(long ptr, int off);

    private static native int nReadZ(long ptr, int off);

    private static native int nReadC(long ptr, int off);
}
