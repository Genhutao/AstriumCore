package io.papermc.paper.datacomponent.item;

public interface WritableBookContent {
    static io.papermc.paper.datacomponent.item.WritableBookContent.Builder writeableBookContent() { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.text.Filtered<java.lang.String>> pages();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.WritableBookContent> {
        io.papermc.paper.datacomponent.item.WritableBookContent.Builder addPage(java.lang.String p0);
        io.papermc.paper.datacomponent.item.WritableBookContent.Builder addPages(java.util.List<java.lang.String> p0);
        io.papermc.paper.datacomponent.item.WritableBookContent.Builder addFilteredPage(io.papermc.paper.text.Filtered<java.lang.String> p0);
        io.papermc.paper.datacomponent.item.WritableBookContent.Builder addFilteredPages(java.util.List<io.papermc.paper.text.Filtered<java.lang.String>> p0);
    }
}
