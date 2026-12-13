package org.bukkit.entity;

public interface CopperGolem extends org.bukkit.entity.Golem, io.papermc.paper.entity.Shearable {
    io.papermc.paper.world.WeatheringCopperState getWeatheringState();
    void setWeatheringState(io.papermc.paper.world.WeatheringCopperState p0);
    org.bukkit.entity.CopperGolem.State getGolemState();
    void setGolemState(org.bukkit.entity.CopperGolem.State p0);
    org.bukkit.entity.CopperGolem.Oxidizing getOxidizing();
    void setOxidizing(org.bukkit.entity.CopperGolem.Oxidizing p0);
    enum State {
        IDLE, GETTING_ITEM, GETTING_NO_ITEM, DROPPING_ITEM, DROPPING_NO_ITEM;
    }
    public interface Oxidizing {
        static org.bukkit.entity.CopperGolem.Oxidizing waxed() { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.CopperGolem.Oxidizing unset() { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.CopperGolem.Oxidizing.AtTime atTime(long p0) { throw new UnsupportedOperationException("stub"); }
        public class Waxed { }
        public class Unset { }
        public class AtTimeImpl { }
        public interface AtTime extends org.bukkit.entity.CopperGolem.Oxidizing {
            long time();
        }
    }
}
