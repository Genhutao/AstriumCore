package io.papermc.paper.command.brigadier.argument.resolvers;

public interface ArgumentResolver<T extends java.lang.Object> {
    T resolve(io.papermc.paper.command.brigadier.CommandSourceStack p0) throws com.mojang.brigadier.exceptions.CommandSyntaxException;
}
