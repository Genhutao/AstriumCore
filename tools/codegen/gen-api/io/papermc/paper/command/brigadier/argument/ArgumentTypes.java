package io.papermc.paper.command.brigadier.argument;

public final class ArgumentTypes {
    public ArgumentTypes() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver> entity() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver> entities() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver> player() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver> players() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver> playerProfiles() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.BlockPositionResolver> blockPosition() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.ColumnBlockPositionResolver> columnBlockPosition() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate> blockInWorldPredicate() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.FinePositionResolver> finePosition() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.FinePositionResolver> finePosition(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.ColumnFinePositionResolver> columnFinePosition() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.ColumnFinePositionResolver> columnFinePosition(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.RotationResolver> rotation() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.resolvers.AngleResolver> angle() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.AxisSet> axes() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.BlockState> blockState() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.inventory.ItemStack> itemStack() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.predicate.ItemStackPredicate> itemPredicate() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.NamedTextColor> namedColor() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.TextColor> hexColor() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.Component> component() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.text.format.Style> style() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.SignedMessageResolver> signedMessage() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.scoreboard.DisplaySlot> scoreboardDisplaySlot() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.NamespacedKey> namespacedKey() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<net.kyori.adventure.key.Key> key() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.range.IntegerRangeProvider> integerRange() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.command.brigadier.argument.range.DoubleRangeProvider> doubleRange() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.World> world() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.GameMode> gameMode() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.HeightMap> heightMap() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<java.util.UUID> uuid() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.scoreboard.Criteria> objectiveCriteria() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.entity.LookAnchor> entityAnchor() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<java.lang.Integer> time() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<java.lang.Integer> time(int p0) { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.structure.Mirror> templateMirror() { throw new UnsupportedOperationException("stub"); }
    public static com.mojang.brigadier.arguments.ArgumentType<org.bukkit.block.structure.StructureRotation> templateRotation() { throw new UnsupportedOperationException("stub"); }
    public static <T extends java.lang.Object> com.mojang.brigadier.arguments.ArgumentType<T> resource(io.papermc.paper.registry.RegistryKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    public static <T extends java.lang.Object> com.mojang.brigadier.arguments.ArgumentType<io.papermc.paper.registry.TypedKey<T>> resourceKey(io.papermc.paper.registry.RegistryKey<T> p0) { throw new UnsupportedOperationException("stub"); }
}
