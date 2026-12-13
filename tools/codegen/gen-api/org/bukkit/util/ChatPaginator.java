package org.bukkit.util;

public class ChatPaginator {
    public static final int GUARANTEED_NO_WRAP_CHAT_PAGE_WIDTH = 55;
    public static final int AVERAGE_CHAT_PAGE_WIDTH = 65;
    public static final int UNBOUNDED_PAGE_WIDTH = 2147483647;
    public static final int OPEN_CHAT_PAGE_HEIGHT = 20;
    public static final int CLOSED_CHAT_PAGE_HEIGHT = 10;
    public static final int UNBOUNDED_PAGE_HEIGHT = 2147483647;
    public ChatPaginator() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.util.ChatPaginator.ChatPage paginate(java.lang.String p0, int p1) { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.util.ChatPaginator.ChatPage paginate(java.lang.String p0, int p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public static java.lang.String[] wordWrap(java.lang.String p0, int p1) { throw new UnsupportedOperationException("stub"); }
    public static class ChatPage {
        private java.lang.String[] lines = null;
        private int pageNumber = 0;
        private int totalPages = 0;
        public ChatPage() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public int getPageNumber() { throw new UnsupportedOperationException("stub"); }
        public int getTotalPages() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String[] getLines() { throw new UnsupportedOperationException("stub"); }
    }
}
