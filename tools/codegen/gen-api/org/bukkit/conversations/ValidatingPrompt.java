package org.bukkit.conversations;

public abstract class ValidatingPrompt implements org.bukkit.conversations.Prompt {
    public ValidatingPrompt() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.conversations.Prompt acceptInput(org.bukkit.conversations.ConversationContext p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public boolean blocksForInput(org.bukkit.conversations.ConversationContext p0) { throw new UnsupportedOperationException("stub"); }
    protected boolean isInputValid(org.bukkit.conversations.ConversationContext p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    protected org.bukkit.conversations.Prompt acceptValidatedInput(org.bukkit.conversations.ConversationContext p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    protected java.lang.String getFailedValidationText(org.bukkit.conversations.ConversationContext p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
}
