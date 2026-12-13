package io.papermc.paper.datacomponent.item;

public interface MapDecorations {
    static io.papermc.paper.datacomponent.item.MapDecorations mapDecorations(java.util.Map<java.lang.String, io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.MapDecorations.Builder mapDecorations() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry decorationEntry(org.bukkit.map.MapCursor.Type p0, double p1, double p2, float p3) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry decoration(java.lang.String p0);
    java.util.Map<java.lang.String, io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry> decorations();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.MapDecorations> {
        io.papermc.paper.datacomponent.item.MapDecorations.Builder put(java.lang.String p0, io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry p1);
        io.papermc.paper.datacomponent.item.MapDecorations.Builder putAll(java.util.Map<java.lang.String, io.papermc.paper.datacomponent.item.MapDecorations.DecorationEntry> p0);
    }
    public interface DecorationEntry {
        org.bukkit.map.MapCursor.Type type();
        double x();
        double z();
        float rotation();
    }
}
