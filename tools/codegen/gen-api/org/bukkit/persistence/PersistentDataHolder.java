package org.bukkit.persistence;

public interface PersistentDataHolder extends io.papermc.paper.persistence.PersistentDataViewHolder {
    org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer();
}
