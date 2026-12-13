package io.papermc.paper.command.brigadier.argument;

public interface SignedMessageResolver {
    java.lang.String content();
    java.util.concurrent.CompletableFuture<net.kyori.adventure.chat.SignedMessage> resolveSignedMessage(java.lang.String p0, com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack> p1) throws com.mojang.brigadier.exceptions.CommandSyntaxException;
}
