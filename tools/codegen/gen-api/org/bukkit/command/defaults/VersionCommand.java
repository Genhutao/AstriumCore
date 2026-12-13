package org.bukkit.command.defaults;

public class VersionCommand extends org.bukkit.command.defaults.BukkitCommand {
    private com.destroystokyo.paper.util.VersionFetcher versionFetcher = null;
    private final java.util.concurrent.locks.ReentrantLock versionLock = null;
    private boolean hasVersion = false;
    private net.kyori.adventure.text.Component versionMessage = null;
    private final java.util.Set<org.bukkit.command.CommandSender> versionWaiters = null;
    private boolean versionTaskStarted = false;
    private long lastCheck = 0L;
    public VersionCommand() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private com.destroystokyo.paper.util.VersionFetcher getVersionFetcher() { throw new UnsupportedOperationException("stub"); }
    public boolean execute(org.bukkit.command.CommandSender p0, java.lang.String p1, java.lang.String[] p2) { throw new UnsupportedOperationException("stub"); }
    private void describeToSender(org.bukkit.plugin.Plugin p0, org.bukkit.command.CommandSender p1) { throw new UnsupportedOperationException("stub"); }
    private java.lang.String getNameList(java.util.List<java.lang.String> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<java.lang.String> tabComplete(org.bukkit.command.CommandSender p0, java.lang.String p1, java.lang.String[] p2) { throw new UnsupportedOperationException("stub"); }
    private void sendVersion(org.bukkit.command.CommandSender p0) { throw new UnsupportedOperationException("stub"); }
    private void obtainVersion() { throw new UnsupportedOperationException("stub"); }
    private void setVersionMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    private static int getDistance(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
}
