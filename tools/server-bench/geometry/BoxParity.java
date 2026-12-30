import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Compile once against paper-api, then run in isolated Paper and bridge classpaths. */
public final class BoxParity {
    private static final Random RAND = new Random(0x1593957aL);
    private static MessageDigest digest;
    private static int observations;

    private static void record(String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
        observations++;
    }

    private static void point(Vector p) {
        record(Long.toHexString(Double.doubleToLongBits(p.getX())) + ","
                + Long.toHexString(Double.doubleToLongBits(p.getY())) + ","
                + Long.toHexString(Double.doubleToLongBits(p.getZ())));
    }

    private static void box(BoundingBox value) {
        point(value.getMin());
        point(value.getMax());
        point(value.getCenter());
        record(value.hashCode() + " " + value.getVolume() + " " + value.equals(value.clone())
                + " " + value.equals(BoundingBox.deserialize(value.serialize())));
    }

    private static void attempt(Supplier<?> operation) {
        try {
            record(String.valueOf(operation.get()));
        } catch (RuntimeException ex) {
            record(ex.getClass().getName());
        }
    }

    private static void group(String name) {
        System.out.println(name + " " + observations + " " + HexFormat.of().formatHex(digest.digest()));
        observations = 0;
    }

    private static Vector randomPoint() {
        return new Vector(RAND.nextDouble(-60, 60), RAND.nextDouble(-90, 90), RAND.nextDouble(-90, 90));
    }

    public static void main(String[] args) throws Exception {
        digest = MessageDigest.getInstance("SHA-256");
        BoundingBox base = new BoundingBox(-13, 21, 4, 8, 34, 7);
        for (BlockFace face : BlockFace.values()) {
            point(face.getDirection());
            record(face.name() + " " + face.getOppositeFace() + " " + face.isCartesian());
            for (double distance : new double[]{-90, -2, -0.0, 0.1, 2, 90}) {
                box(base.clone().expand(face, distance));
            }
        }
        group("faces");
        for (int i = 0; i < 2048; i++) {
            Vector a = randomPoint(), b = randomPoint(), v = randomPoint(), w = randomPoint();
            BoundingBox initial = BoundingBox.of(a, b);
            box(initial);
            box(initial.clone().expand(v.getX(), v.getY(), v.getZ(), w.getX(), w.getY(), w.getZ()));
            box(initial.clone().expand(v));
            box(initial.clone().expand(w.getY()));
            box(initial.clone().expand(w, v.getZ()));
            box(initial.clone().expandDirectional(w));
            box(initial.clone().expandDirectional(w.getX(), w.getY(), w.getZ()));
            box(initial.clone().copy(base).shift(v).union(b));
            box(initial.clone().union(base));
            box(BoundingBox.of(a, v.getX(), v.getY(), v.getZ()));
            record(initial.contains(v) + " " + initial.contains(v, w) + " " + initial.contains(base)
                    + " " + initial.overlaps(v, w) + " " + initial.overlaps(base));
            attempt(() -> initial.clone().intersection(base));
        }
        group("random");
        for (double x : new double[]{-14, -13, -0.0, 0, 8, 9, 42}) {
            Vector at = new Vector(x, 28, 6);
            BoundingBox single = BoundingBox.of(at, at);
            attempt(() -> base.clone().intersection(single));
            record(base.contains(single) + " " + base.overlaps(single) + " " + base.contains(at));
            box(single.clone().expand(0, -1, 1));
            box(single.clone().shift(0, -0.0, 0).union(0, 28, 6));
        }
        attempt(() -> base.clone().expand(Double.POSITIVE_INFINITY, 0, 1, 0));
        attempt(() -> base.clone().expand(Double.NaN, 1, 2, 1));
        attempt(() -> base.clone().expand(Double.NaN));
        attempt(() -> base.clone().expand((Vector) null));
        attempt(() -> base.clone().expand((BlockFace) null, 0));
        attempt(() -> base.clone().contains((BoundingBox) null));
        attempt(() -> base.clone().overlaps(null));
        attempt(() -> base.clone().intersection(null));
        attempt(() -> BoundingBox.of((Vector) null, new Vector()));
        attempt(() -> BoundingBox.of(new Location(null, 2, 3, 4), new Location(null, 1, 0, -3)));
        attempt(() -> BoundingBox.deserialize(Map.of("maxZ", 42)));
        attempt(() -> BoundingBox.deserialize(Map.of("minX", "1")));
        attempt(() -> BoundingBox.deserialize(null));
        class Derived extends BoundingBox {}
        record(new Derived().clone().getClass().getName());
        group("boundary");
        for (int i = 0; i < 4096; i++) {
            Vector from = switch (i % 5) {
                case 0 -> base.getCenter();
                case 1 -> base.getMax();
                case 2 -> base.getMin();
                default -> randomPoint();
            };
            Vector dir = (i % 7 == 0) ? new Vector(0, -1, -0.0) : randomPoint();
            RayTraceResult result = base.rayTrace(from, dir, RAND.nextDouble(0, 100));
            if (result == null) {
                record("miss");
            } else {
                record(String.valueOf(result.getHitBlockFace()));
                point(result.getHitPosition());
                result.getHitPosition().zero();
                point(result.getHitPosition());
            }
        }
        attempt(() -> base.rayTrace(new Vector(), new Vector(), 1));
        attempt(() -> base.rayTrace(new Vector(), new Vector(1, 0, 0), -1));
        attempt(() -> base.rayTrace(new Vector(Double.NaN, 0, 0), new Vector(0, 0, 1), 20));
        group("rays");
    }
}
