package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.BookContents;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;

public interface WrittenBookContent {
    static Builder writtenBookContent(String title, String author) {
        return writtenBookContent(Filtered.of(title, null), author);
    }

    static Builder writtenBookContent(Filtered<String> initialTitle, String initialAuthor) {
        return new Builder() {
            private final List<Filtered<Component>> pages = new ArrayList<>();
            private Filtered<String> title = initialTitle;
            private String author = initialAuthor;
            private int generation;
            private boolean resolved;

            @Override public Builder title(String value) { return filteredTitle(Filtered.of(value, null)); }
            @Override public Builder filteredTitle(Filtered<String> value) { title = value; return this; }
            @Override public Builder author(String value) { author = value; return this; }
            @Override public Builder generation(int value) { generation = value; return this; }
            @Override public Builder resolved(boolean value) { resolved = value; return this; }
            @Override public Builder addPage(ComponentLike value) { return addFilteredPage(Filtered.of(value, null)); }
            @Override public Builder addPages(List<? extends ComponentLike> values) {
                values.forEach(this::addPage);
                return this;
            }
            @Override public Builder addFilteredPage(Filtered<? extends ComponentLike> value) {
                pages.add(Filtered.of(value.raw().asComponent(), ComponentLike.unbox(value.filtered())));
                return this;
            }
            @Override public Builder addFilteredPages(List<Filtered<? extends ComponentLike>> values) {
                values.forEach(this::addFilteredPage);
                return this;
            }
            @Override public WrittenBookContent build() {
                return new BookContents.Signed(title, author, generation, pages, resolved);
            }
        };
    }

    Filtered<String> title();
    String author();
    int generation();
    List<Filtered<Component>> pages();
    boolean resolved();

    interface Builder extends DataComponentBuilder<WrittenBookContent> {
        Builder title(String title);
        Builder filteredTitle(Filtered<String> title);
        Builder author(String author);
        Builder generation(int generation);
        Builder resolved(boolean resolved);
        Builder addPage(ComponentLike page);
        Builder addPages(List<? extends ComponentLike> pages);
        Builder addFilteredPage(Filtered<? extends ComponentLike> page);
        Builder addFilteredPages(List<Filtered<? extends ComponentLike>> pages);
    }
}
