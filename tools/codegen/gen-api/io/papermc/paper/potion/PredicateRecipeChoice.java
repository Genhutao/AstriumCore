package io.papermc.paper.potion;

record PredicateRecipeChoice(java.util.function.Predicate<? super org.bukkit.inventory.ItemStack> itemStackPredicate) implements org.bukkit.inventory.RecipeChoice, java.lang.Cloneable {
    public org.bukkit.inventory.ItemStack getItemStack() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.RecipeChoice clone() { throw new UnsupportedOperationException("stub"); }
    public boolean test(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
