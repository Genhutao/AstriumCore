package org.bukkit.help;

public abstract class HelpTopic {
    protected java.lang.String name = null;
    protected java.lang.String shortText = null;
    protected java.lang.String fullText = null;
    protected java.lang.String amendedPermission = null;
    public HelpTopic() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public boolean canSee(org.bukkit.command.CommandSender p0) { throw new UnsupportedOperationException("stub"); }
    public void amendCanSee(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getShortText() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getFullText(org.bukkit.command.CommandSender p0) { throw new UnsupportedOperationException("stub"); }
    public void amendTopic(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    protected java.lang.String applyAmendment(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
}
