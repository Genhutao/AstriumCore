package io.papermc.paper.datapack;

public interface DatapackSource {
    io.papermc.paper.datapack.DatapackSource DEFAULT = null;
    io.papermc.paper.datapack.DatapackSource BUILT_IN = null;
    io.papermc.paper.datapack.DatapackSource FEATURE = null;
    io.papermc.paper.datapack.DatapackSource WORLD = null;
    io.papermc.paper.datapack.DatapackSource SERVER = null;
    io.papermc.paper.datapack.DatapackSource PLUGIN = null;
    static io.papermc.paper.datapack.DatapackSource create(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
}
