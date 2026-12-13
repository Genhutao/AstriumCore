package org.bukkit.entity;

public interface Villager extends org.bukkit.entity.AbstractVillager {
    org.bukkit.entity.Villager.Profession getProfession();
    void setProfession(org.bukkit.entity.Villager.Profession p0);
    org.bukkit.entity.Villager.Type getVillagerType();
    void setVillagerType(org.bukkit.entity.Villager.Type p0);
    int getVillagerLevel();
    void setVillagerLevel(int p0);
    int getVillagerExperience();
    void setVillagerExperience(int p0);
    boolean increaseLevel(int p0);
    boolean addTrades(int p0);
    int getRestocksToday();
    void setRestocksToday(int p0);
    boolean sleep(org.bukkit.Location p0);
    void wakeup();
    void shakeHead();
    org.bukkit.entity.ZombieVillager zombify();
    com.destroystokyo.paper.entity.villager.Reputation getReputation(java.util.UUID p0);
    java.util.Map<java.util.UUID, com.destroystokyo.paper.entity.villager.Reputation> getReputations();
    void setReputation(java.util.UUID p0, com.destroystokyo.paper.entity.villager.Reputation p1);
    void setReputations(java.util.Map<java.util.UUID, com.destroystokyo.paper.entity.villager.Reputation> p0);
    void clearReputations();
    void updateDemand();
    void restock();
    public interface Profession extends org.bukkit.util.OldEnum<org.bukkit.entity.Villager.Profession>, org.bukkit.Keyed, net.kyori.adventure.translation.Translatable {
        org.bukkit.entity.Villager.Profession ARMORER = null;
        org.bukkit.entity.Villager.Profession BUTCHER = null;
        org.bukkit.entity.Villager.Profession CARTOGRAPHER = null;
        org.bukkit.entity.Villager.Profession CLERIC = null;
        org.bukkit.entity.Villager.Profession FARMER = null;
        org.bukkit.entity.Villager.Profession FISHERMAN = null;
        org.bukkit.entity.Villager.Profession FLETCHER = null;
        org.bukkit.entity.Villager.Profession LEATHERWORKER = null;
        org.bukkit.entity.Villager.Profession LIBRARIAN = null;
        org.bukkit.entity.Villager.Profession MASON = null;
        org.bukkit.entity.Villager.Profession NITWIT = null;
        org.bukkit.entity.Villager.Profession NONE = null;
        org.bukkit.entity.Villager.Profession SHEPHERD = null;
        org.bukkit.entity.Villager.Profession TOOLSMITH = null;
        org.bukkit.entity.Villager.Profession WEAPONSMITH = null;
        static org.bukkit.entity.Villager.Profession getProfession(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Villager.Profession valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Villager.Profession[] values() { throw new UnsupportedOperationException("stub"); }
        default java.lang.String translationKey() { throw new UnsupportedOperationException("stub"); }
    }
    public interface Type extends org.bukkit.util.OldEnum<org.bukkit.entity.Villager.Type>, org.bukkit.Keyed {
        org.bukkit.entity.Villager.Type DESERT = null;
        org.bukkit.entity.Villager.Type JUNGLE = null;
        org.bukkit.entity.Villager.Type PLAINS = null;
        org.bukkit.entity.Villager.Type SAVANNA = null;
        org.bukkit.entity.Villager.Type SNOW = null;
        org.bukkit.entity.Villager.Type SWAMP = null;
        org.bukkit.entity.Villager.Type TAIGA = null;
        static org.bukkit.entity.Villager.Type getType(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Villager.Type valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Villager.Type[] values() { throw new UnsupportedOperationException("stub"); }
    }
}
