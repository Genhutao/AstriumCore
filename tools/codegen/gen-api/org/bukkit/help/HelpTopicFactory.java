package org.bukkit.help;

public interface HelpTopicFactory<TCommand extends org.bukkit.command.Command> {
    org.bukkit.help.HelpTopic createTopic(TCommand p0);
}
