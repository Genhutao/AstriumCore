package org.bukkit;

public interface ChunkSnapshot {
    int getX();
    int getZ();
    java.lang.String getWorldName();
    org.bukkit.Material getBlockType(int p0, int p1, int p2);
    org.bukkit.block.data.BlockData getBlockData(int p0, int p1, int p2);
    int getData(int p0, int p1, int p2);
    int getBlockSkyLight(int p0, int p1, int p2);
    int getBlockEmittedLight(int p0, int p1, int p2);
    int getHighestBlockYAt(int p0, int p1);
    org.bukkit.block.Biome getBiome(int p0, int p1);
    org.bukkit.block.Biome getBiome(int p0, int p1, int p2);
    double getRawBiomeTemperature(int p0, int p1);
    double getRawBiomeTemperature(int p0, int p1, int p2);
    long getCaptureFullTime();
    boolean isSectionEmpty(int p0);
    boolean contains(org.bukkit.block.data.BlockData p0);
    boolean contains(org.bukkit.block.Biome p0);
}
