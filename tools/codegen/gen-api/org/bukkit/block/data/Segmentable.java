package org.bukkit.block.data;

public interface Segmentable extends org.bukkit.block.data.BlockData {
    int getSegmentAmount();
    void setSegmentAmount(int p0);
    int getMinimumSegmentAmount();
    int getMaximumSegmentAmount();
}
