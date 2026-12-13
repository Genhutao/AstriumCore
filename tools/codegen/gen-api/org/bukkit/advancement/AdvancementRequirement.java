package org.bukkit.advancement;

public interface AdvancementRequirement {
    java.util.List<java.lang.String> getRequiredCriteria();
    boolean isStrict();
}
