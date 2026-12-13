package org.bukkit.entity;

public interface Evoker extends org.bukkit.entity.Spellcaster {
    org.bukkit.entity.Evoker.Spell getCurrentSpell();
    void setCurrentSpell(org.bukkit.entity.Evoker.Spell p0);
    org.bukkit.entity.Sheep getWololoTarget();
    void setWololoTarget(org.bukkit.entity.Sheep p0);
    enum Spell {
        NONE, SUMMON, FANGS, WOLOLO, DISAPPEAR, BLINDNESS;
    }
}
