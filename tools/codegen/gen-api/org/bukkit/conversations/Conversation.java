package org.bukkit.conversations;

public class Conversation {
    private org.bukkit.conversations.Prompt firstPrompt = null;
    private boolean abandoned = false;
    protected org.bukkit.conversations.Prompt currentPrompt = null;
    protected org.bukkit.conversations.ConversationContext context = null;
    protected boolean modal = false;
    protected boolean localEchoEnabled = false;
    protected org.bukkit.conversations.ConversationPrefix prefix = null;
    protected java.util.List<org.bukkit.conversations.ConversationCanceller> cancellers = null;
    protected java.util.List<org.bukkit.conversations.ConversationAbandonedListener> abandonedListeners = null;
    public Conversation() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.Conversable getForWhom() { throw new UnsupportedOperationException("stub"); }
    public boolean isModal() { throw new UnsupportedOperationException("stub"); }
    void setModal(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isLocalEchoEnabled() { throw new UnsupportedOperationException("stub"); }
    public void setLocalEchoEnabled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationPrefix getPrefix() { throw new UnsupportedOperationException("stub"); }
    void setPrefix(org.bukkit.conversations.ConversationPrefix p0) { throw new UnsupportedOperationException("stub"); }
    void addConversationCanceller(org.bukkit.conversations.ConversationCanceller p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.conversations.ConversationCanceller> getCancellers() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationContext getContext() { throw new UnsupportedOperationException("stub"); }
    public void begin() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.Conversation.ConversationState getState() { throw new UnsupportedOperationException("stub"); }
    public void acceptInput(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void addConversationAbandonedListener(org.bukkit.conversations.ConversationAbandonedListener p0) { throw new UnsupportedOperationException("stub"); }
    public synchronized void removeConversationAbandonedListener(org.bukkit.conversations.ConversationAbandonedListener p0) { throw new UnsupportedOperationException("stub"); }
    public void abandon() { throw new UnsupportedOperationException("stub"); }
    public synchronized void abandon(org.bukkit.conversations.ConversationAbandonedEvent p0) { throw new UnsupportedOperationException("stub"); }
    public void outputNextPrompt() { throw new UnsupportedOperationException("stub"); }
    public static enum ConversationState {
        UNSTARTED, STARTED, ABANDONED;
    }
}
