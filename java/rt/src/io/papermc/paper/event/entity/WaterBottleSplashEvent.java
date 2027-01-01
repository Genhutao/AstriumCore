package io.papermc.paper.event.entity;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.entity.PotionSplashEvent;

/** Shares the normal PotionSplashEvent handler list. The three effects are independent. */
public class WaterBottleSplashEvent extends PotionSplashEvent {
    private final Set<LivingEntity> rehydrate, extinguish;
    public WaterBottleSplashEvent(ThrownPotion potion, Entity hit, Block block, BlockFace face,
                                  Map<LivingEntity, Double> damage, Set<LivingEntity> rehydrate,
                                  Set<LivingEntity> extinguish) {
        super(potion, hit, block, face, damage);
        this.rehydrate = rehydrate;
        this.extinguish = extinguish;
    }
    public Collection<LivingEntity> getToDamage() { return Set.copyOf(affectedEntities.keySet()); }
    public void doNotDamageAsWaterSensitive(LivingEntity target) { affectedEntities.remove(target); }
    public void damageAsWaterSensitive(LivingEntity target) { setIntensity(target, 1); }
    public Collection<LivingEntity> getToRehydrate() { return rehydrate; }
    public Collection<LivingEntity> getToExtinguish() { return extinguish; }
}
