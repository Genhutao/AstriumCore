package shadowrt;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mcchajian.rt.mixin.MixinDispatch;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowSource;

import gen_nms.shadow.ShadowMemory;

/**
 * Java counterpart of the C++ host harness {@code HostShadowRuntime}.
 *
 * <p>Everything that needs a JVM object model (reflection, mixin registry, class loader)
 * happens here; everything that owns the real shadow memory (C++ pool allocation, raw
 * writes into it, raw read-back after a Java setter) happens in the C++ harness through
 * JNI. The split is deliberate: it proves that the value the Java getter returns was
 * written by C++ into the block that C++ allocated, and that a Java setter lands in that
 * same block.</p>
 *
 * <p>Standalone mode ({@code main(args)}) runs the same checks without an embedding host:
 * {@code ShadowMemory} then binds itself to the bridge DLL through
 * {@code -Dmcchajian.shadow.library=<abs path>} / {@code MCCHAJIAN_SHADOW_LIBRARY}.</p>
 */
public final class RuntimeDriver {

    /** Kept alive so the transformed class and its loader outlive this method. */
    private static MixinRegistry registry;
    private static ShadowClassLoader shadowLoader;
    private static String transformationLog = "";

    private RuntimeDriver() {
    }

    // ------------------------------------------------------------ classpath / allocation

    /** Loads a generated shadow class from the runtime classpath and instantiates it. */
    public static Object newShadow(String className) throws Exception {
        Class<?> type = Class.forName(className, true, RuntimeDriver.class.getClassLoader());
        return type.getDeclaredConstructor().newInstance();
    }

    // ------------------------------------------------------------ native binding diagnostics

    /** {@code ShadowMemory.nativeLoadStatus()} - which binding path was taken. */
    public static String nativeLoadDiagnostics() {
        return ShadowMemory.nativeLoadStatus();
    }

    /**
     * Requirement 4: repeated {@code System.load} / {@code loadLibrary} must not escape as
     * an exception. Loads the same absolute path twice from the same class loader (the JVM
     * treats the second call as a no-op) and re-runs the shadow-memory binding probe.
     */
    public static String duplicateLoadTolerance(String dllPath) {
        StringBuilder out = new StringBuilder();
        out.append("ensure1=").append(ShadowMemory.ensureNativeLoaded());
        out.append(" ensure2=").append(ShadowMemory.ensureNativeLoaded());
        try {
            System.load(dllPath);
            out.append(" load1=ok");
        } catch (Throwable t) {
            out.append(" load1=threw:").append(t.getClass().getSimpleName());
        }
        try {
            System.load(dllPath);
            out.append(" load2=ok");
        } catch (Throwable t) {
            out.append(" load2=threw:").append(t.getClass().getSimpleName());
        }
        out.append(" status=").append(ShadowMemory.nativeLoadStatus());
        return out.toString();
    }

    /**
     * Requirement 4, harder case: define a second copy of {@code ShadowMemory} in a
     * throwaway class loader and call {@code ensureNativeLoaded()} on it. The JVM refuses to
     * map the same native library into two class loaders; the loader must record and
     * tolerate that failure instead of throwing out of class initialisation.
     *
     * <p>The copy is complete: {@code ShadowMemory} has a nested {@code Tracked} class (the GC
     * cleaner state), and a faithful second copy must define it as well -- {@code
     * Class.getMethod()} resolves every declared method signature, so defining only the outer
     * class would fail with {@code NoClassDefFoundError: ShadowMemory$Tracked} before any
     * native binding is attempted.</p>
     */
    public static String secondLoaderShadowMemory() {
        try {
            final class ChildLoader extends ClassLoader {
                ChildLoader() {
                    super(ClassLoader.getPlatformClassLoader());
                }

                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    if (!name.equals("gen_nms.shadow.ShadowMemory")
                            && !name.startsWith("gen_nms.shadow.ShadowMemory$")) {
                        throw new ClassNotFoundException(name);
                    }
                    final String resource = name.replace('.', '/') + ".class";
                    try (InputStream in = RuntimeDriver.class.getClassLoader()
                            .getResourceAsStream(resource)) {
                        if (in == null) {
                            throw new ClassNotFoundException("classpath resource missing: " + resource);
                        }
                        final byte[] bytes = in.readAllBytes();
                        return defineClass(name, bytes, 0, bytes.length);
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
            }
            Class<?> copy = new ChildLoader().loadClass("gen_nms.shadow.ShadowMemory");
            Method ensure = copy.getMethod("ensureNativeLoaded");
            Method status = copy.getMethod("nativeLoadStatus");
            Object result = ensure.invoke(null);
            return "second-loader defined; ensureNativeLoaded=" + result
                    + "; status=" + status.invoke(null);
        } catch (InvocationTargetException e) {
            return "second-loader threw: " + e.getCause();
        } catch (Throwable t) {
            return "second-loader threw: " + t;
        }
    }

    // ------------------------------------------------------------ mixin integration

    /**
     * Registers the mod jar, loads the shadow class through {@link ShadowClassLoader}
     * (which applies the mixin transform at define time) and returns the transformed class.
     */
    public static Class<?> loadMixinTarget(String modJarPath, String shadowRoot,
            String targetClass) throws Exception {
        MixinDispatch.clear();
        Counter.mixinCalls = 0;
        Counter.lastTargetMethod = "";
        registry = new MixinRegistry();
        registry.registerJar(Path.of(modJarPath));
        ShadowSource source = shadowSourceWithoutRuntime(Path.of(shadowRoot));
        registry.validateTargets(source);
        shadowLoader = new ShadowClassLoader(source, registry,
                RuntimeDriver.class.getClassLoader(), true);
        Class<?> target = shadowLoader.loadShadowClass(targetClass);
        transformationLog = String.join(" ; ", shadowLoader.transformationLog());
        return target;
    }

    /**
     * Shadow source that exposes the generated {@code net.minecraft.*} tree but delegates
     * {@code gen_nms.shadow.*} (ShadowBase / ShadowMemory / ShadowIds / ShadowSlots) to the
     * parent class loader: those are <b>runtime</b> classes on the host classpath, not
     * injectable shadow classes. Defining them in the ShadowClassLoader would create a
     * second, unbound {@code ShadowMemory} copy (the JVM refuses to map the native bridge
     * into two class loaders), which is exactly the trap this wrapper avoids.
     */
    private static ShadowSource shadowSourceWithoutRuntime(Path root) {
        final ShadowSource raw = ShadowSource.open(root);
        return new ShadowSource() {
            @Override
            public byte[] readClass(String internalName) {
                return isRuntime(internalName) ? null : raw.readClass(internalName);
            }

            @Override
            public boolean has(String internalName) {
                return !isRuntime(internalName) && raw.has(internalName);
            }

            @Override
            public List<String> classNames() {
                List<String> filtered = new ArrayList<String>();
                for (String name : raw.classNames()) {
                    if (!isRuntime(name)) {
                        filtered.add(name);
                    }
                }
                return filtered;
            }

            @Override
            public String description() {
                return raw.description() + " (gen_nms.shadow runtime delegated to parent)";
            }

            @Override
            public void close() throws java.io.IOException {
                raw.close();
            }
        };
    }

    private static boolean isRuntime(String internalName) {
        return internalName.equals("gen_nms") || internalName.startsWith("gen_nms/");
    }

    public static String mixinLog() {
        return transformationLog;
    }

    public static int mixinHandlerCount() {
        return Counter.mixinCalls;
    }

    public static String mixinTargetMethod() {
        return Counter.lastTargetMethod;
    }

    /** True when the loaded class bytes were actually rewritten by the mixin transformer. */
    public static boolean mixinTransformed(String classDotName) {
        return shadowLoader != null && shadowLoader.transformedBytes(classDotName) != null;
    }

    // ------------------------------------------------------------ standalone mode

    /**
     * Standalone proof for the generator's library-load fallback (no embedding host, no
     * RegisterNatives): bind via {@code -Dmcchajian.shadow.library} / env, allocate a
     * shadow object, then round-trip a primitive through the C++ pool from Java.
     */
    public static void main(String[] args) throws Exception {
        int failed = 0;
        String dll = args.length > 0 ? args[0] : "";
        System.out.println("[standalone] java=" + System.getProperty("java.vm.name") + " "
                + System.getProperty("java.runtime.version"));
        System.out.println("[standalone] dll=" + dll);
        System.out.println("[standalone] nativeLoadStatus=" + ShadowMemory.nativeLoadStatus());
        System.out.println("[standalone] ensure1=" + ShadowMemory.ensureNativeLoaded()
                + " ensure2=" + ShadowMemory.ensureNativeLoaded());
        System.out.println("[standalone] duplicateLoadTolerance=" + duplicateLoadTolerance(dll));
        System.out.println("[standalone] secondLoaderShadowMemory=" + secondLoaderShadowMemory());

        long allocsBefore = ShadowMemory.poolAllocs();
        Object shadow = newShadow("net.minecraft.advancements.AdvancementProgress");
        long ptr = ((gen_nms.shadow.ShadowBase) shadow).shadowPtr();
        boolean allocated = ptr != 0L && ShadowMemory.poolAllocs() == allocsBefore + 1;
        System.out.println("[standalone] new shadow object ptr=0x" + Long.toHexString(ptr)
                + " poolAllocs delta=" + (ShadowMemory.poolAllocs() - allocsBefore)
                + " -> " + (allocated ? "PASS" : "FAIL"));
        if (!allocated) {
            failed++;
        }

        float slot = ShadowMemory.readF32(shadow, 0);
        ShadowMemory.writeF32(shadow, 32, 9.5f);
        float read = ShadowMemory.readF32(shadow, 32);
        boolean roundTrip = Float.floatToRawIntBits(slot) == Float.floatToRawIntBits(0.0f)
                && Float.floatToRawIntBits(read) == Float.floatToRawIntBits(9.5f);
        System.out.println("[standalone] zero-init=" + slot + " java write/read F32=" + read
                + " -> " + (roundTrip ? "PASS" : "FAIL"));
        if (!roundTrip) {
            failed++;
        }

        ((gen_nms.shadow.ShadowBase) shadow).shadowRelease();
        boolean freed = ShadowMemory.poolFrees() > 0;
        System.out.println("[standalone] shadowRelease -> poolFrees=" + ShadowMemory.poolFrees()
                + " poolUsed=" + ShadowMemory.poolUsed()
                + " -> " + (freed ? "PASS" : "FAIL"));
        if (!freed) {
            failed++;
        }

        System.out.println();
        System.out.println(failed == 0 ? "STANDALONE RESULT: PASS" : "STANDALONE RESULT: FAIL");
        if (failed != 0) {
            System.exit(1);
        }
    }
}
