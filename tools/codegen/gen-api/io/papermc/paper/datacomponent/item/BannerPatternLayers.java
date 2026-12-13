package io.papermc.paper.datacomponent.item;

public interface BannerPatternLayers {
    static io.papermc.paper.datacomponent.item.BannerPatternLayers bannerPatternLayers(java.util.List<org.bukkit.block.banner.Pattern> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.BannerPatternLayers.Builder bannerPatternLayers() { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.block.banner.Pattern> patterns();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.BannerPatternLayers> {
        io.papermc.paper.datacomponent.item.BannerPatternLayers.Builder add(org.bukkit.block.banner.Pattern p0);
        io.papermc.paper.datacomponent.item.BannerPatternLayers.Builder addAll(java.util.List<org.bukkit.block.banner.Pattern> p0);
    }
}
