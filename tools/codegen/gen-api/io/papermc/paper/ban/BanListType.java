package io.papermc.paper.ban;

public interface BanListType<T extends java.lang.Object> {
    io.papermc.paper.ban.BanListType<org.bukkit.ban.IpBanList> IP = null;
    io.papermc.paper.ban.BanListType<org.bukkit.ban.ProfileBanList> PROFILE = null;
    java.lang.Class<T> typeClass();
}
