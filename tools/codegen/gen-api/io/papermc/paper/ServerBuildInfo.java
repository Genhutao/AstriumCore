package io.papermc.paper;

public interface ServerBuildInfo {
    net.kyori.adventure.key.Key BRAND_PAPER_ID = null;
    static io.papermc.paper.ServerBuildInfo buildInfo() { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.key.Key brandId();
    boolean isBrandCompatible(net.kyori.adventure.key.Key p0);
    java.lang.String brandName();
    java.lang.String minecraftVersionId();
    java.lang.String minecraftVersionName();
    java.util.OptionalInt buildNumber();
    java.time.Instant buildTime();
    java.util.Optional<java.lang.String> gitBranch();
    java.util.Optional<java.lang.String> gitCommit();
    java.lang.String asString(io.papermc.paper.ServerBuildInfo.StringRepresentation p0);
    enum StringRepresentation {
        VERSION_SIMPLE, VERSION_FULL;
    }
}
