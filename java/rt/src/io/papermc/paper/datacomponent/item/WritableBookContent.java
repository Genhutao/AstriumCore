package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.BookContents;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import java.util.List;

public interface WritableBookContent {
    static Builder writeableBookContent() {
        return new Builder() {
            private final List<Filtered<String>> pages = new ArrayList<>();
            @Override public Builder addPage(String page) { return addFilteredPage(Filtered.of(page, null)); }
            @Override public Builder addPages(List<String> values) { values.forEach(this::addPage); return this; }
            @Override public Builder addFilteredPage(Filtered<String> page) { pages.add(page); return this; }
            @Override public Builder addFilteredPages(List<Filtered<String>> values) { pages.addAll(values); return this; }
            @Override public WritableBookContent build() { return new BookContents.Draft(pages); }
        };
    }

    List<Filtered<String>> pages();

    interface Builder extends DataComponentBuilder<WritableBookContent> {
        Builder addPage(String page);
        Builder addPages(List<String> pages);
        Builder addFilteredPage(Filtered<String> page);
        Builder addFilteredPages(List<Filtered<String>> pages);
    }
}
