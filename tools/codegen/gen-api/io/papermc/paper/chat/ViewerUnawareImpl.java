package io.papermc.paper.chat;

class ViewerUnawareImpl implements io.papermc.paper.chat.ChatRenderer, io.papermc.paper.chat.ChatRenderer.ViewerUnaware {
    private final io.papermc.paper.chat.ChatRenderer.ViewerUnaware unaware = null;
    private net.kyori.adventure.text.Component message = null;
    public ViewerUnawareImpl() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component render(org.bukkit.entity.Player p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.text.Component p2, net.kyori.adventure.audience.Audience p3) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component render(org.bukkit.entity.Player p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.text.Component p2) { throw new UnsupportedOperationException("stub"); }
    public static final class Default extends io.papermc.paper.chat.ViewerUnawareImpl implements io.papermc.paper.chat.ChatRenderer.Default {
        public Default() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    }
}
