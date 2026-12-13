import gen_nms.shadow.ShadowBase;
import gen_nms.shadow.ShadowDispatch;
import gen_nms.shadow.ShadowMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Direction.Axis;
import net.minecraft.core.Direction.AxisDirection;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.SystemReport;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * End-to-end driver for the C-category shadow method dispatch table (M-A, dispatch ABI v2).
 *
 * <p>The host harness (HostShadowDispatch.cpp) owns the real C++ data:</p>
 * <ul>
 *   <li>it creates the production bridge and calls {@code mc_bridge_begin_tick(tick)} — so
 *       {@code Level.getGameTime()} must return that exact tick;</li>
 *   <li>it spawns real entities in the C++ entity pool — so {@code Entity.getX/getY/getZ()},
 *       {@code getId()}, {@code position()} and the distance methods must return those exact
 *       values once the shadow object is bound to the entity-pool slot;</li>
 *   <li>it binds the production {@code mc_worldtime} state machine — so {@code
 *       Level.getDayTime()} must return that exact day_time;</li>
 *   <li>it loads the C++ chunk store read-only from the frozen fixture — so {@code
 *       LevelAccessor.hasChunk(cx,cz)} must report exactly the store's loaded chunks.</li>
 * </ul>
 *
 * <p>Every assertion prints PASS/FAIL; the exit code is the number of failures.  Nothing here
 * accepts a fabricated value: unimplemented methods MUST throw and the message must name what
 * is missing, and branches that need a Java-side static singleton MUST fail loudly.</p>
 */
public final class DispatchDriver {

    private static int passed;
    private static int failed;

    private DispatchDriver() {
    }

    // Registered by the test executable in both binding modes, not by the product bridge.
    private static native boolean nShadowObjectLive(long pointer);

    private static void checkRelease(String label, ShadowBase object) {
        long pointer = object.shadowPtr();
        boolean wasLive = nShadowObjectLive(pointer);
        object.shadowRelease();
        boolean stillLive = nShadowObjectLive(pointer);
        check(label, wasLive && !object.shadowBound() && !stillLive,
                "native-live=" + wasLive + " -> " + stillLive);
    }

    private static void check(String label, boolean condition, String detail) {
        if (condition) {
            passed++;
            System.out.println("PASS " + label + (detail.isEmpty() ? "" : " [" + detail + "]"));
        } else {
            failed++;
            System.out.println("FAIL " + label + (detail.isEmpty() ? "" : " [" + detail + "]"));
        }
    }

    private static void checkThrows(String label, Class<? extends Throwable> expected,
            String messageMustContain, Runnable action) {
        try {
            action.run();
            check(label, false, "no exception thrown");
        } catch (Throwable t) {
            if (!expected.isInstance(t)) {
                check(label, false, "threw " + t.getClass().getName() + ": " + t.getMessage());
                return;
            }
            String message = t.getMessage() == null ? "" : t.getMessage();
            boolean ok = message.contains(messageMustContain);
            check(label, ok, t.getClass().getSimpleName() + ": " + message);
        }
    }

    /** Vec3i/BlockPos component check (getX/getY/getZ are the 0-JNI field-slot path). */
    private static void checkInt3(String label, Vec3i value, int x, int y, int z) {
        boolean ok = value != null && value.getX() == x && value.getY() == y && value.getZ() == z;
        check(label, ok, value == null ? "null"
                : "(x,y,z)=(" + value.getX() + ", " + value.getY() + ", " + value.getZ()
                        + ") expected=(" + x + ", " + y + ", " + z + ")");
    }

    /** Vec3 double-component check through the curated x()/y()/z() handlers. */
    private static void checkVec3(String label, Vec3 value, double x, double y, double z) {
        boolean ok = value != null && value.x() == x && value.y() == y && value.z() == z;
        check(label, ok, value == null ? "null"
                : "(x,y,z)=(" + value.x() + ", " + value.y() + ", " + value.z() + ") expected=("
                        + x + ", " + y + ", " + z + ")");
    }

    private static void checkInt(String label, int actual, int expected) {
        check(label, actual == expected, "got=" + actual + " expected=" + expected);
    }

    private static void checkLong(String label, long actual, long expected) {
        check(label, actual == expected, "got=" + actual + " expected=" + expected);
    }

    private static void checkDouble(String label, double actual, double expected) {
        check(label, actual == expected, "got=" + actual + " expected=" + expected);
    }

    public static int run(long expectedTick, int entitySlot, double entityX, double entityY,
            double entityZ, long expectedDayTime, int expectedEntityId, int loadedChunkX,
            int loadedChunkZ, int emptyChunkX, int emptyChunkZ, int otherSlot, int blockX,
            int blockY, int blockZ, int expectedStateId, int expectedBlockIndex,
            int expectedDefaultStateId) {
        passed = 0;
        failed = 0;
        System.out.println("=== shadow C dispatch e2e (expectedTick=" + expectedTick
                + " entitySlot=" + entitySlot + " xyz=(" + entityX + ", " + entityY + ", "
                + entityZ + ") dayTime=" + expectedDayTime + " entityId=" + expectedEntityId
                + " loadedChunk=(" + loadedChunkX + "," + loadedChunkZ + ")"
                + " otherSlot=" + otherSlot + ") ===");

        // ---- 0. native table identity: Java tree and C++ table must come from one generation
        check("dispatch-native-ready", ShadowDispatch.NATIVE_STATUS.startsWith("bound"),
                ShadowDispatch.NATIVE_STATUS);
        check("dispatch-fingerprint-match",
                ShadowDispatch.NATIVE_FINGERPRINT == ShadowDispatch.TABLE_FINGERPRINT,
                "java=0x" + Long.toHexString(ShadowDispatch.TABLE_FINGERPRINT)
                        + " native=0x" + Long.toHexString(ShadowDispatch.NATIVE_FINGERPRINT));
        check("dispatch-table-size", ShadowDispatch.tableSize() > 100,
                "entries=" + ShadowDispatch.tableSize());
        check("dispatch-implemented-count", ShadowDispatch.implementedCount() >= 400,
                "implemented=" + ShadowDispatch.implementedCount() + " (target >= 400)");
        check("dispatch-implemented-count-split",
                ShadowDispatch.implementedCount()
                        == ShadowDispatch.cppHandlerCount() + ShadowDispatch.javaNativeCount(),
                "cpp=" + ShadowDispatch.cppHandlerCount() + " java_native="
                        + ShadowDispatch.javaNativeCount() + " implemented="
                        + ShadowDispatch.implementedCount());

        // ---- 1. Level.getGameTime(): host tick, instance method declared on an interface
        Level level = new Level();
        long tick = level.getGameTime();
        check("getGameTime-equals-host-tick", tick == expectedTick,
                "host=" + expectedTick + " shadow=" + tick);

        // ---- 2. Entity.getX/Y/Z(): real entity-pool coordinates, explicit binding required
        Entity entity = new Entity();
        try {
            double unbound = entity.getX();
            check("getX-unbound-throws", false, "returned " + unbound);
        } catch (IllegalStateException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("getX-unbound-throws",
                    message.contains("not bound") && message.contains("missing:"), message);
        }
        ShadowDispatch.bindEntity(entity.shadowPtr(), entitySlot);
        check("getX", entity.getX() == entityX, "cpp=" + entityX + " shadow=" + entity.getX());
        check("getY", entity.getY() == entityY, "cpp=" + entityY + " shadow=" + entity.getY());
        check("getZ", entity.getZ() == entityZ, "cpp=" + entityZ + " shadow=" + entity.getZ());
        ShadowDispatch.unbindEntity(entity.shadowPtr());
        try {
            double afterUnbind = entity.getX();
            check("getX-after-unbind-throws", false, "returned " + afterUnbind);
        } catch (IllegalStateException e) {
            check("getX-after-unbind-throws", (e.getMessage() == null ? "" : e.getMessage())
                    .contains("not bound"), e.getMessage());
        }
        entity.shadowRelease();

        // ---- 3. invalid pool slot is rejected with the exact range
        Entity other = new Entity();
        checkThrows("bindEntity-invalid-slot", IllegalArgumentException.class, "out of range",
                () -> ShadowDispatch.bindEntity(other.shadowPtr(), 100000));
        other.shadowRelease();

        // ---- 4. unimplemented C method -> UnsupportedOperationException, no fake value
        Entity probe = new Entity();
        try {
            boolean value = probe.touchingUnloadedChunk();
            check("unimplemented-throws", false, "returned " + value);
        } catch (UnsupportedOperationException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("unimplemented-throws",
                    message.contains("touchingUnloadedChunk")
                            && message.contains("not implemented in C++")
                            && message.contains("missing:") && message.contains("methodId=0x"),
                    message);
        }
        probe.shadowRelease();

        // ---- 5. reference ABI validation on the state-carrier entry (null BlockPos refused)
        Level refProbe = new Level();
        checkThrows("getBlockState-null-refused", IllegalArgumentException.class,
                "null reference argument", () -> refProbe.getBlockState(null));
        refProbe.shadowRelease();

        // ---- 5b. reference ABI: reference argument + reference return (shadow objects only) ---
        Vec3i delta = new Vec3i();
        Vec3i same = delta.setX(10);
        check("refreturn-setX-receiver", same == delta, "same-as-receiver=" + (same == delta));
        check("refreturn-setX-slot", delta.getX() == 10, "x=" + delta.getX());
        delta.setY(-4);
        delta.setZ(7);
        check("refreturn-setY-slot", delta.getY() == -4, "y=" + delta.getY());
        check("refreturn-setZ-slot", delta.getZ() == 7, "z=" + delta.getZ());

        BlockPos origin = new BlockPos();
        origin.setX(100);
        origin.setY(64);
        origin.setZ(-20);
        BlockPos moved = origin.offset(delta);
        check("refarg-offset-new-object", moved != origin && moved != null, "moved=" + moved);
        check("refarg-offset-x", moved.getX() == 110, "got=" + moved.getX() + " expect=110");
        check("refarg-offset-y", moved.getY() == 60, "got=" + moved.getY() + " expect=60");
        check("refarg-offset-z", moved.getZ() == -13, "got=" + moved.getZ() + " expect=-13");
        check("refarg-offset-source-unchanged",
                origin.getX() == 100 && origin.getY() == 64 && origin.getZ() == -20,
                "origin=(" + origin.getX() + ", " + origin.getY() + ", " + origin.getZ() + ")");

        checkRelease("refreturn-free-path", moved);
        try {
            int afterRelease = moved.getX();
            check("refreturn-after-release-throws", false, "returned " + afterRelease);
        } catch (IllegalStateException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("refreturn-after-release-throws", message.contains("not bound"), message);
        }

        // 5c. reference argument validation: null / unbound / foreign objects are refused with the
        // exact missing piece instead of being dereferenced.
        try {
            origin.offset(null);
            check("refarg-null-throws", false, "no exception");
        } catch (IllegalArgumentException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("refarg-null-throws",
                    message.contains("null reference argument") && message.contains("missing:"),
                    message);
        }
        Vec3i unbound = new Vec3i();
        unbound.shadowRelease();
        try {
            origin.offset(unbound);
            check("refarg-unbound-throws", false, "no exception");
        } catch (IllegalStateException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("refarg-unbound-throws", message.contains("unbound shadow object"), message);
        }
        try {
            ShadowDispatch.refArg("a string", "test-key");
            check("refarg-foreign-throws", false, "no exception");
        } catch (IllegalArgumentException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("refarg-foreign-throws",
                    message.contains("not a shadow object") && message.contains("missing:"),
                    message);
        }

        // 5d. reference return derived from C++-authoritative data: Entity.blockPosition().
        Entity posEntity = new Entity();
        ShadowDispatch.bindEntity(posEntity.shadowPtr(), entitySlot);
        BlockPos entityPos = posEntity.blockPosition();
        int expectX = (int) Math.floor(entityX);
        int expectY = (int) Math.floor(entityY);
        int expectZ = (int) Math.floor(entityZ);
        check("refreturn-blockPosition",
                entityPos != null && entityPos.getX() == expectX && entityPos.getY() == expectY
                        && entityPos.getZ() == expectZ,
                "shadow=(" + (entityPos == null ? "null" : entityPos.getX() + ", "
                        + entityPos.getY() + ", " + entityPos.getZ())
                        + ") cpp=(" + expectX + ", " + expectY + ", " + expectZ + ")");
        entityPos.shadowRelease();
        ShadowDispatch.unbindEntity(posEntity.shadowPtr());
        posEntity.shadowRelease();

        // ---- 5e. reference slots (A category): Java-side handle table, 0 JNI ------------------
        Entity slotOwner = new Entity();
        BlockPos stored = new BlockPos();
        stored.setX(1);
        stored.setY(2);
        stored.setZ(3);
        slotOwner.setBlockPosition(stored);
        check("refslot-roundtrip", slotOwner.getBlockPosition() == stored,
                "identity=" + (slotOwner.getBlockPosition() == stored));
        int[] refSlots = ShadowMemory.refSlotsOf(slotOwner);
        int handle = 0;
        int occupiedSlot = -1;
        for (int slot : refSlots) {
            int candidate = ShadowMemory.readRefHandle(slotOwner, slot);
            if (candidate != 0) {
                handle = candidate;
                occupiedSlot = slot;
                break;
            }
        }
        check("refslot-handle-nonzero", handle != 0 && refSlots.length > 0,
                "handle=0x" + Integer.toHexString(handle) + " slots=" + refSlots.length);
        long jniBefore = ShadowMemory.jniCalls();
        Object sinkRef = null;
        for (int i = 0; i < 100_000; i++) {
            sinkRef = slotOwner.getBlockPosition();
        }
        long jniAfter = ShadowMemory.jniCalls();
        check("refslot-0-jni-read-loop", jniAfter - jniBefore == 0L && sinkRef == stored,
                "jni-delta=" + (jniAfter - jniBefore) + " reads=100000");
        ShadowMemory.refRelease(handle);
        try {
            Object value = slotOwner.getBlockPosition();
            check("refslot-released-throws", false, "returned " + value);
        } catch (IllegalStateException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("refslot-released-throws",
                    message.contains("released") && message.contains("never returned as null"),
                    message);
        }
        slotOwner.setBlockPosition(stored);
        int ownedHandle = occupiedSlot < 0 ? 0 : ShadowMemory.readRefHandle(slotOwner, occupiedSlot);
        slotOwner.shadowRelease();
        // The handle for this slot must be stale, regardless of any unrelated Cleaner work.
        if (ownedHandle == 0) {
            check("refslot-released-on-free", false, "slot was missing its live handle");
        } else {
            checkThrows("refslot-released-on-free", IllegalStateException.class, "released",
                    () -> ShadowMemory.refRelease(ownedHandle));
        }

        // =====================================================================================
        //  shadow-expand: Vec3i integer vector (21 curated methods)
        // =====================================================================================
        Vec3i v = new Vec3i();
        v.setX(10);
        v.setY(20);
        v.setZ(30);
        checkInt3("vec3i.source", v, 10, 20, 30);
        checkInt3("vec3i.above", v.above(), 10, 21, 30);
        checkInt3("vec3i.above-n", v.above(2), 10, 22, 30);
        check("vec3i.above-n0-identity", v.above(0) == v, "identity=" + (v.above(0) == v));
        checkInt3("vec3i.below", v.below(), 10, 19, 30);
        checkInt3("vec3i.below-n", v.below(4), 10, 16, 30);
        checkInt3("vec3i.east", v.east(), 11, 20, 30);
        checkInt3("vec3i.east-n", v.east(3), 13, 20, 30);
        checkInt3("vec3i.north", v.north(), 10, 20, 29);
        checkInt3("vec3i.north-n", v.north(2), 10, 20, 28);
        checkInt3("vec3i.south", v.south(), 10, 20, 31);
        checkInt3("vec3i.south-n", v.south(2), 10, 20, 32);
        checkInt3("vec3i.west", v.west(), 9, 20, 30);
        checkInt3("vec3i.west-n", v.west(3), 7, 20, 30);
        Vec3i zero = new Vec3i();
        check("vec3i.offset-zero-identity", v.offset(zero) == v, "identity=" + (v.offset(zero) == v));
        Vec3i o = new Vec3i();
        o.setX(2);
        o.setY(3);
        o.setZ(5);
        checkInt3("vec3i.offset-arg", v.offset(o), 12, 23, 35);
        checkInt3("vec3i.subtract-arg", v.subtract(o), 8, 17, 25);
        checkInt3("vec3i.multiply", v.multiply(2), 20, 40, 60);
        check("vec3i.multiply-one-identity", v.multiply(1) == v,
                "identity=" + (v.multiply(1) == v));
        checkThrows("vec3i.multiply-zero-refused", IllegalStateException.class, "ZERO",
                () -> v.multiply(0));
        checkInt3("vec3i.cross", v.cross(o), 10, 10, -10);
        checkDouble("vec3i.distSqr", v.distSqr(o), 978.0);
        checkInt("vec3i.distManhattan", v.distManhattan(o), 50);
        checkInt("vec3i.distChessboard", v.distChessboard(o), 25);
        check("vec3i.closerThan-false", !v.closerThan(o, 30.0), "distSqr=978 d=30");
        check("vec3i.closerThan-true", v.closerThan(o, 32.0), "distSqr=978 d=32");
        checkInt("vec3i.compareTo-y", v.compareTo(o), 17);
        Vec3i sameZ = new Vec3i();
        sameZ.setX(2);
        sameZ.setY(20);
        sameZ.setZ(5);
        checkInt("vec3i.compareTo-z", v.compareTo(sameZ), 25);
        Vec3i sameYZ = new Vec3i();
        sameYZ.setX(2);
        sameYZ.setY(20);
        sameYZ.setZ(30);
        checkInt("vec3i.compareTo-x", v.compareTo(sameYZ), 8);

        // =====================================================================================
        //  shadow-expand: BlockPos (22 curated methods)
        // =====================================================================================
        BlockPos p = new BlockPos();
        p.setX(100);
        p.setY(64);
        p.setZ(-20);
        checkInt3("blockpos.above", p.above(), 100, 65, -20);
        checkInt3("blockpos.above-n", p.above(3), 100, 67, -20);
        checkInt3("blockpos.below", p.below(), 100, 63, -20);
        checkInt3("blockpos.below-n", p.below(2), 100, 62, -20);
        checkInt3("blockpos.east", p.east(), 101, 64, -20);
        checkInt3("blockpos.east-n", p.east(3), 103, 64, -20);
        checkInt3("blockpos.north", p.north(), 100, 64, -21);
        checkInt3("blockpos.north-n", p.north(2), 100, 64, -22);
        checkInt3("blockpos.south", p.south(), 100, 64, -19);
        checkInt3("blockpos.south-n", p.south(2), 100, 64, -18);
        checkInt3("blockpos.west", p.west(), 99, 64, -20);
        checkInt3("blockpos.west-n", p.west(3), 97, 64, -20);
        checkThrows("blockpos.above-n0-refused", IllegalStateException.class,
                "receiver-class identity", () -> p.above(0));
        checkInt3("blockpos.subtract", p.subtract(o), 98, 61, -25);
        checkInt3("blockpos.multiply", p.multiply(2), 200, 128, -40);
        check("blockpos.multiply-one-identity", p.multiply(1) == p,
                "identity=" + (p.multiply(1) == p));
        checkThrows("blockpos.multiply-zero-refused", IllegalStateException.class, "ZERO",
                () -> p.multiply(0));
        checkInt3("blockpos.cross", p.cross(o), 380, -540, 172);
        check("blockpos.immutable-identity", p.immutable() == p, "identity=" + (p.immutable() == p));
        long packed = p.asLong();
        long expectedPacked = ((100L & 0x3FFFFFFL) << 38) | (64L & 0xFFFL)
                | ((-20L & 0x3FFFFFFL) << 12);
        checkLong("blockpos.asLong", packed, expectedPacked);
        checkInt3("blockpos.of-roundtrip", BlockPos.of(packed), 100, 64, -20);
        checkInt3("blockpos.atY", p.atY(70), 100, 70, -20);
        BlockPos q = new BlockPos();
        q.setX(200);
        q.setY(10);
        q.setZ(-40);
        checkInt3("blockpos.min", BlockPos.min(p, q), 100, 10, -40);
        checkInt3("blockpos.max", BlockPos.max(p, q), 200, 64, -20);
        BlockPos.MutableBlockPos mutable = p.mutable();
        checkInt3("blockpos.mutable", mutable, 100, 64, -20);
        check("blockpos.mutable-not-same", mutable != p, "distinct-object=" + (mutable != p));

        // =====================================================================================
        //  shadow-expand: BlockPos.MutableBlockPos (6 curated methods)
        // =====================================================================================
        check("mutable.setX-receiver", mutable.setX(5) == mutable,
                "identity=" + (mutable.setX(5) == mutable));
        checkInt("mutable.setX-slot", mutable.getX(), 5);
        check("mutable.setY-receiver", mutable.setY(6) == mutable,
                "identity=" + (mutable.setY(6) == mutable));
        checkInt("mutable.setY-slot", mutable.getY(), 6);
        check("mutable.setZ-receiver", mutable.setZ(7) == mutable,
                "identity=" + (mutable.setZ(7) == mutable));
        checkInt("mutable.setZ-slot", mutable.getZ(), 7);
        check("mutable.set-receiver", mutable.set(o) == mutable,
                "identity=" + (mutable.set(o) == mutable));
        checkInt3("mutable.set-arg", mutable, 2, 3, 5);
        BlockPos.MutableBlockPos movedRef = mutable.move(o);
        check("mutable.move-receiver", movedRef == mutable,
                "identity=" + (movedRef == mutable));
        checkInt3("mutable.move-arg", mutable, 4, 6, 10);
        BlockPos frozen = mutable.immutable();
        checkInt3("mutable.immutable", frozen, 4, 6, 10);
        check("mutable.immutable-distinct", frozen != mutable,
                "distinct-object=" + (frozen != mutable));

        // =====================================================================================
        //  shadow-expand: Entity (5 curated methods, real entity pool)
        // =====================================================================================
        Entity self = new Entity();
        ShadowDispatch.bindEntity(self.shadowPtr(), entitySlot);
        checkInt("entity.getId", self.getId(), expectedEntityId);
        Vec3 position = self.position();
        checkVec3("entity.position", position, entityX, entityY, entityZ);
        Entity peer = new Entity();
        ShadowDispatch.bindEntity(peer.shadowPtr(), otherSlot);
        checkDouble("entity.distanceToSqr", self.distanceToSqr(peer), 169.0);
        check("entity.distanceTo", self.distanceTo(peer) == 13.0f,
                "got=" + self.distanceTo(peer) + " expected=13.0");
        check("entity.closerThan-true", self.closerThan(peer, 14.0), "distance=13 d=14");
        check("entity.closerThan-false", !self.closerThan(peer, 12.0), "distance=13 d=12");
        Entity stranger = new Entity();
        checkThrows("entity.distanceToSqr-unbound-refused", IllegalStateException.class,
                "not bound", () -> self.distanceToSqr(stranger));
        ShadowDispatch.unbindEntity(peer.shadowPtr());
        ShadowDispatch.unbindEntity(self.shadowPtr());

        // =====================================================================================
        //  shadow-expand: Vec3 (19 curated methods, double slots in C++ shadow memory)
        // =====================================================================================
        Vec3 a = Vec3.atLowerCornerOf(v);
        checkDouble("vec3.x", a.x(), 10.0);
        checkDouble("vec3.y", a.y(), 20.0);
        checkDouble("vec3.z", a.z(), 30.0);
        checkDouble("vec3.lengthSqr", a.lengthSqr(), 1400.0);
        checkDouble("vec3.length", a.length(), Math.sqrt(1400.0));
        checkDouble("vec3.horizontalDistanceSqr", a.horizontalDistanceSqr(), 1000.0);
        checkDouble("vec3.horizontalDistance", a.horizontalDistance(), Math.sqrt(1000.0));
        Vec3 b = Vec3.atLowerCornerOf(o);
        checkDouble("vec3.distanceToSqr", a.distanceToSqr(b), 978.0);
        checkDouble("vec3.distanceTo", a.distanceTo(b), Math.sqrt(978.0));
        checkDouble("vec3.dot", a.dot(b), 230.0);
        checkVec3("vec3.add", a.add(b), 12.0, 23.0, 35.0);
        checkVec3("vec3.subtract", a.subtract(b), 8.0, 17.0, 25.0);
        checkVec3("vec3.scale", a.scale(2.0), 20.0, 40.0, 60.0);
        checkVec3("vec3.reverse", a.reverse(), -10.0, -20.0, -30.0);
        checkVec3("vec3.horizontal", a.horizontal(), 10.0, 0.0, 30.0);
        Vec3 normal = a.normalize();
        double length = Math.sqrt(1400.0);
        checkVec3("vec3.normalize", normal, 10.0 / length, 20.0 / length, 30.0 / length);
        Vec3i corner = new Vec3i();
        corner.setX(10);
        corner.setY(20);
        corner.setZ(30);
        checkVec3("vec3.atLowerCornerOf", Vec3.atLowerCornerOf(corner), 10.0, 20.0, 30.0);
        checkVec3("vec3.atCenterOf", Vec3.atCenterOf(corner), 10.5, 20.5, 30.5);
        checkVec3("vec3.atBottomCenterOf", Vec3.atBottomCenterOf(corner), 10.5, 20.0, 30.5);
        Vec3 atZero = Vec3.atLowerCornerOf(new Vec3i());
        checkThrows("vec3.normalize-zero-refused", IllegalStateException.class, "ZERO",
                () -> atZero.normalize());

        // =====================================================================================
        //  shadow-expand: Mth (13 pure-math methods, exact JLS semantics)
        // =====================================================================================
        checkInt("mth.floor-d", Mth.floor(3.7), 3);
        checkInt("mth.floor-d-negative", Mth.floor(-3.2), -4);
        checkInt("mth.floor-f", Mth.floor(3.7f), 3);
        checkInt("mth.ceil-d", Mth.ceil(3.2), 4);
        checkInt("mth.ceil-d-negative", Mth.ceil(-3.2), -3);
        checkInt("mth.ceil-f", Mth.ceil(3.2f), 4);
        checkInt("mth.abs-i", Mth.abs(-5), 5);
        check("mth.abs-f", Mth.abs(-5.5f) == 5.5f, "got=" + Mth.abs(-5.5f));
        checkDouble("mth.square-d", Mth.square(3.0), 9.0);
        check("mth.square-f", Mth.square(3.0f) == 9.0f, "got=" + Mth.square(3.0f));
        checkInt("mth.square-i", Mth.square(5), 25);
        check("mth.sqrt-f", Mth.sqrt(9.0f) == 3.0f, "got=" + Mth.sqrt(9.0f));
        checkInt("mth.sign-negative", Mth.sign(-2.5), -1);
        checkInt("mth.sign-zero", Mth.sign(0.0), 0);
        checkInt("mth.sign-positive", Mth.sign(3.0), 1);
        checkDouble("mth.frac", Mth.frac(3.75), 0.75);
        check("mth.wrapDegrees-positive", Mth.wrapDegrees(190.0f) == -170.0f,
                "got=" + Mth.wrapDegrees(190.0f));
        check("mth.wrapDegrees-negative", Mth.wrapDegrees(-190.0f) == 170.0f,
                "got=" + Mth.wrapDegrees(-190.0f));

        // =====================================================================================
        //  shadow-expand: real world data (mc_worldtime day_time + C++ chunk store)
        // =====================================================================================
        checkLong("level.getDayTime", level.getDayTime(), expectedDayTime);
        LevelAccessor accessor = level;
        check("levelaccessor.hasChunk-loaded", accessor.hasChunk(loadedChunkX, loadedChunkZ),
                "chunk=(" + loadedChunkX + "," + loadedChunkZ + ")");
        check("levelaccessor.hasChunk-empty", !accessor.hasChunk(emptyChunkX, emptyChunkZ),
                "chunk=(" + emptyChunkX + "," + emptyChunkZ + ")");


        // =====================================================================================
        //  ABI v3 A): arity > 2 -- the three high-frequency shapes that ABI v2 refused
        // =====================================================================================
        checkInt("abi3.mth.clamp-iii-hit", Mth.clamp(5, 0, 3), 3);
        checkInt("abi3.mth.clamp-iii-low", Mth.clamp(-1, 0, 3), 0);
        checkInt("abi3.mth.clamp-iii-high", Mth.clamp(9, 0, 3), 3);
        check("abi3.mth.clamp-fff", Mth.clamp(5.0f, 0.0f, 3.0f) == 3.0f,
                "got=" + Mth.clamp(5.0f, 0.0f, 3.0f));
        check("abi3.mth.clamp-ddd", Mth.clamp(5.0, 0.0, 3.0) == 3.0,
                "got=" + Mth.clamp(5.0, 0.0, 3.0));
        check("abi3.mth.clamp-jjj", Mth.clamp(5L, 0L, 3L) == 3L,
                "got=" + Mth.clamp(5L, 0L, 3L));
        checkDouble("abi3.mth.lerp-ddd", Mth.lerp(0.5, 0.0, 10.0), 5.0);
        check("abi3.mth.lerp-fff", Mth.lerp(0.5f, 0.0f, 10.0f) == 5.0f,
                "got=" + Mth.lerp(0.5f, 0.0f, 10.0f));
        BlockPos offsetPos = p.offset(1, 2, 3);
        checkInt3("abi3.blockpos.offset-iii", offsetPos, 101, 66, -17);
        check("abi3.blockpos.offset-new-object", offsetPos != p, "distinct=" + (offsetPos != p));
        checkInt3("abi3.blockpos.source-unchanged", p, 100, 64, -20);
        Vec3 sum3 = a.add(1.0, 2.0, 3.0);
        checkVec3("abi3.vec3.add-ddd", sum3, 11.0, 22.0, 33.0);
        checkVec3("abi3.vec3.subtract-ddd", a.subtract(1.0, 2.0, 3.0), 9.0, 18.0, 27.0);
        checkVec3("abi3.vec3.multiply-ddd", a.multiply(2.0, 3.0, 4.0), 20.0, 60.0, 120.0);
        checkVec3("abi3.vec3.add-d", a.add(0.5), 10.5, 20.5, 30.5);
        checkVec3("abi3.vec3.vector-to", a.vectorTo(b), -8.0, -17.0, -25.0);
        checkVec3("abi3.vec3.cross", mkVec3(1, 0, 0).cross(mkVec3(0, 1, 0)),
                0.0, 0.0, 1.0);
        checkDouble("abi3.vec3.distance-to-sqr-ddd", a.distanceToSqr(1.0, 2.0, 3.0), 1134.0);
        Vec3i vec3iOffset = v.offset(1, -2, 3);
        checkInt3("abi3.vec3i.offset-iii", vec3iOffset, 11, 18, 33);
        checkInt3("abi3.vec3i.multiply-iii", v.multiply(2, 3, 4), 20, 60, 120);
        long packedStatic = BlockPos.asLong(-20, 70, 300);
        checkLong("abi3.blockpos.as-long", packedStatic,
                ((-20L & 0x3FFFFFFL) << 38) | ((300L & 0x3FFFFFFL) << 12) | (70L & 0xFFFL));
        checkInt("abi3.blockpos.get-x-long", BlockPos.getX(packedStatic), -20);
        checkInt("abi3.blockpos.get-y-long", BlockPos.getY(packedStatic), 70);
        checkInt("abi3.blockpos.get-z-long", BlockPos.getZ(packedStatic), 300);
        checkInt3("abi3.blockpos.containing-ddd", BlockPos.containing(1.9, -0.1, -3.0),
                1, -1, -3);
        BlockPos.MutableBlockPos abi3Mutable = new BlockPos.MutableBlockPos();
        check("abi3.mutable.set-iii-receiver", abi3Mutable.set(7, 8, 9) == abi3Mutable,
                "identity");
        checkInt3("abi3.mutable.set-iii", abi3Mutable, 7, 8, 9);
        abi3Mutable.move(1, 2, 3);
        checkInt3("abi3.mutable.move-iii", abi3Mutable, 8, 10, 12);
        abi3Mutable.set(1.9, 2.1, -0.1);
        checkInt3("abi3.mutable.set-ddd", abi3Mutable, 1, 2, -1);
        abi3Mutable.set(BlockPos.asLong(4, 5, 6));
        checkInt3("abi3.mutable.set-long", abi3Mutable, 4, 5, 6);
        Vec3i offsetBase = new Vec3i();
        offsetBase.setX(10);
        offsetBase.setY(20);
        offsetBase.setZ(30);
        abi3Mutable.setWithOffset(offsetBase, 1, 2, 3);
        checkInt3("abi3.mutable.set-with-offset-iii", abi3Mutable, 11, 22, 33);

        // =====================================================================================
        //  ABI v3 B): bridged enum constants -- Java enum <-> int ordinal across the ABI
        // =====================================================================================
        check("abi3.direction.constants", Direction.values().length == 6,
                "values=" + Direction.values().length);
        check("abi3.direction.north-ordinal", Direction.NORTH.ordinal() == 2,
                "ordinal=" + Direction.NORTH.ordinal());
        check("abi3.direction.opposite-north", Direction.NORTH.getOpposite() == Direction.SOUTH,
                "got=" + Direction.NORTH.getOpposite());
        check("abi3.direction.opposite-east", Direction.EAST.getOpposite() == Direction.WEST,
                "got=" + Direction.EAST.getOpposite());
        check("abi3.direction.opposite-up", Direction.UP.getOpposite() == Direction.DOWN,
                "got=" + Direction.UP.getOpposite());
        checkInt("abi3.direction.step-x-east", Direction.EAST.getStepX(), 1);
        checkInt("abi3.direction.step-x-west", Direction.WEST.getStepX(), -1);
        checkInt("abi3.direction.step-y-up", Direction.UP.getStepY(), 1);
        checkInt("abi3.direction.step-z-north", Direction.NORTH.getStepZ(), -1);
        checkInt("abi3.direction.3d-data", Direction.WEST.get3DDataValue(), 4);
        checkInt("abi3.direction.2d-data-south", Direction.SOUTH.get2DDataValue(), 0);
        check("abi3.direction.from-3d", Direction.from3DDataValue(4) == Direction.WEST,
                "got=" + Direction.from3DDataValue(4));
        check("abi3.direction.from-2d", Direction.from2DDataValue(1) == Direction.WEST,
                "got=" + Direction.from2DDataValue(1));
        check("abi3.direction.from-y-rot-90", Direction.fromYRot(90.0) == Direction.WEST,
                "got=" + Direction.fromYRot(90.0));
        checkDouble("abi3.direction.get-y-rot", Direction.getYRot(Direction.NORTH), 180.0);
        check("abi3.direction.to-y-rot-east", Direction.EAST.toYRot() == 270.0f,
                "got=" + Direction.EAST.toYRot());
        check("abi3.direction.clockwise-north", Direction.NORTH.getClockWise() == Direction.EAST,
                "got=" + Direction.NORTH.getClockWise());
        check("abi3.direction.counter-clockwise-east",
                Direction.EAST.getCounterClockWise() == Direction.NORTH,
                "got=" + Direction.EAST.getCounterClockWise());
        checkInt3("abi3.direction.unit-vec3i-east", Direction.EAST.getUnitVec3i(), 1, 0, 0);
        checkVec3("abi3.direction.unit-vec3-down", Direction.DOWN.getUnitVec3(), 0.0, -1.0, 0.0);
        check("abi3.direction.facing-angle-north", Direction.NORTH.isFacingAngle(180.0f),
                "N=180");
        checkThrows("abi3.direction.clockwise-up-refused", IllegalStateException.class,
                "horizontal", () -> Direction.UP.getClockWise());
        checkThrows("abi3.enum-arg-null-refused", IllegalArgumentException.class,
                "null enum argument", () -> p.relative((Direction) null));
        BlockPos relativeNorth = p.relative(Direction.NORTH);
        checkInt3("abi3.blockpos.relative-north", relativeNorth, 100, 64, -21);
        checkInt3("abi3.blockpos.relative-east-n", p.relative(Direction.EAST, 2), 102, 64, -20);
        checkInt3("abi3.blockpos.relative-down-n", p.relative(Direction.DOWN, 3), 100, 61, -20);
        checkInt3("abi3.vec3i.relative-south", v.relative(Direction.SOUTH, 2), 10, 20, 32);
        checkVec3("abi3.vec3.relative-up", a.relative(Direction.UP, 2.5), 10.0, 22.5, 30.0);
        BlockPos.MutableBlockPos moveMutable = new BlockPos.MutableBlockPos();
        moveMutable.set(0, 0, 0);
        check("abi3.mutable.move-direction-receiver",
                moveMutable.move(Direction.WEST) == moveMutable, "identity");
        checkInt3("abi3.mutable.move-direction", moveMutable, -1, 0, 0);
        moveMutable.move(Direction.UP, 4);
        checkInt3("abi3.mutable.move-direction-n", moveMutable, -1, 4, 0);
        moveMutable.setWithOffset(offsetBase, Direction.SOUTH);
        checkInt3("abi3.mutable.set-with-offset-direction", moveMutable, 10, 20, 31);

        // =====================================================================================
        //  ABI v3 C): BlockState carrier -- store state id + honest UOE for what is missing
        // =====================================================================================
        BlockPos target = new BlockPos();
        target.setX(blockX);
        target.setY(blockY);
        target.setZ(blockZ);
        BlockState state = level.getBlockState(target);
        check("abi3.blockstate.returned", state != null,
                "pos=(" + blockX + "," + blockY + "," + blockZ + ")");
        if (state != null) {
            checkInt("abi3.blockstate.state-id", state.shadowStateId(), expectedStateId);
            checkRelease("abi3.blockstate.release-path", state);
        }
        BlockState second = level.getBlockState(target);
        check("abi3.blockstate.second-call", second != null && second != state,
                "different-object=" + (second != state));
        if (second != null) {
            checkInt("abi3.blockstate.second-state-id", second.shadowStateId(), expectedStateId);
            second.shadowRelease();
        }
        BlockState carrier = level.getBlockState(target);
        check("abi5.blockstate.carrier-live", carrier != null, "carrier for the P0 assertions");
        // asState(): the blockstate-p0 handoff patch -- a curated C++ handler copies the
        // `stateId` carrier slot into a fresh BlockState shadow object.  The real server
        // BlockStateBase.asState() returns `this` (javap: aload_0; areturn); the shadow layer has
        // no registry of live BlockState objects, so the carrier is copied and the assertion
        // checks the real carried value (never an identity that the shadow layer cannot model).
        BlockState asStateSelf = carrier.asState();
        check("abi3.blockstate.as-state", asStateSelf != null,
                "state.asState() returned a BlockState carrier");
        if (asStateSelf != null) {
            checkInt("abi3.blockstate.as-state-state-id", asStateSelf.shadowStateId(),
                    expectedStateId);
            check("abi3.blockstate.as-state-distinct-carrier", asStateSelf != carrier,
                    "fresh carrier object (documented: real returns `this`)");
            checkThrows("abi3.blockstate.as-state-released-access", IllegalStateException.class,
                    "not bound to C++ shadow memory", () -> {
                        asStateSelf.shadowRelease();
                        asStateSelf.shadowStateId();
                    });
        }

        // Block / BlockState carrier + the generated block registry:
        //   BlockState.getBlock()  -> Block(blockIndex)      (real: registry block singleton)
        //   Block.defaultBlockState() -> BlockState(defaultStateId) (real: registry default state)
        //   BlockState.is(Block)   -> registry block identity
        Block block = carrier.getBlock();
        check("abi5.block.get-block", block != null, "state.getBlock() returned a Block carrier");
        if (block != null) {
            checkInt("abi5.block.block-index", block.shadowBlockIndex(), expectedBlockIndex);
            BlockState defaultState = block.defaultBlockState();
            check("abi5.block.default-block-state", defaultState != null,
                    "defaultBlockState() returned a BlockState carrier");
            if (defaultState != null) {
                checkInt("abi5.block.default-state-id", defaultState.shadowStateId(),
                        expectedDefaultStateId);
                defaultState.shadowRelease();
            }
            check("abi5.blockstate.is-block", carrier.is(block),
                    "state.is(getBlock()) must be true");
            Block otherBlock = level.getBlockState(target).getBlock();
            if (otherBlock != null) {
                check("abi5.blockstate.is-other-block", carrier.is(otherBlock),
                        "same registry block compares equal");
                otherBlock.shadowRelease();
            }
            block.shadowRelease();
        }

        // Entity.level(): java_native single-host-world singleton (real bytecode returns the
        // stored level field; one host world = one Level shadow instance).
        Level entityLevelA = entity.level();
        Level entityLevelB = entity.level();
        check("abi5.entity.level-singleton", entityLevelA != null && entityLevelA == entityLevelB,
                "same instance for every call (single host world)");
        if (entityLevelA != null) {
            checkLong("abi5.entity.level-game-time", entityLevelA.getGameTime(), expectedTick);
        }

        // Direction bridged enums: Direction/Direction$Axis/Direction$AxisDirection are real Java
        // enum shells; C++ sees only the ordinal and every mapping is a real-bytecode replication.
        check("abi5.direction.axis-z", Direction.NORTH.getAxis() == Axis.Z,
                "NORTH.axis=" + Direction.NORTH.getAxis());
        check("abi5.direction.axis-x", Direction.EAST.getAxis() == Axis.X,
                "EAST.axis=" + Direction.EAST.getAxis());
        check("abi5.direction.axis-y", Direction.UP.getAxis() == Axis.Y,
                "UP.axis=" + Direction.UP.getAxis());
        check("abi5.direction.axis-direction-positive",
                Direction.SOUTH.getAxisDirection() == AxisDirection.POSITIVE,
                "SOUTH.axisDirection=" + Direction.SOUTH.getAxisDirection());
        check("abi5.direction.axis-direction-negative",
                Direction.NORTH.getAxisDirection() == AxisDirection.NEGATIVE,
                "NORTH.axisDirection=" + Direction.NORTH.getAxisDirection());
        check("abi5.direction.from-axis-and-direction",
                Direction.fromAxisAndDirection(Axis.X, AxisDirection.POSITIVE) == Direction.EAST
                        && Direction.fromAxisAndDirection(Axis.Y, AxisDirection.NEGATIVE)
                                == Direction.DOWN,
                "fromAxisAndDirection(X,+)=EAST, (Y,-)=DOWN");
        check("abi5.direction.get-axis-dir-axis",
                Direction.get(AxisDirection.NEGATIVE, Axis.Z) == Direction.NORTH,
                "get(NEGATIVE,Z)=" + Direction.get(AxisDirection.NEGATIVE, Axis.Z));
        check("abi5.axis.is-horizontal", Axis.X.isHorizontal() && Axis.Z.isHorizontal()
                && !Axis.Y.isHorizontal(), "X/Z horizontal, Y vertical");
        check("abi5.axis.is-vertical", Axis.Y.isVertical() && !Axis.X.isVertical(),
                "Y vertical");
        checkInt("abi5.axis.choose-iii-x", Axis.X.choose(10, 20, 30), 10);
        checkInt("abi5.axis.choose-iii-y", Axis.Y.choose(10, 20, 30), 20);
        checkInt("abi5.axis.choose-iii-z", Axis.Z.choose(10, 20, 30), 30);
        checkDouble("abi5.axis.choose-ddd-y", Axis.Y.choose(1.5, 2.5, 3.5), 2.5);
        check("abi5.axis.choose-zzz-z", Axis.Z.choose(false, false, true), "Z->third argument");
        check("abi5.axis.get-positive", Axis.X.getPositive() == Direction.EAST
                && Axis.Y.getPositive() == Direction.UP
                && Axis.Z.getPositive() == Direction.SOUTH, "positive directions");
        check("abi5.axis.get-negative", Axis.X.getNegative() == Direction.WEST
                && Axis.Y.getNegative() == Direction.DOWN
                && Axis.Z.getNegative() == Direction.NORTH, "negative directions");
        check("abi5.axis.test", Axis.X.test(Direction.EAST) && !Axis.X.test(Direction.UP),
                "test(Direction) = direction.getAxis() == this");
        checkInt("abi5.axis-direction.get-step-positive", AxisDirection.POSITIVE.getStep(), 1);
        checkInt("abi5.axis-direction.get-step-negative", AxisDirection.NEGATIVE.getStep(), -1);
        check("abi5.axis-direction.opposite", AxisDirection.POSITIVE.opposite()
                == AxisDirection.NEGATIVE
                && AxisDirection.NEGATIVE.opposite() == AxisDirection.POSITIVE,
                "opposite swaps POSITIVE/NEGATIVE");

        // Level particle no-ops: the real dedicated-server body is `return`; the 7- and 8-argument
        // shapes exercise the appended nCall8 ABI entry (the 9-argument overload stays refused).
        SimpleParticleType particle = new SimpleParticleType();
        level.addParticle(particle, 1.0, 2.0, 3.0, 0.1, 0.2, 0.3);
        check("abi5.add-particle.arity-7", true, "no exception (real body is empty)");
        level.addAlwaysVisibleParticle(particle, 4.0, 5.0, 6.0, 0.0, 0.0, 0.0);
        check("abi5.add-always-visible-particle.arity-7", true, "no exception");
        level.addAlwaysVisibleParticle(particle, true, 7.0, 8.0, 9.0, 0.0, 0.0, 0.0);
        check("abi5.add-always-visible-particle.arity-8", true,
                "no exception through nCall8");
        // The 9-argument overload is NOT refused: its real dedicated-server body is `return`, so
        // the java_native EMPTY batch implements it as a faithful no-op (0 JNI, no ABI limit).
        level.addParticle(particle, true, true, 1.0, 2.0, 3.0, 0.1, 0.2, 0.3);
        check("abi5.add-particle.arity-9-empty-body", true,
                "java_native EMPTY (real body is `return`)");
        // Signatures with more than 8 parameters that are NOT a trivial real body stay refused at
        // generation time with the exact limit (11-parameter Mth.lerp3 here).
        checkThrows("abi5.mth.lerp3-arity-11-refused", UnsupportedOperationException.class,
                "more than 8 parameters", () -> Mth.lerp3(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                        0.0, 0.0, 0.0, 0.0));
        particle.shadowRelease();

        checkThrows("abi5.blockstate.is-null-refused", IllegalArgumentException.class,
                "null reference argument", () -> carrier.is((Block) null));
        carrier.shadowRelease();
        checkThrows("abi3.blockstate.getFluidState-uoe", UnsupportedOperationException.class,
                "FluidState", () -> level.getFluidState(target));
        checkThrows("abi3.blockstate.getBlockEntity-uoe", UnsupportedOperationException.class,
                "BlockEntity", () -> level.getBlockEntity(target));

        // =====================================================================================
        //  ABI v3: Entity.setPosRaw(DDD) writes the authoritative entity-pool position
        // =====================================================================================
        Entity positionEntity = new Entity();
        ShadowDispatch.bindEntity(positionEntity.shadowPtr(), entitySlot);
        double beforeX = positionEntity.getX();
        double beforeY = positionEntity.getY();
        double beforeZ = positionEntity.getZ();
        positionEntity.setPosRaw(beforeX + 1.25, beforeY - 0.5, beforeZ + 2.75);
        check("abi3.entity.set-pos-raw-x", positionEntity.getX() == beforeX + 1.25,
                "got=" + positionEntity.getX() + " expected=" + (beforeX + 1.25));
        check("abi3.entity.set-pos-raw-y", positionEntity.getY() == beforeY - 0.5,
                "got=" + positionEntity.getY() + " expected=" + (beforeY - 0.5));
        check("abi3.entity.set-pos-raw-z", positionEntity.getZ() == beforeZ + 2.75,
                "got=" + positionEntity.getZ() + " expected=" + (beforeZ + 2.75));
        positionEntity.setPosRaw(beforeX, beforeY, beforeZ);
        check("abi3.entity.set-pos-raw-restored", positionEntity.getX() == beforeX,
                "got=" + positionEntity.getX());
        checkInt("abi3.systemreport.size-in-mib", Math.round(SystemReport.sizeInMiB(1048576L)),
                1);

        // =====================================================================================
        //  ABI v3: Mth parity against values produced by the REAL server Mth (ground truth)
        // =====================================================================================
        check("abi3.mth-expected-resource", runMthExpected(), "see FAIL lines above");
        check("mth.trig-raw-bits", runMthTrigBits(), "see FAIL lines above");

        // Mth.sin/cos/atan2 are java_native algorithm replicas (0 JNI).  In 1.21.11 the real
        // Mth.sin/cos are a SIN[65536] float-table lookup and Mth.atan2 is the ASIN_TAB/COS_TAB +
        // fastInvSqrt approximation -- they are NOT java.lang.Math.sin/atan2 (see the refutation
        // checks).  The replica computes the same table entry inline, so:
        //   * on the table grid (i / 10430.378350470453) it is bit-identical to (float)Math.sin,
        //     which is exactly what the Float.floatToRawIntBits assertion below proves;
        //   * for arbitrary angles it is bit-identical to the REAL server Mth (asserted by the
        //     415-row mth-expected.tsv parity run above, which includes sin/cos/atan2 rows).
        final double sinScale = 10430.378350470453D;
        boolean gridSin = true;
        boolean gridCos = true;
        for (int i : new int[] {1, 2, 12345, 32768, 65535}) {
            double x = i / sinScale;
            gridSin &= Float.floatToRawIntBits(Mth.sin(x))
                    == Float.floatToRawIntBits((float) Math.sin(x));
            gridCos &= Float.floatToRawIntBits(Mth.cos(x))
                    == Float.floatToRawIntBits(
                            (float) Math.sin((double) ((i + 16384) & 65535) / sinScale));
        }
        check("mth.sin.math-bit-parity-on-table-grid", gridSin,
                "Float.floatToRawIntBits(Mth.sin(i/SIN_SCALE)) == (float)Math.sin(...) for i in "
                        + "{1,2,12345,32768,65535}");
        check("mth.cos.math-bit-parity-on-table-grid", gridCos,
                "cos table index == sin(x + 16384/SIN_SCALE) on the grid");
        check("mth.sin.math-delegation-refuted",
                Float.floatToRawIntBits(Mth.sin(1.0D))
                        != Float.floatToRawIntBits((float) Math.sin(1.0D)),
                "real Mth.sin is the SIN table lookup: shadow="
                        + Float.floatToRawIntBits(Mth.sin(1.0D)) + " Math.sin="
                        + Float.floatToRawIntBits((float) Math.sin(1.0D)));
        check("mth.cos.math-delegation-refuted",
                Float.floatToRawIntBits(Mth.cos(1.0D))
                        != Float.floatToRawIntBits((float) Math.cos(1.0D)),
                "real Mth.cos is the SIN table lookup: shadow="
                        + Float.floatToRawIntBits(Mth.cos(1.0D)) + " Math.cos="
                        + Float.floatToRawIntBits((float) Math.cos(1.0D)));
        check("mth.atan2.math-delegation-refuted",
                Double.doubleToRawLongBits(Mth.atan2(1.0D, 2.0D))
                        != Double.doubleToRawLongBits(Math.atan2(1.0D, 2.0D)),
                "real Mth.atan2 is the ASIN_TAB approximation: shadow="
                        + Double.doubleToRawLongBits(Mth.atan2(1.0D, 2.0D)) + " Math.atan2="
                        + Double.doubleToRawLongBits(Math.atan2(1.0D, 2.0D)));

        // =====================================================================================
        //  existing failure-mode + performance checks (unchanged contract)
        // =====================================================================================
        try {
            long value = ShadowDispatch.i64(0x7F123456, 0, null, 0L, 0L);
            check("unknown-id-throws", false, "returned " + value);
        } catch (UnsupportedOperationException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            check("unknown-id-throws",
                    message.contains("unknown methodId=0x7F123456")
                            && message.contains("missing:"),
                    message);
        }

        int foreignId = findAnyTableId();
        check("dispatch-found-table-id", foreignId != 0,
                "id=0x" + Integer.toHexString(foreignId));
        if (foreignId != 0) {
            try {
                long value = ShadowDispatch.i64(foreignId, 0x0BADF00D, null, 0L, 0L);
                check("signature-mismatch-throws", false, "returned " + value);
            } catch (UnsupportedOperationException e) {
                String message = e.getMessage() == null ? "" : e.getMessage();
                check("signature-mismatch-throws",
                        message.contains("signature mismatch") && message.contains("sigHash"),
                        message);
            }
        }

        long sink = 0L;
        for (int i = 0; i < 200_000; i++) {
            sink += level.getGameTime();
        }
        final int iterations = 3_000_000;
        long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            sink += level.getGameTime();
        }
        long elapsed = System.nanoTime() - start;
        double nsPerOp = (double) elapsed / (double) iterations;
        System.out.println("BENCH dispatch.getGameTime: " + String.format(java.util.Locale.ROOT, "%.1f", nsPerOp)
                + " ns/op (" + iterations + " calls, sink=" + sink + ")");
        level.shadowRelease();

        System.out.println("DISPATCH-E2E: passed=" + passed + " failed=" + failed);
        return failed;
    }

    /** Build a Vec3 from integer components through the generated tree (no (DDD) constructor). */
    private static Vec3 mkVec3(int x, int y, int z) {
        Vec3i components = new Vec3i();
        components.setX(x);
        components.setY(y);
        components.setZ(z);
        return Vec3.atLowerCornerOf(components);
    }

    /**
     * java_native Mth.sin/cos/atan2: bit-identical assertion against the REAL server class.
     *
     * <p>Reads the same mth-expected.tsv ground truth (produced by calling the REAL
     * net.minecraft.util.Mth in a separate JVM), re-invokes the shadow Mth through reflection and
     * compares {@code Float.floatToRawIntBits} / {@code Double.doubleToRawLongBits} -- the raw
     * IEEE-754 bits, not a lossy decimal compare.  This is the direct no-JNI/no-libm-drift
     * evidence for the java_native bodies.</p>
     */
    private static boolean runMthTrigBits() {
        java.io.InputStream in = DispatchDriver.class.getResourceAsStream("/mth-expected.tsv");
        if (in == null) {
            check("mth.trig-raw-bits-resource", false, "missing /mth-expected.tsv on classpath");
            return false;
        }
        int sinChecked = 0;
        int cosChecked = 0;
        int atan2Checked = 0;
        int mismatched = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\\|", -1);
                if (parts.length != 5) {
                    continue;
                }
                String label = parts[0];
                String desc = parts[1];
                String ptypes = parts[2];
                String args = parts[3];
                String expected = parts[4];
                int firstDot = label.indexOf('.');
                int secondDot = firstDot < 0 ? -1 : label.indexOf('.', firstDot + 1);
                int dash = label.lastIndexOf('-');
                if (secondDot < 0 || dash <= secondDot) {
                    continue;
                }
                String name = label.substring(secondDot + 1, dash);
                if (!name.equals("sin") && !name.equals("cos") && !name.equals("atan2")) {
                    continue;
                }
                try {
                    Class<?>[] classes = paramClasses(ptypes);
                    Object[] values = parseArgs(ptypes, args);
                    java.lang.reflect.Method method =
                            net.minecraft.util.Mth.class.getDeclaredMethod(name, classes);
                    Object actual = method.invoke(null, values);
                    boolean ok;
                    if (desc.endsWith(")F")) {
                        float actualBits = (Float) actual;
                        float expectedBits = Float.parseFloat(expected);
                        ok = Float.floatToRawIntBits(actualBits)
                                == Float.floatToRawIntBits(expectedBits);
                        if (name.equals("sin")) {
                            sinChecked++;
                        } else {
                            cosChecked++;
                        }
                    } else {
                        double actualBits = (Double) actual;
                        double expectedBits = Double.parseDouble(expected);
                        ok = Double.doubleToRawLongBits(actualBits)
                                == Double.doubleToRawLongBits(expectedBits);
                        atan2Checked++;
                    }
                    if (!ok) {
                        mismatched++;
                        check("mth.trig-raw-bits." + label, false,
                                "args=(" + args + ") shadow=" + actual + " real=" + expected);
                    }
                } catch (ReflectiveOperationException e) {
                    mismatched++;
                    check("mth.trig-raw-bits." + label, false, "reflection: " + e);
                }
            }
        } catch (java.io.IOException e) {
            check("mth.trig-raw-bits-read", false, e.toString());
            return false;
        }
        check("mth.trig-raw-bits.sin-count", sinChecked >= 8, "sin rows=" + sinChecked);
        check("mth.trig-raw-bits.cos-count", cosChecked >= 8, "cos rows=" + cosChecked);
        check("mth.trig-raw-bits.atan2-count", atan2Checked >= 8, "atan2 rows=" + atan2Checked);
        check("mth.trig-raw-bits.mismatches", mismatched == 0,
                "mismatched=" + mismatched + " (sin=" + sinChecked + " cos=" + cosChecked
                        + " atan2=" + atan2Checked + ")");
        return mismatched == 0 && sinChecked >= 8 && cosChecked >= 8 && atan2Checked >= 8;
    }

    /**
     * ABI v3: verify every generated Mth handler against ground truth produced by the REAL
     * net.minecraft.util.Mth.  The resource /mth-expected.tsv was generated by calling the real
     * server class (build/tmp/gen_mth_probe.py) with the same inputs; here the generated shadow
     * Mth class is invoked with the same arguments through reflection (exact overload by
     * descriptor) and the stringified results must match.
     */
    private static boolean runMthExpected() {
        java.io.InputStream in = DispatchDriver.class.getResourceAsStream("/mth-expected.tsv");
        if (in == null) {
            check("mth-expected-resource-present", false, "missing /mth-expected.tsv on classpath");
            return false;
        }
        int checked = 0;
        int mismatched = 0;
        int trigChecked = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\\|", -1);
                if (parts.length != 5) {
                    continue;
                }
                String label = parts[0];
                String desc = parts[1];
                String ptypes = parts[2];
                String args = parts[3];
                String expected = parts[4];
                int firstDot = label.indexOf('.');
                int secondDot = firstDot < 0 ? -1 : label.indexOf('.', firstDot + 1);
                int dash = label.lastIndexOf('-');
                if (secondDot < 0 || dash <= secondDot) {
                    continue;
                }
                String name = label.substring(secondDot + 1, dash);
                try {
                    Class<?>[] classes = paramClasses(ptypes);
                    Object[] values = parseArgs(ptypes, args);
                    java.lang.reflect.Method method =
                            net.minecraft.util.Mth.class.getDeclaredMethod(name, classes);
                    Object actual;
                    try {
                        actual = method.invoke(null, values);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        actual = "throw:" + e.getCause().getClass().getSimpleName();
                    }
                    boolean ok = expected.equals(stringify(actual));
                    checked++;
                    if (label.contains(".sin") || label.contains(".cos")
                            || label.contains(".atan2")) {
                        trigChecked++;
                    }
                    if (!ok) {
                        mismatched++;
                        check("mth.parity." + label, false,
                                "desc=" + desc + " args=(" + args + ") shadow="
                                        + stringify(actual) + " real=" + expected);
                    }
                } catch (ReflectiveOperationException e) {
                    mismatched++;
                    check("mth.parity." + label, false, "reflection: " + e);
                }
            }
        } catch (java.io.IOException e) {
            check("mth-expected-read", false, e.toString());
            return false;
        }
        check("mth.parity.count", checked >= 350, "checked=" + checked);
        check("mth.parity.trig-rows", trigChecked >= 30,
                "sin/cos/atan2 ground-truth rows=" + trigChecked);
        check("mth.parity.mismatches", mismatched == 0,
                "mismatched=" + mismatched + " checked=" + checked);
        return mismatched == 0 && checked >= 350;
    }

    private static Class<?>[] paramClasses(String ptypes) {
        if (ptypes.equals("-") || ptypes.isEmpty()) {
            return new Class<?>[0];
        }
        String[] names = ptypes.split(",");
        Class<?>[] out = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            switch (names[i].trim()) {
                case "int": out[i] = int.class; break;
                case "long": out[i] = long.class; break;
                case "float": out[i] = float.class; break;
                case "double": out[i] = double.class; break;
                case "byte": out[i] = byte.class; break;
                case "boolean": out[i] = boolean.class; break;
                default: throw new IllegalArgumentException("unknown param type: " + names[i]);
            }
        }
        return out;
    }

    private static Object[] parseArgs(String ptypes, String args) {
        if (args.equals("-") || args.isEmpty()) {
            return new Object[0];
        }
        String[] types = ptypes.split(",");
        String[] raw = args.split(",");
        Object[] out = new Object[raw.length];
        for (int i = 0; i < raw.length; i++) {
            String value = raw[i].trim();
            if (value.startsWith("(byte)")) {
                value = value.substring("(byte)".length()).trim();
            }
            switch (types[i].trim()) {
                case "int": out[i] = Integer.valueOf(value); break;
                case "long":
                    out[i] = Long.valueOf(value.endsWith("L") || value.endsWith("l")
                            ? value.substring(0, value.length() - 1) : value);
                    break;
                case "float":
                    out[i] = Float.valueOf(value.endsWith("f") || value.endsWith("F")
                            ? value.substring(0, value.length() - 1) : value);
                    break;
                case "double":
                    out[i] = Double.valueOf(value.endsWith("d") || value.endsWith("D")
                            ? value.substring(0, value.length() - 1) : value);
                    break;
                case "byte": out[i] = Byte.valueOf(value); break;
                case "boolean": out[i] = Boolean.valueOf(value); break;
                default: throw new IllegalArgumentException("unknown param type: " + types[i]);
            }
        }
        return out;
    }

    private static String stringify(Object value) {
        if (value instanceof Float) {
            return Float.toString((Float) value);
        }
        if (value instanceof Double) {
            return Double.toString((Double) value);
        }
        return String.valueOf(value);
    }

    /**
     * Find one method id that really is in the native table by walking the generated
     * ShadowIds* constant classes and asking the native table for its sigHash.
     */
    private static int findAnyTableId() {
        for (int chunk = 0; chunk < 64; chunk++) {
            Class<?> type;
            try {
                type = Class.forName("gen_nms.shadow.ShadowIds" + chunk);
            } catch (ClassNotFoundException e) {
                return 0;
            }
            java.lang.reflect.Field[] fields = type.getDeclaredFields();
            for (java.lang.reflect.Field field : fields) {
                if (field.getType() != int.class) {
                    continue;
                }
                try {
                    int id = field.getInt(null);
                    if (ShadowDispatch.sigHashOf(id) != 0) {
                        return id;
                    }
                } catch (IllegalAccessException e) {
                    return 0;
                }
            }
        }
        return 0;
    }
}
