/** Exercises the tick transform with a minimal target and no mod JARs on the classpath. */
public final class SmokeMain {
    public static void main(String[] args) {
        System.out.println("smoke:main");
        if (Thread.currentThread().getContextClassLoader() != SmokeMain.class.getClassLoader()) {
            throw new AssertionError("premain must restore the original context class loader");
        }
        new gfj().x();
    }
}
