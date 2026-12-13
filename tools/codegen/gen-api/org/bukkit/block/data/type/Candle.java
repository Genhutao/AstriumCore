package org.bukkit.block.data.type;

public interface Candle extends org.bukkit.block.data.Lightable, org.bukkit.block.data.Waterlogged {
    int getCandles();
    void setCandles(int p0);
    int getMaximumCandles();
    int getMinimumCandles();
}
