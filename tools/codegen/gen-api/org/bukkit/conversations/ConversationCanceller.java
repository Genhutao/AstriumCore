package org.bukkit.conversations;

public interface ConversationCanceller extends java.lang.Cloneable {
    void setConversation(org.bukkit.conversations.Conversation p0);
    boolean cancelBasedOnInput(org.bukkit.conversations.ConversationContext p0, java.lang.String p1);
    org.bukkit.conversations.ConversationCanceller clone();
}
