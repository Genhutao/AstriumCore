package io.papermc.paper.chat;

public interface ChatRenderer {
    net.kyori.adventure.text.Component render(org.bukkit.entity.Player p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.text.Component p2, net.kyori.adventure.audience.Audience p3);
    static io.papermc.paper.chat.ChatRenderer defaultRenderer() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.chat.ChatRenderer viewerUnaware(io.papermc.paper.chat.ChatRenderer.ViewerUnaware p0) { throw new UnsupportedOperationException("stub"); }
    public interface ViewerUnaware {
        net.kyori.adventure.text.Component render(org.bukkit.entity.Player p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.text.Component p2);
    }
    public interface Default extends io.papermc.paper.chat.ChatRenderer, io.papermc.paper.chat.ChatRenderer.ViewerUnaware {
    }
}
