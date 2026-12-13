package io.papermc.paper.datacomponent.item;

public interface WrittenBookContent {
    static io.papermc.paper.datacomponent.item.WrittenBookContent.Builder writtenBookContent(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.WrittenBookContent.Builder writtenBookContent(io.papermc.paper.text.Filtered<java.lang.String> p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.text.Filtered<java.lang.String> title();
    java.lang.String author();
    int generation();
    java.util.List<io.papermc.paper.text.Filtered<net.kyori.adventure.text.Component>> pages();
    boolean resolved();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.WrittenBookContent> {
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder title(java.lang.String p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder filteredTitle(io.papermc.paper.text.Filtered<java.lang.String> p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder author(java.lang.String p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder generation(int p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder resolved(boolean p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder addPage(net.kyori.adventure.text.ComponentLike p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder addPages(java.util.List<? extends net.kyori.adventure.text.ComponentLike> p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder addFilteredPage(io.papermc.paper.text.Filtered<? extends net.kyori.adventure.text.ComponentLike> p0);
        io.papermc.paper.datacomponent.item.WrittenBookContent.Builder addFilteredPages(java.util.List<io.papermc.paper.text.Filtered<? extends net.kyori.adventure.text.ComponentLike>> p0);
    }
}
