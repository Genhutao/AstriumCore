package shadowrt;

/**
 * Process-wide counters shared between the E2E driver and the mixin handler.
 *
 * <p>The handler class lives in the mod jar (loaded by {@code MixinRegistry}'s
 * URLClassLoader) while this class is on the runtime classpath, so the handler sees the
 * same static fields. That is how the C++ harness proves the handler actually ran
 * (counter) and what it saw (target method descriptor).</p>
 */
public final class Counter {
    /** Number of times the mixin @Inject handler executed. */
    public static int mixinCalls;

    /** "methodName + descriptor" recorded by the handler from CallbackInfo. */
    public static String lastTargetMethod = "";

    private Counter() {
    }
}
