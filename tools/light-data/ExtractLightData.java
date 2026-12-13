import java.io.PrintStream;
import java.util.*;

/** Offline registry probe for the pinned, bundled Mojang 1.21.11 server. */
class ExtractLightData {
    private static final int STATE_COUNT = 29671;
    private static final String[] DIRECTIONS = {"down", "up", "north", "south", "west", "east"};

    private record Face(long a, long b, long c, long d) {
        boolean closesWith(Face other) {
            return (a | other.a) == -1L && (b | other.b) == -1L
                && (c | other.c) == -1L && (d | other.d) == -1L;
        }
    }

    private static int sixteenths(double coordinate) {
        double scaled = coordinate * 16;
        if (scaled != Math.rint(scaled) || scaled < 0 || scaled > 16) {
            throw new IllegalStateException("Non-grid occlusion face coordinate " + coordinate);
        }
        return (int) scaled;
    }

    private static Face faceMask(fug shape, int direction) {
        // Opposing faces use identical axes: XZ for Y, XY for Z, and YZ for X.
        long[] words = new long[4];
        shape.b((minX, minY, minZ, maxX, maxY, maxZ) -> {
            int firstMin = sixteenths(direction < 4 ? minX : minY);
            int firstMax = sixteenths(direction < 4 ? maxX : maxY);
            int secondMin = sixteenths(direction < 2 || direction >= 4 ? minZ : minY);
            int secondMax = sixteenths(direction < 2 || direction >= 4 ? maxZ : maxY);
            for (int j = secondMin; j < secondMax; ++j) {
                for (int i = firstMin; i < firstMax; ++i) {
                    int bit = j * 16 + i;
                    words[bit / Long.SIZE] |= 1L << (bit % Long.SIZE);
                }
            }
        });
        return new Face(words[0], words[1], words[2], words[3]);
    }

    private static void verifyOppositePairs(List<Map<fug, Face>> facesByDirection) {
        int verified = 0;
        for (int direction = 0; direction < DIRECTIONS.length; direction += 2) {
            for (var source : facesByDirection.get(direction).entrySet()) {
                for (var target : facesByDirection.get(direction ^ 1).entrySet()) {
                    boolean closes = source.getValue().closesWith(target.getValue());
                    if (closes != fud.b(source.getKey(), target.getKey())
                            || closes != fud.b(target.getKey(), source.getKey())) {
                        throw new IllegalStateException("Face closure disagrees with Shapes.faceShapeOccludes");
                    }
                    verified++;
                }
            }
        }
        System.err.println("Verified " + verified + " opposed-face shape pairs in both orders");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected output path");
        w.a();    // SharedConstants.tryDetectVersion
        amv.a();  // Bootstrap.bootStrap

        iz[] directions = iz.values();
        for (int i = 0; i < DIRECTIONS.length; ++i) {
            if (directions[i].d() != i || !directions[i].toString().equals(DIRECTIONS[i])
                    || directions[i].g() != directions[i ^ 1]) {
                throw new IllegalStateException("Unexpected Direction order or opposite index");
            }
        }
        var masks = new LinkedHashMap<Face, Integer>();
        masks.put(new Face(0, 0, 0, 0), 0);
        var facesByDirection = new ArrayList<Map<fug, Face>>();
        for (iz direction : directions) facesByDirection.add(new IdentityHashMap<>());

        try (PrintStream out = new PrintStream(args[0], "UTF-8")) {
            int stateCount = 0;
            for (eoh state : dzq.k) {  // Block.BLOCK_STATE_REGISTRY
                int stateId = dzq.j(state);
                if (stateId != stateCount++ || stateId >= STATE_COUNT) {
                    throw new IllegalStateException("Unexpected block state ID " + stateId);
                }
                int opacity = state.g();  // BlockState.getLightBlock
                int emission = state.k(); // BlockState.getLightEmission
                if (opacity < 0 || opacity > 15 || emission < 0 || emission > 15) {
                    throw new IllegalStateException("Light scalar exceeds nibble range at state " + stateId);
                }
                out.printf(Locale.ROOT, "state %d %d %d %d", stateId, opacity, emission,
                    state == state.b().m() ? 1 : 0);
                for (iz direction : directions) {
                    int index = direction.d();
                    fug shape = fks.a(state, direction);  // LightEngine.getOcclusionShape
                    Face mask = facesByDirection.get(index).computeIfAbsent(shape, key -> faceMask(key, index));
                    out.print(" " + masks.computeIfAbsent(mask, key -> masks.size()));
                }
                out.println(" " + state);
            }
            if (stateCount != STATE_COUNT) throw new IllegalStateException("Unexpected state count " + stateCount);
            verifyOppositePairs(facesByDirection);
            for (Face left : masks.keySet()) {
                out.print("face ");
                for (Face right : masks.keySet()) out.print(left.closesWith(right) ? '1' : '0');
                out.println();
            }
            if (out.checkError()) throw new java.io.IOException("Cannot write light-data extraction");
        }
    }
}
