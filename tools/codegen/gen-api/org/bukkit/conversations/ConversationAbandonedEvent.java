package org.bukkit.conversations;

public class ConversationAbandonedEvent extends java.util.EventObject {
    private org.bukkit.conversations.ConversationContext context = null;
    private org.bukkit.conversations.ConversationCanceller canceller = null;
    public ConversationAbandonedEvent() throws java.lang.Throwable { super((java.lang.Object) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationCanceller getCanceller() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationContext getContext() { throw new UnsupportedOperationException("stub"); }
    public boolean gracefulExit() { throw new UnsupportedOperationException("stub"); }
}
