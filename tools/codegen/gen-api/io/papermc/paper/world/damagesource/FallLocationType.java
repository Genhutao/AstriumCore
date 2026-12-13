package io.papermc.paper.world.damagesource;

public interface FallLocationType extends net.kyori.adventure.translation.Translatable {
    io.papermc.paper.world.damagesource.FallLocationType GENERIC = null;
    io.papermc.paper.world.damagesource.FallLocationType LADDER = null;
    io.papermc.paper.world.damagesource.FallLocationType VINES = null;
    io.papermc.paper.world.damagesource.FallLocationType WEEPING_VINES = null;
    io.papermc.paper.world.damagesource.FallLocationType TWISTING_VINES = null;
    io.papermc.paper.world.damagesource.FallLocationType SCAFFOLDING = null;
    io.papermc.paper.world.damagesource.FallLocationType OTHER_CLIMBABLE = null;
    io.papermc.paper.world.damagesource.FallLocationType WATER = null;
    java.lang.String id();
    java.lang.String translationKey();
}
