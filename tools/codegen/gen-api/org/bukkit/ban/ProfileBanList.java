package org.bukkit.ban;

public interface ProfileBanList extends org.bukkit.BanList<com.destroystokyo.paper.profile.PlayerProfile> {
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E addBan(org.bukkit.profile.PlayerProfile p0, java.lang.String p1, java.util.Date p2, java.lang.String p3);
    org.bukkit.BanEntry<com.destroystokyo.paper.profile.PlayerProfile> addBan(com.destroystokyo.paper.profile.PlayerProfile p0, java.lang.String p1, java.util.Date p2, java.lang.String p3);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E getBanEntry(org.bukkit.profile.PlayerProfile p0);
    boolean isBanned(org.bukkit.profile.PlayerProfile p0);
    void pardon(org.bukkit.profile.PlayerProfile p0);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E addBan(org.bukkit.profile.PlayerProfile p0, java.lang.String p1, java.time.Instant p2, java.lang.String p3);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E addBan(org.bukkit.profile.PlayerProfile p0, java.lang.String p1, java.time.Duration p2, java.lang.String p3);
}
