package org.bukkit.help;

public interface HelpMap {
    org.bukkit.help.HelpTopic getHelpTopic(java.lang.String p0);
    java.util.Collection<org.bukkit.help.HelpTopic> getHelpTopics();
    void addTopic(org.bukkit.help.HelpTopic p0);
    void clear();
    void registerHelpTopicFactory(java.lang.Class<?> p0, org.bukkit.help.HelpTopicFactory<?> p1);
    java.util.List<java.lang.String> getIgnoredPlugins();
}
