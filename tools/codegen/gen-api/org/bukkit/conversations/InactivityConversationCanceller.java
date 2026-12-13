package org.bukkit.conversations;

public class InactivityConversationCanceller implements org.bukkit.conversations.ConversationCanceller {
    protected org.bukkit.plugin.Plugin plugin = null;
    protected int timeoutSeconds = 0;
    protected org.bukkit.conversations.Conversation conversation = null;
    private int taskId = 0;
    public InactivityConversationCanceller() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void setConversation(org.bukkit.conversations.Conversation p0) { throw new UnsupportedOperationException("stub"); }
    public boolean cancelBasedOnInput(org.bukkit.conversations.ConversationContext p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationCanceller clone() { throw new UnsupportedOperationException("stub"); }
    private void startTimer() { throw new UnsupportedOperationException("stub"); }
    private void stopTimer() { throw new UnsupportedOperationException("stub"); }
    protected void cancelling(org.bukkit.conversations.Conversation p0) { throw new UnsupportedOperationException("stub"); }
}
