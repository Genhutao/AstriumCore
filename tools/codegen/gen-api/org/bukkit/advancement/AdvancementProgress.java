package org.bukkit.advancement;

public interface AdvancementProgress {
    org.bukkit.advancement.Advancement getAdvancement();
    boolean isDone();
    boolean awardCriteria(java.lang.String p0);
    boolean revokeCriteria(java.lang.String p0);
    java.util.Date getDateAwarded(java.lang.String p0);
    java.util.Collection<java.lang.String> getRemainingCriteria();
    java.util.Collection<java.lang.String> getAwardedCriteria();
}
