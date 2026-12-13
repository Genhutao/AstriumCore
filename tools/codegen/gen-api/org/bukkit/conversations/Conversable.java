package org.bukkit.conversations;

public interface Conversable {
    boolean isConversing();
    void acceptConversationInput(java.lang.String p0);
    boolean beginConversation(org.bukkit.conversations.Conversation p0);
    void abandonConversation(org.bukkit.conversations.Conversation p0);
    void abandonConversation(org.bukkit.conversations.Conversation p0, org.bukkit.conversations.ConversationAbandonedEvent p1);
    void sendRawMessage(java.lang.String p0);
    void sendRawMessage(java.util.UUID p0, java.lang.String p1);
}
