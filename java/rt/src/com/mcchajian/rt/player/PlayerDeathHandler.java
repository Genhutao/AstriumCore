package com.mcchajian.rt.player;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Item;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.chat.MessageBridge;
import com.mcchajian.rt.chat.MessageWire;
import com.mcchajian.rt.command.builtin.SoundRegistryIds;
import com.mcchajian.rt.inventory.MenuItems;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * 一次致死结算由 native 的会话状态驱动，位于宿主 tick 的伤害事件回滚之后、
 * 客户端死亡画面和自动重生之前。只在真实死亡时进入 Java，不逐 tick 扫描玩家。
 */
public final class PlayerDeathHandler {

    /** 运行期 {@code keepInventory}（默认 false，vanilla 默认）。 */
    private static volatile boolean keepInventory = false;

    /** 运行期 {@code doImmediateRespawn}（1.21.11 ID {@code immediate_respawn}，默认 false）。 */
    private static volatile boolean immediateRespawn = false;

    private PlayerDeathHandler() {
    }

    /** 当前运行期 {@code keepInventory} 值（默认 false）。 */
    public static boolean keepInventory() {
        return keepInventory;
    }

    /** 设置运行期 {@code keepInventory}（启动时从 level.dat 载入；变更镜像到 native 持久化）。 */
    public static void setKeepInventory(final boolean enabled) {
        keepInventory = enabled;
        mirrorDeathRulesToNative();
    }

    /** 当前运行期 {@code doImmediateRespawn} 值（默认 false）。 */
    public static boolean immediateRespawn() {
        return immediateRespawn;
    }

    /** 设置运行期 {@code doImmediateRespawn}（启动时从 level.dat 载入；变更镜像到 native 持久化）。 */
    public static void setImmediateRespawn(final boolean enabled) {
        immediateRespawn = enabled;
        mirrorDeathRulesToNative();
    }

    /**
     * 把两个 Java 侧运行期规则镜像到 native（关停写入 level.dat；round 145）。
     * 纯 JVM/无 native 库时忽略异常：Java 标志仍生效（自测场景）。
     */
    private static void mirrorDeathRulesToNative() {
        try {
            com.mcchajian.rt.NativeBridge.mirrorDeathRules(keepInventory, immediateRespawn);
        } catch (final RuntimeException | LinkageError unavailable) {
            // 原生未接线（纯 JVM 自检）：无持久化写入，Java 标志照常生效。
        }
    }

    // Called only for a lethal transition with an outstanding cursor or
    // unpaid grid. Completion bit 2 transfers ownership back to native for
    // clearing. A cancelled death or a failed spawn never sets this bit.
    private static final int MENU_CONSUMED = 4;

    private static List<ItemStack> readMenu(byte[] data) {
        try {
            return MenuItems.decode(data);
        } catch (RuntimeException malformed) {
            System.err.printf("[death] menu retained: %s%n", malformed);
            return List.of();
        }
    }

    private static final Sound PLAYER_DEATH_SOUND = com.mcchajian.rt.bukkit.DeathSound.forEntity("player");

    /**
     * Returns the native tick's death result in network byte order. The fixed prefix
     * is dropped XP, inventory changed, sound id/category/volume/pitch. The remainder
     * is one unnamed network NBT component for the victim's death screen.
     * An empty result means the plugin revived the player.
     */
    public static byte[] handleDeath(final McPlayer player, final McPlayer killer,
                                     final int damageType, final double damage,
                                     final String message, final long tick,
                                     final SimplePluginManager plugins, final boolean xpCapacity,
                                     final boolean includeTrigger) {
        return handleDeath(player, killer, damageType, damage, message, tick, plugins, xpCapacity,
                           includeTrigger, null);
    }

    public static byte[] handleDeath(final McPlayer player, final McPlayer killer,
                                     final int damageType, final double damage,
                                     final String message, final long tick,
                                     final SimplePluginManager plugins, final boolean xpCapacity,
                                     final boolean includeTrigger, final byte[] temporaryItems) {
        final boolean initialKeep = keepInventory || player.getGameMode() == GameMode.SPECTATOR;
        final String name = player.getName();
        final Location location = player.getLocation();
        final PlayerInventoryImpl inventory = (PlayerInventoryImpl) player.getInventory();
        final List<ItemStack> drops = new ArrayList<>();
        final List<ItemStack> menu = readMenu(temporaryItems);
        if (!initialKeep) {
            for (final ItemStack stack : inventory.deathSnapshot()) {
                if (stack != null && !stack.containsEnchantment(Enchantment.VANISHING_CURSE)) {
                    drops.add(stack);
                }
            }
            for (final ItemStack stack : menu) {
                if (!stack.containsEnchantment(Enchantment.VANISHING_CURSE)) drops.add(stack);
            }
        }
        final var source = PlayerDamage.deathSource(player, damageType, damage, killer);
        // Plugin damage may carry a Player wrapper, including a command sender.
        // Preserve that event's Bukkit identity instead of requiring an McPlayer.
        final var responsible = damageType < 0 && source.getCausingEntity() instanceof org.bukkit.entity.Player cause
                ? cause : killer;
        player.setKiller(responsible);
        final String deathMessage = damageType < 0 && responsible != null
                ? name + " was slain by " + responsible.getName() : message;
        final int reward = initialKeep ? 0 : (int) Math.min(100L, 7L * player.getLevel());
        final PlayerDeathEvent event = new PlayerDeathEvent(player, source, drops, reward,
                Component.text(deathMessage), true);
        event.setKeepInventory(initialKeep);
        event.setKeepLevel(initialKeep);
        event.setReviveHealth(player.getMaxHealth());
        event.setDeathSound(PLAYER_DEATH_SOUND);
        event.setDeathSoundCategory(SoundCategory.PLAYERS);
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || player.getHealth() > 0) {
            if (player.getHealth() <= 0) player.setHealth(event.getReviveHealth());
            player.setKiller(null);
            System.out.printf("[death] player=%s tick=%d cancelled=true health=%.3f%n",
                    name, tick, player.getHealth());
            return new byte[0];
        }

        if (!xpCapacity && event.shouldDropExperience() && event.getDroppedExp() > 0) {
            // No free native row. Don't reset experience we cannot publish.
            event.setKeepLevel(true);
            event.setShouldDropExperience(false);
            System.err.printf("[death] player=%s orb capacity reached; retained XP%n", name);
        }
        final byte[] response = encodeResult(event, deathMessage, includeTrigger);
        com.mcchajian.rt.bukkit.PlayerSleep.detach(player);
        player.detachPassengers();
        player.clearActiveItem();
        try {
            player.setLastDeathLocation(location);
        } catch (IllegalArgumentException invalid) {
            // A plugin can move a player outside the persistable world bounds.
            System.err.printf("[death] player=%s location outside playerdata bounds%n", name);
        }
        // Keep flags and event drops are independent in Paper. A listener can add
        // custom loot even when the victim keeps their original equipment.
        final List<Item> spawned = new ArrayList<>();
        long droppedItems = 0;
        boolean inventoryCleared = false;
        try {
            for (final ItemStack stack : event.getDrops()) {
                if (stack == null || stack.isEmpty()) continue;
                // A listener may have teleported the victim. Keep the original death world.
                final Item entity = com.mcchajian.rt.bukkit.McWorld.dropForDimension(
                        location.getWorld(), location, stack.clone(),
                        location.getWorld() instanceof com.mcchajian.rt.bukkit.McWorld world
                                ? world.dimensionId() : 0);
                spawned.add(entity);
                entity.setThrower(player.getUniqueId());
                droppedItems += stack.getAmount();
            }
            if (!event.getKeepInventory()) {
                inventory.clearForDeath(event.getItemsToKeep());
                inventoryCleared = true;
            }
        } catch (RuntimeException | LinkageError ex) {
            // The sidecar has a hard capacity. Keep the inventory intact and remove
            // all already-staged entities before the network tick can publish them.
            for (final Item item : spawned) {
                try {
                    item.remove();
                } catch (RuntimeException rollback) {
                    ex.addSuppressed(rollback);
                }
            }
            spawned.clear();
            droppedItems = 0;
            System.err.printf("[death] player=%s tick=%d drop transaction failed: %s%n", name, tick, ex);
        }
        // The result flags describe what actually committed. Retain menu
        // ownership on capacity/codec failure just like ordinary inventory.
        if (!inventoryCleared) response[4] &= (byte) ~1;
        else if (!menu.isEmpty()) response[4] |= MENU_CONSUMED;
        if (!event.getKeepLevel()) {
            player.resetDeathExperience(event.getNewLevel(), event.getNewTotalExp(), event.getNewExp());
        }
        var trials = com.mcchajian.rt.bukkit.TrialEffects.capture(player, location);
        boolean effectsCleared = false;
        try {
            effectsCleared = player.clearActivePotionEffects();
        } catch (RuntimeException ex) {
            System.err.printf("[death] player=%s tick=%d failed to clear effects: %s%n", name, tick, ex);
        }
        com.mcchajian.rt.bukkit.TrialEffects.publish(trials);
        if (source.getCausingEntity() instanceof org.bukkit.entity.Wither) {
            com.mcchajian.rt.bukkit.WitherRoses.publish(player, location);
        }
        boolean autoRespawnRequested = false;
        if (immediateRespawn) {
            try {
                NativeBridge.requestImmediateRespawn(player.getEntityId());
                autoRespawnRequested = true;
            } catch (RuntimeException | LinkageError unavailable) {
                System.err.printf("[death] player=%s tick=%d immediate respawn failed: %s%n",
                        name, tick, unavailable);
            }
        }
        System.out.printf("[death] player=%s tick=%d keepInventory=%s -> dropped %d stack(s)"
                + " / %d item(s); inventoryCleared=%s xpReset=%s effectsCleared=%s"
                + " autoRespawnRequested=%s%n",
                name, tick, event.getKeepInventory(), spawned.size(), droppedItems, inventoryCleared,
                !event.getKeepLevel(), effectsCleared, autoRespawnRequested);
        return response;
    }

    private static byte[] encodeResult(final PlayerDeathEvent event, final String fallback,
                                       final boolean includeTrigger) {
        final Component chat = event.deathMessage();
        final boolean show = event.getShowDeathMessages();
        if (show && chat != null && !Component.empty().equals(chat)) {
            try {
                MessageBridge.sendTo(0, MessageWire.PACKET_SYSTEM_CHAT,
                        MessageWire.systemChat(chat, false));
            } catch (RuntimeException | LinkageError unsupported) {
                System.err.printf("[death] chat component rejected: %s%n", unsupported);
            }
        }
        final Component screen = event.deathScreenMessageOverride() == null
                ? chat : event.deathScreenMessageOverride();
        final byte[] nbt = encodeComponent(show && screen != null ? screen : Component.empty(), fallback);
        int soundId = -1;
        int category = 7;
        final float volume = event.getDeathSoundVolume();
        final float pitch = event.getDeathSoundPitch();
        if (event.shouldPlayDeathSound() && Float.isFinite(volume) && volume > 0 && Float.isFinite(pitch)) {
            try {
                if (event.getDeathSound() != null) {
                    final Integer id = SoundRegistryIds.id(event.getDeathSound().getKey().toString());
                    if (event.getDeathSoundCategory() != null) category = event.getDeathSoundCategory().ordinal();
                    if (id != null) soundId = id;
                }
            } catch (RuntimeException | LinkageError unsupported) {
                System.err.printf("[death] sound rejected: %s%n", unsupported);
            }
        }
        final int reward = event.shouldDropExperience() ? Math.max(0, event.getDroppedExp()) : 0;
        final var killer = event.getPlayer().getKiller();
        java.util.UUID trigger = null;
        if (includeTrigger && reward > 0 && killer != null) {
            try {
                trigger = killer.getUniqueId();
            } catch (RuntimeException | LinkageError unsupported) {
                System.err.printf("[death] no UUID for player damage source: %s%n", unsupported);
            }
        }
        final int flags = (event.getKeepInventory() ? 0 : 1) | (trigger == null ? 0 : 2);
        final var data = ByteBuffer.allocate(18 + nbt.length + (trigger == null ? 0 : 16))
                .putInt(reward).put((byte) flags)
                .putInt(soundId).put((byte) category).putFloat(volume).putFloat(pitch);
        if (trigger != null) data.putLong(trigger.getMostSignificantBits()).putLong(trigger.getLeastSignificantBits());
        return data.put(nbt).array();
    }

    private static byte[] encodeComponent(final Component message, final String fallback) {
        try {
            final byte[] payload = MessageWire.componentNbt(message);
            if (payload.length <= 262144) return payload;
        } catch (RuntimeException | LinkageError unsupported) {
            System.err.printf("[death] unsupported screen style: %s%n", unsupported);
        }
        try {
            final String plain = PlainTextComponentSerializer.plainText().serialize(message);
            return MessageWire.componentNbt(Component.text(plain.substring(0, Math.min(plain.length(), 1024))));
        } catch (RuntimeException | LinkageError unsupported) {
            return MessageWire.componentNbt(Component.text(fallback));
        }
    }
}
