package org.bukkit.conversations;

public class ConversationFactory {
    protected org.bukkit.plugin.Plugin plugin = null;
    protected boolean isModal = false;
    protected boolean localEchoEnabled = false;
    protected org.bukkit.conversations.ConversationPrefix prefix = null;
    protected org.bukkit.conversations.Prompt firstPrompt = null;
    protected java.util.Map<java.lang.Object, java.lang.Object> initialSessionData = null;
    protected java.lang.String playerOnlyMessage = null;
    protected java.util.List<org.bukkit.conversations.ConversationCanceller> cancellers = null;
    protected java.util.List<org.bukkit.conversations.ConversationAbandonedListener> abandonedListeners = null;
    public ConversationFactory() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withModality(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withLocalEcho(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withPrefix(org.bukkit.conversations.ConversationPrefix p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withTimeout(int p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withFirstPrompt(org.bukkit.conversations.Prompt p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withInitialSessionData(java.util.Map<java.lang.Object, java.lang.Object> p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withEscapeSequence(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory withConversationCanceller(org.bukkit.conversations.ConversationCanceller p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory thatExcludesNonPlayersWithMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.ConversationFactory addConversationAbandonedListener(org.bukkit.conversations.ConversationAbandonedListener p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.Conversation buildConversation(org.bukkit.conversations.Conversable p0) { throw new UnsupportedOperationException("stub"); }
    public class NotPlayerMessagePrompt extends org.bukkit.conversations.MessagePrompt {
        public NotPlayerMessagePrompt() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getPromptText(org.bukkit.conversations.ConversationContext p0) { throw new UnsupportedOperationException("stub"); }
        protected org.bukkit.conversations.Prompt getNextPrompt(org.bukkit.conversations.ConversationContext p0) { throw new UnsupportedOperationException("stub"); }
    }
}
