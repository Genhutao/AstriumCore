package io.papermc.paper.configuration;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import org.astrium.probe.BlockDataChecks;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/** Run with BlockDataChecks and a local Paper 1.21.11 installation, never AstriumCore classes. */
public final class BlockDataApiFixture {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected two new TSV paths");
        Path output = Path.of(args[0]).toAbsolutePath().normalize();
        Path behavior = Path.of(args[1]).toAbsolutePath().normalize();
        if (Files.exists(output) || Files.exists(behavior) || behavior.equals(output)) {
            throw new IllegalArgumentException("Use distinct new TSV paths");
        }
        bootstrap();
        verifyPropertyDomains();
        var tools = tools();
        var tested = new java.util.HashSet<String>();
        try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
             var facts = Files.newBufferedWriter(behavior, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            for (var state : Block.BLOCK_STATE_REGISTRY) {
                var data = CraftBlockData.fromData(state);
                String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                int id = Block.getId(state);
                writer.write(id + "\t" + name + "\t" + BlockDataChecks.type(data) + "\t"
                        + data.getAsString() + "\t" + BlockDataChecks.properties(data) + "\n");
                var defaults = CraftBlockData.fromData(state.getBlock().defaultBlockState());
                facts.write(BlockDataChecks.behavior(id, data, defaults,
                        copy -> Block.getId(((CraftBlockData) copy).getState())) + "\t"
                        + (tested.add(name) ? BlockDataChecks.mining(data, tools) : "") + "\n");
            }
        }
    }

    public static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        // A few block transformations consult defaults normally installed by a running server.
        // This process uses a disposable configuration and never reads or writes a live server.
        var config = new GlobalConfiguration();
        config.unsupportedSettings = config.new UnsupportedSettings();
        config.blockUpdates = config.new BlockUpdates();
        GlobalConfiguration.set(config);
        org.bukkit.craftbukkit.CraftRegistry.setMinecraftRegistry(
                net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        // Bootstrap alone does not resolve mineable/... and incorrect_for_... tags.
        var pack = net.minecraft.server.packs.repository.ServerPacksSource.createVanillaPackSource();
        try (var resources = new net.minecraft.server.packs.resources.MultiPackResourceManager(
                net.minecraft.server.packs.PackType.SERVER_DATA, java.util.List.of(pack))) {
            var tags = net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(resources,
                    org.bukkit.craftbukkit.CraftRegistry.getMinecraftRegistry());
            for (var pending : tags) pending.apply();
        }
    }

    /** Cross-check the runtime's name-and-complete-domain copyTo rule against every material pair. */
    private static void verifyPropertyDomains() {
        var domains = new java.util.IdentityHashMap<
                net.minecraft.world.level.block.state.properties.Property<?>, java.util.Set<String>>();
        for (var source : BuiltInRegistries.BLOCK) {
            for (var property : source.getStateDefinition().getProperties()) {
                domains.computeIfAbsent(property, key -> key.getPossibleValues().stream()
                        .map(Object::toString).collect(java.util.stream.Collectors.toUnmodifiableSet()));
            }
        }
        int properties = 0, shared = 0;
        for (var source : BuiltInRegistries.BLOCK) {
            for (var property : source.getStateDefinition().getProperties()) {
                ++properties;
                for (var target : BuiltInRegistries.BLOCK) {
                    var other = target.getStateDefinition().getProperty(property.getName());
                    boolean compatible = target.defaultBlockState().hasProperty(property);
                    if (compatible != domains.get(property).equals(domains.get(other))) {
                        throw new IllegalStateException("Property conflict between " + source + " and " + target
                                + " for " + property.getName());
                    }
                    if (compatible) ++shared;
                }
            }
        }
        if (properties != 1984 || shared != 314300) {
            throw new IllegalStateException("Unexpected 774 property counts " + properties + " / " + shared);
        }
    }

    private static org.bukkit.inventory.ItemStack[] tools() {
        var keys = BlockDataChecks.toolKeys();
        var expected = new java.util.HashSet<>(java.util.List.of(keys));
        expected.remove("air");
        expected.remove("apple");
        for (var item : BuiltInRegistries.ITEM) {
            if (item.components().has(net.minecraft.core.component.DataComponents.TOOL)
                    && !expected.remove(BuiltInRegistries.ITEM.getKey(item).getPath())) {
                throw new IllegalArgumentException("Unlisted vanilla tool " + item);
            }
        }
        if (!expected.isEmpty()) throw new IllegalArgumentException("Expected vanilla tools " + expected);
        var tools = new org.bukkit.inventory.ItemStack[keys.length];
        for (int i = 0; i < keys.length; i++) {
            var id = net.minecraft.resources.Identifier.withDefaultNamespace(keys[i]);
            var stack = new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.getValue(id));
            tools[i] = org.bukkit.craftbukkit.inventory.CraftItemStack.asCraftMirror(stack);
        }
        var stone = CraftBlockData.fromData(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        var pick = tools[java.util.List.of(keys).indexOf("diamond_pickaxe")];
        if (!stone.isPreferredTool(pick) || stone.getDestroySpeed(pick) != 8.0f) {
            throw new IllegalStateException("The built-in mining tags are unavailable");
        }
        return tools;
    }
}
