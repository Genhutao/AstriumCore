package forgefixture;

import net.minecraftforge.fml.common.Mod;

/** A genuine Forge JavaFML mod, constructed by the official loader. */
@Mod("astrium_forge_probe")
public final class ForgeFixture {
    public ForgeFixture() {
        Module module = ForgeFixture.class.getModule();
        if (!module.isNamed()) throw new AssertionError("Fixture did not enter the Forge GAME module layer");
        System.setProperty("forgeprobe.forge.constructed", "true");
        System.out.println("FORGE_FIXTURE constructed module=" + module.getName() + " loader=" + getClass().getClassLoader());
    }
}
