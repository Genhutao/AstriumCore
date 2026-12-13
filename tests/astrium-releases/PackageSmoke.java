package coexistence;

import astrium.AstriumAgent;
import astrium.ClientVersion;

/** Exercise real premain auto-selection without loading Minecraft or opening a display. */
public final class PackageSmoke {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals(System.getProperty("java.specification.version"))) {
            throw new AssertionError("wrong JVM: " + System.getProperty("java.version"));
        }
        if (System.getProperty("astrium.minecraft.version") != null) {
            throw new AssertionError("must test automatic archive detection");
        }
        ClientVersion active = ClientVersion.current();
        if (!args[1].equals(active.id()) || !active.supports(ClientVersion.Feature.CLIENT_START)
                || !active.supports(ClientVersion.Feature.CLIENT_TICK)) {
            throw new AssertionError("premain did not auto-select compatible hooks: " + active.id());
        }
        ClassLoader loader = AstriumAgent.class.getClassLoader();
        Class<?> privateAsm = Class.forName("astrium.internal.asm.ClassReader", true, loader);
        if (privateAsm.getClassLoader() != loader || !privateAsm.getProtectionDomain().getCodeSource().getLocation()
                .equals(AstriumAgent.class.getProtectionDomain().getCodeSource().getLocation())) {
            throw new AssertionError("private ASM did not come from the agent archive");
        }
        System.out.println("PASS real premain on Java " + System.getProperty("java.version")
                + " detected " + active.id() + " and loaded private ASM");
    }
}
