package io.papermc.paper.datacomponent.item;

public interface JukeboxPlayable {
    static io.papermc.paper.datacomponent.item.JukeboxPlayable.Builder jukeboxPlayable(org.bukkit.JukeboxSong p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.JukeboxSong jukeboxSong();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.JukeboxPlayable> {
        io.papermc.paper.datacomponent.item.JukeboxPlayable.Builder jukeboxSong(org.bukkit.JukeboxSong p0);
    }
}
