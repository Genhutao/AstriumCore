package com.mcchajian.rt.inventory;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.event.player.PlayerChangeBeaconEffectEvent;
import org.bukkit.GameMode;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.inventory.BeaconInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.view.BeaconView;
import org.bukkit.potion.PotionEffectType;

/** A private payment inventory over a shared, versioned beacon tile. */
final class BeaconMenu extends PlayerMenu implements BeaconView {
    BeaconMenu(McPlayer player, MenuImage image) { super(player, image); }

    @Override public BeaconInventory getTopInventory() { return (BeaconInventory) top; }

    private BeaconState tile() {
        refresh();
        var state = player.getWorld().getBlockAt(image.x, image.y, image.z).getState(true);
        if (!(state instanceof BeaconState beacon))
            throw new IllegalStateException("Beacon no longer present");
        return beacon;
    }
    @Override public int getTier() { return tile().getTier(); }
    @Override public PotionEffectType getPrimaryEffect() { return tile().primary(); }
    @Override public PotionEffectType getSecondaryEffect() { return tile().secondary(); }
    @Override public void setPrimaryEffect(PotionEffectType effect) {
        BeaconState tile = tile();
        tile.setPrimaryEffect(effect);
        if (!tile.update()) throw new IllegalStateException("Beacon changed during update");
    }
    @Override public void setSecondaryEffect(PotionEffectType effect) {
        BeaconState tile = tile();
        tile.setSecondaryEffect(effect);
        if (!tile.update()) throw new IllegalStateException("Beacon changed during update");
    }

    static boolean payment(ItemStack item) {
        return item != null && item.getAmount() == 1 && Tag.ITEMS_BEACON_PAYMENT_ITEMS.isTagged(item.getType());
    }

    // Set Beacon Effect uses zero-based effect registry IDs. The menu data
    // sent in the other direction reserves zero for the empty selection.
    private static PotionEffectType primary(int id, int tier) {
        if (tier < 1 || tier > 4) return null;
        return switch (id) {
            case 0 -> PotionEffectType.SPEED;
            case 2 -> PotionEffectType.HASTE;
            case 7 -> tier >= 2 ? PotionEffectType.JUMP_BOOST : null;
            case 10 -> tier >= 2 ? PotionEffectType.RESISTANCE : null;
            case 4 -> tier >= 3 ? PotionEffectType.STRENGTH : null;
            default -> null;
        };
    }

    static boolean select(int entity, long generation, int first, int second) {
        return "OK".equals(Bootstrap.runMenuAction(entity, () -> {
            McPlayer player = PlayerRegistry.get(entity);
            if (player == null || player.isDead() || !player.isOnline() ||
                    player.getGameMode() == GameMode.SPECTATOR ||
                    !(player.getOpenInventory() instanceof BeaconMenu menu) ||
                    menu.image.generation != generation || menu.image.window <= 0)
                return "STALE";
            return menu.confirm(first, second) ? "OK" : "DENY";
        }));
    }

    private boolean confirm(int first, int second) {
        if (!payment(image.top[0])) return false;
        BeaconState tile = tile();
        var before = image;
        var world = (McWorld) player.getWorld();
        int dim = world.dimensionId(), tier = tile.getTier();
        PotionEffectType primary = primary(first, tier);
        if (primary == null || !tile.current(dim, true)) return false;
        PotionEffectType secondary = null;
        if (second != -1) {
            if (tier != 4 || (second != 9 && second != first)) return false;
            secondary = second == first ? primary : PotionEffectType.REGENERATION;
        }
        var event = new PlayerChangeBeaconEffectEvent(player, primary, secondary, tile.getBlock());
        callbacks++;
        try {
            BukkitBridge.pluginManager().call(event);
            flush();
        } finally { callbacks--; }
        if (closed || event.isCancelled() || PlayerRegistry.get(entity) != player ||
                player.isDead() || !player.isOnline() || player.getWorld() != world ||
                player.getGameMode() == GameMode.SPECTATOR || !before.matches(image)) return false;
        // Plugin replacements are authoritative. The old menu bytes, physical
        // instance and entire old document are compared again in one commit.
        tile.setPrimaryEffect(event.getPrimary());
        tile.setSecondaryEffect(event.getSecondary());
        byte[] proposal = McPersistentDataContainer.encodeStored(tile.current(), "");
        if (!InventoryBridge.settleBeacon(entity, before.bytes, tile.instance, tile.expectedDocument(),
                proposal, event.willConsumeItem())) return false;
        world.playSound(tile.getLocation().add(.5, .5, .5), Sound.BLOCK_BEACON_POWER_SELECT,
                SoundCategory.BLOCKS, 1, 1);
        return true;
    }
}
