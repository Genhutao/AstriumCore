package io.papermc.paper.datacomponent.item;

public interface ResolvableProfile extends net.kyori.adventure.text.object.PlayerHeadObjectContents.SkinSource {
    static io.papermc.paper.datacomponent.item.ResolvableProfile resolvableProfile(com.destroystokyo.paper.profile.PlayerProfile p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ResolvableProfile.Builder resolvableProfile() { throw new UnsupportedOperationException("stub"); }
    java.util.UUID uuid();
    java.lang.String name();
    java.util.Collection<com.destroystokyo.paper.profile.ProfileProperty> properties();
    boolean dynamic();
    java.util.concurrent.CompletableFuture<com.destroystokyo.paper.profile.PlayerProfile> resolve();
    io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatch skinPatch();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ResolvableProfile> {
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder name(java.lang.String p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder uuid(java.util.UUID p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder addProperty(com.destroystokyo.paper.profile.ProfileProperty p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder addProperties(java.util.Collection<com.destroystokyo.paper.profile.ProfileProperty> p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder skinPatch(io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatch p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.Builder skinPatch(java.util.function.Consumer<io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder> p0);
    }
    public interface SkinPatchBuilder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatch> {
        io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder body(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder cape(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder elytra(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder model(org.bukkit.profile.PlayerTextures.SkinModel p0);
    }
    public interface SkinPatch {
        static io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatch empty() { throw new UnsupportedOperationException("stub"); }
        static io.papermc.paper.datacomponent.item.ResolvableProfile.SkinPatchBuilder skinPatch() { throw new UnsupportedOperationException("stub"); }
        net.kyori.adventure.key.Key body();
        net.kyori.adventure.key.Key cape();
        net.kyori.adventure.key.Key elytra();
        org.bukkit.profile.PlayerTextures.SkinModel model();
        default boolean isEmpty() { throw new UnsupportedOperationException("stub"); }
    }
}
