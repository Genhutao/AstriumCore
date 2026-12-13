package io.papermc.paper.raytracing;

public interface PositionedRayTraceConfigurationBuilder {
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder start(org.bukkit.Location p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder direction(org.bukkit.util.Vector p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder maxDistance(double p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder fluidCollisionMode(org.bukkit.FluidCollisionMode p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder blockCollisionMode(io.papermc.paper.raytracing.BlockCollisionMode p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder ignorePassableBlocks(boolean p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder raySize(double p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder entityFilter(java.util.function.Predicate<? super org.bukkit.entity.Entity> p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder blockFilter(java.util.function.Predicate<? super org.bukkit.block.Block> p0);
    io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder targets(io.papermc.paper.raytracing.RayTraceTarget p0, io.papermc.paper.raytracing.RayTraceTarget[] p1);
}
