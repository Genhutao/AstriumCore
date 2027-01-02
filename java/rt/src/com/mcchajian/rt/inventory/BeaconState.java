package com.mcchajian.rt.inventory;

import com.destroystokyo.paper.event.block.BeaconEffectEvent;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.entity.MobPotionEffects;
import io.papermc.paper.event.block.BeaconActivatedEvent;
import io.papermc.paper.event.block.BeaconDeactivatedEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Beacon;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Powers are stored by namespaced key. Levels are measured by the server and never client supplied. */
public final class BeaconState extends NbtTileState implements Beacon {
    private static final String PRIMARY = "primary_effect", SECONDARY = "secondary_effect";
    private static final String RANGE = "Paper.Range";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    static final Codec CODEC = new Codec("beacon", NativeBridge::worldBeacon,
            (dim,x,y,z) -> NativeBridge.worldBeaconInstance(dim,x,y,z,false),
            NativeBridge::worldWriteBeacon, BeaconState::valid, BeaconState::new);

    private static boolean valid(CompoundTag doc) {
        return (doc.get("Levels") == null || doc.get("Levels") instanceof IntTag n && n.value() >= 0 && n.value() <= 4)
                && (doc.get(RANGE) == null || doc.get(RANGE) instanceof DoubleTag r && Double.isFinite(r.value()))
                && (doc.get(PRIMARY) == null || doc.get(PRIMARY) instanceof StringTag)
                && (doc.get(SECONDARY) == null || doc.get(SECONDARY) instanceof StringTag);
    }

    private BeaconState(World world, int x, int y, int z, int state, boolean snapshot, byte[] raw, CompoundTag doc) {
        super(CODEC,world,x,y,z,state,snapshot,raw,doc);
    }

    @Override public int getTier() {
        return current().get("Levels") instanceof IntTag n ? n.value() : 0;
    }
    @Override public double getEffectRange() {
        return current().get(RANGE) instanceof DoubleTag n && n.value() >= 0 ? n.value() : 10.0 * getTier() + 10;
    }
    @Override public void setEffectRange(double radius) {
        if (!Double.isFinite(radius)) throw new IllegalArgumentException("Non-finite beacon range");
        if (radius < 0) resetEffectRange();
        else change(RANGE, new DoubleTag(radius));
    }
    @Override public void resetEffectRange() { change(RANGE, null); }

    private PotionEffectType power(String key) {
        if (!(current().get(key) instanceof StringTag value)) return null;
        return PotionEffectType.getByKey(NamespacedKey.fromString(value.value()));
    }
    PotionEffectType primary() { return power(PRIMARY); }
    PotionEffectType secondary() { return power(SECONDARY); }
    private static Tag key(PotionEffectType value) {
        return value == null ? null : new StringTag(value.getKey().toString());
    }
    @Override public void setPrimaryEffect(PotionEffectType value) { change(PRIMARY,key(value)); }
    @Override public void setSecondaryEffect(PotionEffectType value) { change(SECONDARY,key(value)); }
    private PotionEffect effect(boolean first) {
        int tier = getTier();
        var primary = primary();
        var secondary = secondary();
        if (first ? primary == null : tier < 4 || secondary == null || primary == secondary) return null;
        return new PotionEffect(first ? primary : secondary, (9 + tier * 2) * 20,
                tier == 4 && primary == secondary ? 1 : 0, true, true);
    }
    @Override public PotionEffect getPrimaryEffect() { return effect(true); }
    @Override public PotionEffect getSecondaryEffect() { return effect(false); }

    @Override public Component customName() { return TileImage.component(current().get("CustomName")); }
    @Override public void customName(Component name) {
        change("CustomName",name == null ? null : TileImage.text(name));
    }
    @Override public String getCustomName() {
        var name = customName();
        return name == null ? null : LEGACY.serialize(name);
    }
    @Override public void setCustomName(String name) { customName(name == null ? null : LEGACY.deserialize(name)); }
    Tag lock() {
        var doc = current();
        return doc.get("lock") == null ? doc.get("Lock") : doc.get("lock");
    }
    @Override public boolean isLocked() {
        var value = lock();
        return value instanceof CompoundTag key ? !key.isEmpty() :
                value instanceof StringTag old ? !old.value().isEmpty() : value != null;
    }
    @Override public String getLock() {
        if (lock() instanceof StringTag old) return old.value();
        if (lock() instanceof CompoundTag key && key.get("components") instanceof CompoundTag fields) {
            var name = TileImage.component(fields.get("minecraft:custom_name"));
            if (name != null) return LEGACY.serialize(name);
        }
        return "";
    }
    @Override public void setLock(String key) {
        change("lock", key == null ? null : ContainerState.namedKey(LEGACY.deserialize(key)), "Lock");
    }
    @Override public void setLockItem(ItemStack key) { change("lock", ContainerState.itemKey(key), "Lock"); }

    private boolean receives(Player player, double radius) {
        if (player.getWorld() != getWorld() || player.getGameMode() == GameMode.SPECTATOR ||
                !player.isOnline() || player.isDead()) return false;
        var box = player.getBoundingBox();
        // The lower face expands down by radius, the upper face extends through build height.
        return box.getMaxX() > getX() - radius && box.getMinX() < getX() + 1 + radius &&
                box.getMaxZ() > getZ() - radius && box.getMinZ() < getZ() + 1 + radius &&
                box.getMaxY() > getY() - radius &&
                box.getMinY() < getY() + 1 + radius + getWorld().getMaxHeight() - getWorld().getMinHeight();
    }
    private List<LivingEntity> targets() {
        List<LivingEntity> result = new ArrayList<>();
        double radius = getEffectRange();
        for (var player : getWorld().getPlayers())
            if (receives(player,radius)) result.add(player);
        return result;
    }
    @Override public Collection<LivingEntity> getEntitiesInRange() {
        if (!isPlaced()) return new ArrayList<>();
        if (!isSnapshot()) return targets();
        if (!(getBlock().getState() instanceof BeaconState live) || live.instance != instance) return new ArrayList<>();
        return live.targets();
    }

    boolean current(int dim, boolean validateLevel) {
        return instance != 0 && NativeBridge.worldBeaconInstance(dim,getX(),getY(),getZ(),validateLevel) == instance &&
                matchesDocument(dim);
    }

    public static void tick(int dim, int x, int y, int z, int before, int tier, long owner, boolean pulse) {
        var world = BukkitBridge.world(dim);
        if (world == null) return;
        var block = world.getBlockAt(x,y,z);
        var sound = block.getLocation().add(.5,.5,.5);
        var plugins = BukkitBridge.pluginManager();
        if (tier == 0) {
            if (plugins != null) plugins.call(new BeaconDeactivatedEvent(block));
            world.playSound(sound,Sound.BLOCK_BEACON_DEACTIVATE,SoundCategory.BLOCKS,1,1);
            return;
        }
        if (before == 0) {
            if (plugins != null) plugins.call(new BeaconActivatedEvent(block));
            if (NativeBridge.worldBeaconInstance(dim,x,y,z,true) != owner) return;
            world.playSound(sound,Sound.BLOCK_BEACON_ACTIVATE,SoundCategory.BLOCKS,1,1);
        }
        if (!pulse || !(block.getState() instanceof BeaconState tile) || tile.instance != owner ||
                tile.getTier() != tier) return;
        world.playSound(sound,Sound.BLOCK_BEACON_AMBIENT,SoundCategory.BLOCKS,1,1);
        var primary = tile.getPrimaryEffect();
        if (primary == null) return;
        var players = tile.targets();
        if (players.isEmpty()) return;
        tile.apply(dim,players,primary,true);
        var secondary = tile.getSecondaryEffect();
        if (secondary != null && tile.current(dim,true)) tile.apply(dim,players,secondary,false);
    }

    private void apply(int dim, List<LivingEntity> players, PotionEffect power, boolean first) {
        var plugins = BukkitBridge.pluginManager();
        var block = getBlock();
        double radius = getEffectRange();
        boolean notify = plugins != null && BeaconEffectEvent.getHandlerList().getRegisteredListeners().length != 0;
        boolean intercept = EntityPotionEffectEvent.getHandlerList().getRegisteredListeners().length != 0;
        for (var actor : players) {
            var player = (Player) actor;
            if (!receives(player,radius)) continue;
            var effect = power;
            if (notify) {
                var event = new BeaconEffectEvent(block,power,player,first);
                plugins.call(event);
                if (!current(dim,true)) return;
                if (event.isCancelled() || !receives(player,radius)) continue;
                effect = event.getEffect();
            }
            var old = player.getPotionEffect(effect.getType());
            if (old != null && (old.getAmplifier() > effect.getAmplifier() ||
                    old.getAmplifier() == effect.getAmplifier() && !old.isShorterThan(effect))) continue;
            MobPotionEffects.give(player,effect,EntityPotionEffectEvent.Cause.BEACON,
                    intercept ? () -> current(dim,true) && receives(player,radius) : null);
            if (intercept && !current(dim,true)) return;
        }
    }
}
