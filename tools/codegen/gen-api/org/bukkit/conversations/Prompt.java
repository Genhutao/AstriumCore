package org.bukkit.conversations;

public interface Prompt extends java.lang.Cloneable {
    org.bukkit.conversations.Prompt END_OF_CONVERSATION = null;
    java.lang.String getPromptText(org.bukkit.conversations.ConversationContext p0);
    boolean blocksForInput(org.bukkit.conversations.ConversationContext p0);
    org.bukkit.conversations.Prompt acceptInput(org.bukkit.conversations.ConversationContext p0, java.lang.String p1);
}
