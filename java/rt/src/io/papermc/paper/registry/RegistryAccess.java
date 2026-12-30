package io.papermc.paper.registry;

import com.mcchajian.rt.bukkit.McRegistries;
import org.bukkit.Keyed;
import org.bukkit.Registry;

public interface RegistryAccess {
    static RegistryAccess registryAccess() { return McRegistries.INSTANCE; }
    <T extends Keyed> Registry<T> getRegistry(Class<T> type);
    <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key);
}
