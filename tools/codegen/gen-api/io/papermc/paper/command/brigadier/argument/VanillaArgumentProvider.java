package io.papermc.paper.command.brigadier.argument;

public interface VanillaArgumentProvider {
    java.util.Optional<io.papermc.paper.command.brigadier.argument.VanillaArgumentProvider> PROVIDER = null;
    static io.papermc.paper.command.brigadier.argument.VanillaArgumentProvider provider() { throw new UnsupportedOperationException("stub"); }
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver> entity();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver> player();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver> entities();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver> players();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver> playerProfiles();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.BlockPositionResolver> blockPosition();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.ColumnBlockPositionResolver> columnBlockPosition();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.FinePositionResolver> finePosition(boolean p0);
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.ColumnFinePositionResolver> columnFinePosition(boolean p0);
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.RotationResolver> rotation();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.AngleResolver> angle();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.AxisSet> axes();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.BlockState> blockState();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate> blockInWorldPredicate();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.inventory.ItemStack> itemStack();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.predicate.ItemStackPredicate> itemStackPredicate();
    com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.NamedTextColor> namedColor();
    com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.TextColor> hexColor();
    com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.Component> component();
    com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.Style> style();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.SignedMessageResolver> signedMessage();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.scoreboard.DisplaySlot> scoreboardDisplaySlot();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.NamespacedKey> namespacedKey();
    com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.key.Key> key();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.range.IntegerRangeProvider> integerRange();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.range.DoubleRangeProvider> doubleRange();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.World> world();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.GameMode> gameMode();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.HeightMap> heightMap();
    com.mojang.brigadier.arguments.ArgumentType<java.util.UUID> uuid();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.scoreboard.Criteria> objectiveCriteria();
    com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.entity.LookAnchor> entityAnchor();
    com.mojang.brigadier.arguments.ArgumentType<java.lang.Integer> time(int p0);
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.structure.Mirror> templateMirror();
    com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.structure.StructureRotation> templateRotation();
    <T extends java.lang.Object> com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.registry.TypedKey<T>> resourceKey(io.papermc.paper.registry.RegistryKey<T> p0);
    <T extends java.lang.Object> com.mojang.brigadier.arguments.ArgumentType<T> resource(io.papermc.paper.registry.RegistryKey<T> p0);
}
