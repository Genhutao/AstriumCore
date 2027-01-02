package org.bukkit.entity;

import com.destroystokyo.paper.entity.villager.Reputation;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.util.OldEnum;

/** Registered village professions and biome variants in 1.21.11 wire order. */
@SuppressWarnings({"deprecation","removal"})
public interface Villager extends AbstractVillager {
    Profession getProfession();
    void setProfession(Profession profession);
    Type getVillagerType();
    void setVillagerType(Type type);
    int getVillagerLevel();
    void setVillagerLevel(int level);
    int getVillagerExperience();
    void setVillagerExperience(int experience);
    boolean increaseLevel(int amount);
    boolean addTrades(int amount);
    int getRestocksToday();
    void setRestocksToday(int count);
    boolean sleep(Location location);
    void wakeup();
    void shakeHead();
    ZombieVillager zombify();
    Reputation getReputation(UUID uuid);
    Map<UUID,Reputation> getReputations();
    void setReputation(UUID uuid, Reputation reputation);
    void setReputations(Map<UUID,Reputation> reputations);
    void clearReputations();
    void updateDemand();
    void restock();

    interface Profession extends OldEnum<Profession>, Keyed, net.kyori.adventure.translation.Translatable {
        Profession NONE = new VillagerProfession("NONE",0);
        Profession ARMORER = new VillagerProfession("ARMORER",1);
        Profession BUTCHER = new VillagerProfession("BUTCHER",2);
        Profession CARTOGRAPHER = new VillagerProfession("CARTOGRAPHER",3);
        Profession CLERIC = new VillagerProfession("CLERIC",4);
        Profession FARMER = new VillagerProfession("FARMER",5);
        Profession FISHERMAN = new VillagerProfession("FISHERMAN",6);
        Profession FLETCHER = new VillagerProfession("FLETCHER",7);
        Profession LEATHERWORKER = new VillagerProfession("LEATHERWORKER",8);
        Profession LIBRARIAN = new VillagerProfession("LIBRARIAN",9);
        Profession MASON = new VillagerProfession("MASON",10);
        Profession NITWIT = new VillagerProfession("NITWIT",11);
        Profession SHEPHERD = new VillagerProfession("SHEPHERD",12);
        Profession TOOLSMITH = new VillagerProfession("TOOLSMITH",13);
        Profession WEAPONSMITH = new VillagerProfession("WEAPONSMITH",14);

        static Profession valueOf(String name) {
            if (name != null) {
                for (var value : values()) {
                    if (value.name().equalsIgnoreCase(name) || value.getKey().toString().equals(name)) return value;
                }
            }
            throw new IllegalArgumentException("Unknown villager profession: " + name);
        }

        static Profession[] values() {
            return new Profession[]{NONE,ARMORER,BUTCHER,CARTOGRAPHER,CLERIC,FARMER,FISHERMAN,
                    FLETCHER,LEATHERWORKER,LIBRARIAN,MASON,NITWIT,SHEPHERD,TOOLSMITH,WEAPONSMITH};
        }

        @Override default String translationKey() { return "entity.minecraft.villager." + getKey().getKey(); }
    }

    interface Type extends OldEnum<Type>, Keyed {
        Type DESERT = new VillagerType("DESERT",0);
        Type JUNGLE = new VillagerType("JUNGLE",1);
        Type PLAINS = new VillagerType("PLAINS",2);
        Type SAVANNA = new VillagerType("SAVANNA",3);
        Type SNOW = new VillagerType("SNOW",4);
        Type SWAMP = new VillagerType("SWAMP",5);
        Type TAIGA = new VillagerType("TAIGA",6);

        static Type valueOf(String name) {
            if (name != null) {
                for (var value : values()) {
                    if (value.name().equalsIgnoreCase(name) || value.getKey().toString().equals(name)) return value;
                }
            }
            throw new IllegalArgumentException("Unknown villager type: " + name);
        }

        static Type[] values() {
            return new Type[]{DESERT,JUNGLE,PLAINS,SAVANNA,SNOW,SWAMP,TAIGA};
        }
    }
}

record VillagerProfession(String name, int ordinal, NamespacedKey getKey) implements Villager.Profession {
    VillagerProfession(String name, int ordinal) {
        this(name,ordinal,NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT)));
    }
    @Override public int compareTo(Villager.Profession other) { return Integer.compare(ordinal,other.ordinal()); }
    @Override public String toString() { return name; }
}

record VillagerType(String name, int ordinal, NamespacedKey getKey) implements Villager.Type {
    VillagerType(String name, int ordinal) {
        this(name,ordinal,NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT)));
    }
    @Override public int compareTo(Villager.Type other) { return Integer.compare(ordinal,other.ordinal()); }
    @Override public String toString() { return name; }
}
