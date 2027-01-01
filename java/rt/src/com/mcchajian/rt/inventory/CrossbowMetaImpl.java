package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CrossbowMeta;

/** ItemMeta and DataComponent views always refer to the same ordered ammunition. */
final class CrossbowMetaImpl extends ItemMetaImpl implements CrossbowMeta {
    @Override public boolean hasChargedProjectiles() {
        return chargedShots != null && !chargedShots.isEmpty();
    }

    @Override public List<ItemStack> getChargedProjectiles() {
        return chargedShots == null ? List.of() : chargedShots.projectiles();
    }

    @Override public void setChargedProjectiles(List<ItemStack> projectiles) {
        chargedShots = projectiles == null || projectiles.isEmpty() ? null : new ChargedShots(projectiles);
    }

    @Override public void addChargedProjectile(ItemStack projectile) {
        var shots = new ArrayList<>(getChargedProjectiles());
        shots.add(projectile);
        chargedShots = new ChargedShots(shots);
    }

    @Override public CrossbowMetaImpl clone() { return (CrossbowMetaImpl) copy(); }
}
