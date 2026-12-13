package io.papermc.paper.command.brigadier;

public interface MessageComponentSerializer extends net.kyori.adventure.text.serializer.ComponentSerializer<net.kyori.adventure.text.Component, net.kyori.adventure.text.Component, com.mojang.brigadier.Message> {
    static io.papermc.paper.command.brigadier.MessageComponentSerializer message() { throw new UnsupportedOperationException("stub"); }
}
