package org.bukkit;

public interface ServerLinks {
    org.bukkit.ServerLinks.ServerLink getLink(org.bukkit.ServerLinks.Type p0);
    java.util.List<org.bukkit.ServerLinks.ServerLink> getLinks();
    org.bukkit.ServerLinks.ServerLink setLink(org.bukkit.ServerLinks.Type p0, java.net.URI p1);
    org.bukkit.ServerLinks.ServerLink addLink(org.bukkit.ServerLinks.Type p0, java.net.URI p1);
    org.bukkit.ServerLinks.ServerLink addLink(net.kyori.adventure.text.Component p0, java.net.URI p1);
    org.bukkit.ServerLinks.ServerLink addLink(java.lang.String p0, java.net.URI p1);
    boolean removeLink(org.bukkit.ServerLinks.ServerLink p0);
    org.bukkit.ServerLinks copy();
    enum Type {
        REPORT_BUG, COMMUNITY_GUIDELINES, SUPPORT, STATUS, FEEDBACK, COMMUNITY, WEBSITE, FORUMS, NEWS, ANNOUNCEMENTS;
    }
    public interface ServerLink {
        org.bukkit.ServerLinks.Type getType();
        net.kyori.adventure.text.Component displayName();
        java.lang.String getDisplayName();
        java.net.URI getUrl();
    }
}
