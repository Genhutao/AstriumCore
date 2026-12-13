package org.bukkit.inventory;

public interface Inventory extends java.lang.Iterable<org.bukkit.inventory.ItemStack> {
    int getSize();
    int getMaxStackSize();
    void setMaxStackSize(int p0);
    org.bukkit.inventory.ItemStack getItem(int p0);
    void setItem(int p0, org.bukkit.inventory.ItemStack p1);
    java.util.HashMap<java.lang.Integer, org.bukkit.inventory.ItemStack> addItem(org.bukkit.inventory.ItemStack[] p0) throws java.lang.IllegalArgumentException;
    java.util.HashMap<java.lang.Integer, org.bukkit.inventory.ItemStack> removeItem(org.bukkit.inventory.ItemStack[] p0) throws java.lang.IllegalArgumentException;
    java.util.HashMap<java.lang.Integer, org.bukkit.inventory.ItemStack> removeItemAnySlot(org.bukkit.inventory.ItemStack[] p0) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.ItemStack[] getContents();
    void setContents(org.bukkit.inventory.ItemStack[] p0) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.ItemStack[] getStorageContents();
    void setStorageContents(org.bukkit.inventory.ItemStack[] p0) throws java.lang.IllegalArgumentException;
    boolean contains(org.bukkit.Material p0) throws java.lang.IllegalArgumentException;
    boolean contains(org.bukkit.inventory.ItemStack p0);
    boolean contains(org.bukkit.Material p0, int p1) throws java.lang.IllegalArgumentException;
    boolean contains(org.bukkit.inventory.ItemStack p0, int p1);
    boolean containsAtLeast(org.bukkit.inventory.ItemStack p0, int p1);
    java.util.HashMap<java.lang.Integer, ? extends org.bukkit.inventory.ItemStack> all(org.bukkit.Material p0) throws java.lang.IllegalArgumentException;
    java.util.HashMap<java.lang.Integer, ? extends org.bukkit.inventory.ItemStack> all(org.bukkit.inventory.ItemStack p0);
    int first(org.bukkit.Material p0) throws java.lang.IllegalArgumentException;
    int first(org.bukkit.inventory.ItemStack p0);
    int firstEmpty();
    boolean isEmpty();
    void remove(org.bukkit.Material p0) throws java.lang.IllegalArgumentException;
    void remove(org.bukkit.inventory.ItemStack p0);
    void clear(int p0);
    void clear();
    int close();
    java.util.List<org.bukkit.entity.HumanEntity> getViewers();
    org.bukkit.event.inventory.InventoryType getType();
    org.bukkit.inventory.InventoryHolder getHolder();
    org.bukkit.inventory.InventoryHolder getHolder(boolean p0);
    java.util.ListIterator<org.bukkit.inventory.ItemStack> iterator();
    java.util.ListIterator<org.bukkit.inventory.ItemStack> iterator(int p0);
    org.bukkit.Location getLocation();
}
