package org.bukkit.util;

public class BlockIterator implements java.util.Iterator<org.bukkit.block.Block> {
    private final org.bukkit.World world = null;
    private final int maxDistance = 0;
    private static final int gridSize = 16777216;
    private boolean end = false;
    private org.bukkit.block.Block[] blockQueue = null;
    private int currentBlock = 0;
    private int currentDistance = 0;
    private int maxDistanceInt = 0;
    private int secondError = 0;
    private int thirdError = 0;
    private int secondStep = 0;
    private int thirdStep = 0;
    private org.bukkit.block.BlockFace mainFace = null;
    private org.bukkit.block.BlockFace secondFace = null;
    private org.bukkit.block.BlockFace thirdFace = null;
    public BlockIterator() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private boolean blockEquals(org.bukkit.block.Block p0, org.bukkit.block.Block p1) { throw new UnsupportedOperationException("stub"); }
    private org.bukkit.block.BlockFace getXFace(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private org.bukkit.block.BlockFace getYFace(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private org.bukkit.block.BlockFace getZFace(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private double getXLength(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private double getYLength(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private double getZLength(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    private double getPosition(double p0, double p1, int p2) { throw new UnsupportedOperationException("stub"); }
    private double getXPosition(org.bukkit.util.Vector p0, org.bukkit.util.Vector p1, org.bukkit.block.Block p2) { throw new UnsupportedOperationException("stub"); }
    private double getYPosition(org.bukkit.util.Vector p0, org.bukkit.util.Vector p1, org.bukkit.block.Block p2) { throw new UnsupportedOperationException("stub"); }
    private double getZPosition(org.bukkit.util.Vector p0, org.bukkit.util.Vector p1, org.bukkit.block.Block p2) { throw new UnsupportedOperationException("stub"); }
    public boolean hasNext() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block next() throws java.util.NoSuchElementException { throw new UnsupportedOperationException("stub"); }
    public void remove() { throw new UnsupportedOperationException("stub"); }
    private void scan() { throw new UnsupportedOperationException("stub"); }
}
