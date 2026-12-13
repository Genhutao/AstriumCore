package io.papermc.paper.plugin.bootstrap;

public interface PluginProviderContext {
    io.papermc.paper.plugin.configuration.PluginMeta getConfiguration();
    java.nio.file.Path getDataDirectory();
    net.kyori.adventure.text.logger.slf4j.ComponentLogger getLogger();
    java.nio.file.Path getPluginSource();
}
