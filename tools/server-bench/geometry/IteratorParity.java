import com.mcchajian.rt.bukkit.McWorld;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Random;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.util.BlockIterator;
import org.bukkit.util.Vector;

/** Compare this runtime's iterator with paper-api using the same in-memory block handles. */
public final class IteratorParity {
    private static final String NAME = "org.bukkit.util.BlockIterator";
    private static final World WORLD = new McWorld();

    private static final class Reference extends URLClassLoader {
        Reference(URL[] jars) { super(jars, IteratorParity.class.getClassLoader()); }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(NAME) && !name.startsWith(NAME + "$")) return super.loadClass(name, resolve);
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) loaded = findClass(name);
            if (resolve) resolveClass(loaded);
            return loaded;
        }
    }

    public static void main(String[] args) throws Exception {
        String input = args[0].startsWith("@")
                ? java.nio.file.Files.readString(Path.of(args[0].substring(1))).strip() : args[0];
        String[] classpath = input.split(java.util.regex.Pattern.quote(File.pathSeparator));
        URL[] jars = new URL[classpath.length];
        for (int i = 0; i < jars.length; i++) jars[i] = Path.of(classpath[i]).toUri().toURL();
        try (Reference reference = new Reference(jars)) {
            Class<?> clazz = reference.loadClass(NAME);
            if (clazz == BlockIterator.class || clazz.getClassLoader() != reference) throw new AssertionError();
            run(clazz.getConstructor(World.class, Vector.class, Vector.class, double.class, int.class));
        }
    }

    private static void run(Constructor<?> constructor) throws Exception {
        Random random = new Random(0x241822aL);
        int steps = 0;
        for (int i = 0; i < 8192; i++) {
            Vector from = new Vector(random.nextDouble(-1024, 1024), random.nextDouble(-63, 319),
                    random.nextDouble(-1024, 1024));
            if (i % 7 == 0) from = new Vector(-1, 0, 1);
            Vector direction = switch (i % 11) {
                case 0 -> new Vector(1, 1, 1);
                case 1 -> new Vector(-1, -1, -1);
                case 2 -> new Vector(0, -1, 0);
                case 3 -> new Vector(-1, 0, 0);
                case 4 -> new Vector(0, 0, 1);
                case 5 -> new Vector(0, 1.0e-17, -1);
                default -> new Vector(random.nextDouble(-20, 20), random.nextDouble(-20, 20),
                        random.nextDouble(-20, 20));
            };
            double offset = switch (i % 3) { case 0 -> 0; case 1 -> 1.62; default -> -0.8; };
            int max = random.nextInt(-1, 121);
            Iterator<?> control;
            try {
                control = (Iterator<?>) constructor.newInstance(WORLD, from, direction, offset, max);
            } catch (InvocationTargetException ex) {
                try {
                    new BlockIterator(WORLD, from, direction, offset, max);
                    throw new AssertionError("expected " + ex.getCause());
                } catch (RuntimeException got) {
                    if (got.getClass() != ex.getCause().getClass()) throw new AssertionError(got);
                }
                continue;
            }
            var it = new BlockIterator(WORLD, from, direction, offset, max);
            for (int n = 0; n < 500; n++) {
                if (it.hasNext() != control.hasNext() || it.hasNext() != control.hasNext()) {
                    throw new AssertionError("length case=" + i + " at=" + n);
                }
                if (!it.hasNext()) {
                    try { it.next(); throw new AssertionError("exhaustion"); }
                    catch (NoSuchElementException expected) { break; }
                }
                Block got = it.next(), expected = (Block) control.next();
                if (!got.equals(expected) || got.hashCode() != expected.hashCode()) {
                    throw new AssertionError(i + " step=" + n + " expected " + expected + " got " + got);
                }
                steps++;
            }
        }
        Block at = WORLD.getBlockAt(-15, 5, 100);
        for (BlockFace face : BlockFace.values()) {
            if (!at.equals(at.getRelative(face, 0)) || at.getFace(at.getRelative(face)) != face
                    || !at.equals(at.getRelative(face, -3).getRelative(face, 3))) {
                throw new AssertionError(face);
            }
        }
        System.out.println("PASS iterators=8192 steps=" + steps + " faces=" + BlockFace.values().length);
    }
}
