package io.papermc.paper.command.brigadier;

public interface Commands extends io.papermc.paper.plugin.lifecycle.event.registrar.Registrar {
    static com.mojang.brigadier.builder.LiteralArgumentBuilder<io.papermc.paper.command.brigadier.CommandSourceStack> literal(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> com.mojang.brigadier.builder.RequiredArgumentBuilder<io.papermc.paper.command.brigadier.CommandSourceStack, T> argument(java.lang.String p0, com.mojang.brigadier.arguments.ArgumentType<T> p1) { throw new UnsupportedOperationException("stub"); }
    static java.util.function.Predicate<io.papermc.paper.command.brigadier.CommandSourceStack> restricted(java.util.function.Predicate<io.papermc.paper.command.brigadier.CommandSourceStack> p0) { throw new UnsupportedOperationException("stub"); }
    com.mojang.brigadier.CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> getDispatcher();
    default java.util.Set<java.lang.String> register(com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.Set<java.lang.String> register(com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.Set<java.lang.String> register(com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p0, java.util.Collection<java.lang.String> p1) { throw new UnsupportedOperationException("stub"); }
    java.util.Set<java.lang.String> register(com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p0, java.lang.String p1, java.util.Collection<java.lang.String> p2);
    java.util.Set<java.lang.String> register(io.papermc.paper.plugin.configuration.PluginMeta p0, com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p1, java.lang.String p2, java.util.Collection<java.lang.String> p3);
    java.util.Set<java.lang.String> registerWithFlags(io.papermc.paper.plugin.configuration.PluginMeta p0, com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> p1, java.lang.String p2, java.util.Collection<java.lang.String> p3, java.util.Set<io.papermc.paper.command.brigadier.CommandRegistrationFlag> p4);
    default java.util.Set<java.lang.String> register(java.lang.String p0, io.papermc.paper.command.brigadier.BasicCommand p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.Set<java.lang.String> register(java.lang.String p0, java.lang.String p1, io.papermc.paper.command.brigadier.BasicCommand p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Set<java.lang.String> register(java.lang.String p0, java.util.Collection<java.lang.String> p1, io.papermc.paper.command.brigadier.BasicCommand p2) { throw new UnsupportedOperationException("stub"); }
    java.util.Set<java.lang.String> register(java.lang.String p0, java.lang.String p1, java.util.Collection<java.lang.String> p2, io.papermc.paper.command.brigadier.BasicCommand p3);
    java.util.Set<java.lang.String> register(io.papermc.paper.plugin.configuration.PluginMeta p0, java.lang.String p1, java.lang.String p2, java.util.Collection<java.lang.String> p3, io.papermc.paper.command.brigadier.BasicCommand p4);
}
