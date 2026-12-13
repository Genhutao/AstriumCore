package coexistence;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/** A local loader fixture with no Minecraft class or namespace dependencies. */
public final class FabricPreLaunchFixture implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        if (Thread.currentThread().getContextClassLoader() != getClass().getClassLoader()) {
            throw new IllegalStateException("Fabric did not set the Knot context loader");
        }
        System.setProperty("coexistence.fabric.prelaunch", "true");
        System.out.println("[fixture] Fabric preLaunch ran in " + getClass().getClassLoader());
    }
}
