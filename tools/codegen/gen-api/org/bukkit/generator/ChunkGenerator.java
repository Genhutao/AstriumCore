package org.bukkit.generator;

public abstract class ChunkGenerator {
    public ChunkGenerator() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void generateNoise(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3, org.bukkit.generator.ChunkGenerator.ChunkData p4) { throw new UnsupportedOperationException("stub"); }
    public void generateSurface(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3, org.bukkit.generator.ChunkGenerator.ChunkData p4) { throw new UnsupportedOperationException("stub"); }
    public void generateBedrock(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3, org.bukkit.generator.ChunkGenerator.ChunkData p4) { throw new UnsupportedOperationException("stub"); }
    public void generateCaves(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3, org.bukkit.generator.ChunkGenerator.ChunkData p4) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.generator.BiomeProvider getDefaultBiomeProvider(org.bukkit.generator.WorldInfo p0) { throw new UnsupportedOperationException("stub"); }
    public int getBaseHeight(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3, org.bukkit.HeightMap p4) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.generator.ChunkGenerator.ChunkData generateChunkData(org.bukkit.World p0, java.util.Random p1, int p2, int p3, org.bukkit.generator.ChunkGenerator.BiomeGrid p4) { throw new UnsupportedOperationException("stub"); }
    protected final org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(org.bukkit.World p0) { throw new UnsupportedOperationException("stub"); }
    public boolean canSpawn(org.bukkit.World p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.generator.BlockPopulator> getDefaultPopulators(org.bukkit.World p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getFixedSpawnLocation(org.bukkit.World p0, java.util.Random p1) { throw new UnsupportedOperationException("stub"); }
    public boolean isParallelCapable() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateNoise() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateNoise(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateSurface() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateSurface(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateBedrock() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateCaves() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateCaves(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateDecorations() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateDecorations(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateMobs() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateMobs(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateStructures() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldGenerateStructures(org.bukkit.generator.WorldInfo p0, java.util.Random p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    public interface ChunkData {
        int getMinHeight();
        int getMaxHeight();
        org.bukkit.block.Biome getBiome(int p0, int p1, int p2);
        void setBlock(int p0, int p1, int p2, org.bukkit.Material p3);
        void setBlock(int p0, int p1, int p2, org.bukkit.material.MaterialData p3);
        void setBlock(int p0, int p1, int p2, org.bukkit.block.data.BlockData p3);
        void setRegion(int p0, int p1, int p2, int p3, int p4, int p5, org.bukkit.Material p6);
        void setRegion(int p0, int p1, int p2, int p3, int p4, int p5, org.bukkit.material.MaterialData p6);
        void setRegion(int p0, int p1, int p2, int p3, int p4, int p5, org.bukkit.block.data.BlockData p6);
        org.bukkit.Material getType(int p0, int p1, int p2);
        org.bukkit.material.MaterialData getTypeAndData(int p0, int p1, int p2);
        org.bukkit.block.data.BlockData getBlockData(int p0, int p1, int p2);
        byte getData(int p0, int p1, int p2);
        int getHeight(org.bukkit.HeightMap p0, int p1, int p2);
    }
    public interface BiomeGrid {
        org.bukkit.block.Biome getBiome(int p0, int p1);
        org.bukkit.block.Biome getBiome(int p0, int p1, int p2);
        void setBiome(int p0, int p1, org.bukkit.block.Biome p2);
        void setBiome(int p0, int p1, int p2, org.bukkit.block.Biome p3);
    }
}
