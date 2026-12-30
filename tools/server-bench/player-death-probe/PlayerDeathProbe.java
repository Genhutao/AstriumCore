package probe;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerExpCooldownChangeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import io.papermc.paper.event.player.AbstractRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against the real Paper API. No dependencies on the server implementation. */
public final class PlayerDeathProbe extends JavaPlugin implements Listener {
    private String mode = "default", damage = "-", source = "-", pickupSource = "-";
    private int damageEvents, deaths, parents, pickups, xpChanges, cooldowns, levelUps, repairs;
    private int initialReward, initialDrops, respawns, byEntity;
    private EntityDamageByEntityEvent attack, hunt;
    private int attempts, mobDeaths, directReward;
    private String rewardInfo = "-", orbOrigin = "-";
    private String spawnWorld = "-", paperWorld = "-", respawnWorld = "-";
    private double beforeMob;
    private boolean huntSource;
    private EntityDamageEvent incoming;
    private org.bukkit.entity.LivingEntity retained;
    private String mobInfo = "-";
    private int mobStrikeTick, mobFirstTick, mobActor;
    private String damager = "-", killer = "-", trigger = "-";
    private int fast, slow, exhaustions, meals, hungerEvents, mealStart;
    private String mealItem = "-", exhaustionReason = "-";
    private boolean correctThread = true;
    private String spawnFlags = "-";
    private String spawnCause = "-", paperCause = "-";
    private int bedPlaced, bedBroken;
    private int resetEvents, wearEvents, broken, requestedWear;
    private int stops, heldTicks, disabled, itemCooldowns, groupCooldowns;
    private int consumed, teleportCount, changedCount;
    private String teleportInfo = "-", changedInfo = "-";
    private volatile String asyncReply = "-";
    private Player retainedPlayer;
    private String consumedItem = "-";
    private String stopped = "-", cooldownGroup = "-", disableSource = "-";
    private float cooldownBefore;
    private String brokenItem = "-";
    private int selections, swaps, drops, clicks;
    private String handInfo = "-", dropInfo = "-", clickInfo = "-";
    private org.bukkit.entity.Item lastDrop, lastObserved;
    private ItemStack retainedSwap;
    private volatile String directDrop = "-";
    private Thread owner;

    @Override public void onEnable() {
        owner = Thread.currentThread();
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void heal(EntityRegainHealthEvent event) {
        if (!(event.getEntity() instanceof Player)) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        if (event.getRegainReason() == EntityRegainHealthEvent.RegainReason.SATIATED) {
            if (event.isFastRegen()) ++fast;
            else ++slow;
            if (mode.equals("deny-healing")) event.setCancelled(true);
            if (mode.equals("edit-healing")) event.setAmount(2);
        }
    }

    @EventHandler public void hunger(EntityExhaustionEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        ++exhaustions;
        exhaustionReason = event.getExhaustionReason().name();
        if (mode.equals("deny-healing")) event.setCancelled(true);
        if (mode.equals("edit-healing")) event.setExhaustion(5f);
    }

    @EventHandler public void food(FoodLevelChangeEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        if (event.getItem() != null) {
            ++meals;
            mealItem = item(event.getItem());
            mealStart = event.getFoodLevel();
        } else ++hungerEvents;
        if (mode.equals("deny-food")) event.setCancelled(true);
        if (mode.equals("edit-food")) event.setFoodLevel(14);
    }

    @EventHandler public void attack(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            if (!(event.getDamager() instanceof Player p) ||
                    !(event.getEntity() instanceof org.bukkit.entity.LivingEntity mob)) return;
            correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
            hunt = event;
            attempts++;
            beforeMob = mob.getHealth();
            huntSource = event.getDamageSource().getCausingEntity() == p &&
                    event.getDamageSource().getDirectEntity() == p &&
                    event.getDamageSource().getDamageType().getKey().getKey().equals("player_attack") &&
                    event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK &&
                    mob.getWorld() == p.getWorld() && mob.isValid() && !mob.isDead() && beforeMob > 0 &&
                    mob.getLocation().getX() == mob.getX();
            switch (mode) {
                case "hunt-deny" -> event.setCancelled(true);
                case "hunt-zero" -> event.setDamage(0);
                case "hunt-edit", "hunt-push" -> event.setDamage(4);
                case "hunt-kill" -> event.setDamage(100);
                default -> { if (mode.startsWith("reward-")) event.setDamage(100); }
            }
            return;
        }
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        attack = event;
        byEntity++;
        damager = event.getDamager().getName();
        if (mode.startsWith("mob-")) {
            var entity = event.getDamager();
            if (!(entity instanceof org.bukkit.entity.LivingEntity live) || !entity.isValid() || entity.isDead()
                    || event.getDamageSource().getCausingEntity() != entity
                    || event.getDamageSource().getDirectEntity() != entity
                    || entity.getLocation().getWorld() != event.getEntity().getWorld()
                    || entity.getLocation().getX() != entity.getX() || !(live.getHealth() > 0)) {
                throw new AssertionError("invalid mob attribution");
            }
            retained = live;
            mobInfo = entity.getEntityId() + "/" + entity.getUniqueId() + "/" + entity.getType().name()
                    + "/" + live.getHealth() + "/" + live.getMaxHealth();
        }
        if (mode.startsWith("shield-")) {
            correctThread &= event.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING);
            if (mode.startsWith("shield-ai-")) {
                Player target = (Player) event.getEntity();
                var actor = event.getDamager();
                correctThread &= actor.getType() == org.bukkit.entity.EntityType.ZOMBIE &&
                        event.getDamageSource().getDirectEntity() == actor &&
                        event.getDamageSource().getCausingEntity() == actor &&
                        actor.getWorld() == target.getWorld() && actor.isValid() && !actor.isDead();
                mobActor = actor.getEntityId();
                mobStrikeTick = getServer().getCurrentTick();
                if (byEntity == 1) mobFirstTick = mobStrikeTick;
                switch (mode) {
                    case "shield-ai-deny" -> event.setCancelled(true);
                    case "shield-ai-cover" -> target.getWorld().getBlockAt(0, -58, 1).setType(Material.STONE);
                    case "shield-ai-tp" -> correctThread &= target.teleport(
                            new Location(target.getWorld(), .5, -59, 7.5, 180, 0));
                }
            }
            switch (mode) {
                case "shield-deny" -> event.setCancelled(true);
                case "shield-edit" -> event.setDamage(5);
                case "shield-zero" -> event.setDamage(0);
                case "shield-bypass" -> event.setDamage(EntityDamageEvent.DamageModifier.BLOCKING, 0);
            }
            return;
        }
        if (mode.startsWith("melee-")) {
            for (var key : new EntityDamageEvent.DamageModifier[]{
                    EntityDamageEvent.DamageModifier.BASE, EntityDamageEvent.DamageModifier.ARMOR,
                    EntityDamageEvent.DamageModifier.RESISTANCE, EntityDamageEvent.DamageModifier.MAGIC,
                    EntityDamageEvent.DamageModifier.ABSORPTION}) {
                if (!event.isApplicable(key)) damager = "bad";
            }
            if (event.getDamageSource().getCausingEntity() != event.getDamager() ||
                    event.getDamageSource().getDirectEntity() != event.getDamager()) damager = "bad";
            switch (mode) {
                case "melee-deny" -> event.setCancelled(true);
                case "melee-zero" -> event.setDamage(0);
                case "melee-edit" -> event.setDamage(8);
                case "melee-ignore-armor" -> event.setDamage(EntityDamageEvent.DamageModifier.ARMOR, 0);
            }
            return;
        }
        if (event.isCritical() || event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK ||
                event.getDamageSource().getCausingEntity() != event.getDamager() ||
                event.getDamageSource().getDirectEntity() != event.getDamager() ||
                !event.isApplicable(EntityDamageEvent.DamageModifier.BASE) ||
                event.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE) != 1.0) damager = "bad";
    }

    @EventHandler public void reset(com.destroystokyo.paper.event.player.PlayerAttackEntityCooldownResetEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        resetEvents++;
        cooldownBefore = event.getCooledAttackStrength();
        var hit = event.getAttackedEntity() instanceof Player ? attack : hunt;
        if (hit == null || event.getPlayer() != hit.getDamager() || event.getAttackedEntity() != hit.getEntity()) {
            correctThread = false;
            throw new AssertionError("bad cooldown participant");
        }
        if (mode.equals("melee-keep-speed") || mode.equals("hunt-edit")) event.setCancelled(true);
    }

    @EventHandler public void wear(org.bukkit.event.player.PlayerItemDamageEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        wearEvents++;
        requestedWear += event.getOriginalDamage();
        if (event.getItem().getType() == Material.ELYTRA) {
            glideThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
            glideWear++;
            if (mode.equals("deny-wing-wear")) event.setCancelled(true);
            if (mode.equals("swap-wing-wear")) {
                event.getPlayer().getInventory().setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
            }
        }
        switch (mode) {
            case "melee-keep-gear" -> event.setCancelled(true);
            case "melee-wear" -> event.setDamage(4);
            case "shield-edit" -> event.setDamage(2);
            case "shield-wear", "shield-ai-wear" -> event.setCancelled(true);
            case "shield-swap" -> event.getPlayer().getInventory().setItemInOffHand(new ItemStack(Material.APPLE, 7));
            case "hunt-edit" -> event.setDamage(3);
            case "melee-swap" -> event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.APPLE));
        }
    }

    @EventHandler public void shieldDisable(io.papermc.paper.event.player.PlayerShieldDisableEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        ++disabled;
        disableSource = event.getDamager().getName() + "/" + event.getCooldown();
        if (mode.equals("shield-no-disable")) event.setCancelled(true);
        if (mode.equals("shield-axe")) event.setCooldown(80);
    }

    @EventHandler public void itemCooldown(io.papermc.paper.event.player.PlayerItemCooldownEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        ++itemCooldowns;
        cooldownGroup = event.getType().name() + "/" + event.getCooldownGroup() + "/" + event.getCooldown();
        if (mode.equals("shield-axe")) event.setCooldown(40);
        if (mode.equals("shield-no-cooldown")) event.setCancelled(true);
    }

    @EventHandler public void groupCooldown(io.papermc.paper.event.player.PlayerItemGroupCooldownEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        ++groupCooldowns;
    }

    @EventHandler public void teleport(org.bukkit.event.player.PlayerTeleportEvent e) {
        if (!mode.startsWith("travel-")) return;
        correctThread &= Thread.currentThread() == owner && !e.isAsynchronous();
        Player p = e.getPlayer();
        ++teleportCount;
        teleportInfo = e.getCause() + "/" + dimension(e.getFrom()) + "/" + dimension(e.getTo()) + "/" +
                e.getRelativeTeleportationFlags().size() + "/" + e.hasChangedPosition() + "/" +
                e.hasExplicitlyChangedPosition() + "/" + e.hasChangedBlock() + "/" + e.hasExplicitlyChangedBlock();
        switch (mode) {
            case "travel-no" -> e.setCancelled(true);
            case "travel-redirect" -> e.setTo(new org.bukkit.Location(world(org.bukkit.World.Environment.NETHER),
                    19.5, 130, -16.5, 72, 12));
            case "travel-back" -> {
                e.getTo().setWorld(p.getWorld());
                e.getTo().setX(7.5);
                e.getTo().setYaw(-30);
                e.getTo().setPitch(19);
            }
            case "travel-invalid" -> e.getTo().setZ(Double.NaN);
            case "travel-nested" -> {
                if (teleportCount == 1 && p.teleport(e.getFrom())) teleportInfo = "reentered";
                e.setCancelled(true);
            }
            default -> { }
        }
    }

    @EventHandler public void changed(org.bukkit.event.player.PlayerChangedWorldEvent e) {
        correctThread &= Thread.currentThread() == owner && !e.isAsynchronous();
        Player p = e.getPlayer();
        var at = p.getLocation();
        long chunk = ((long) (at.getBlockZ() >> 4) << 32) | ((at.getBlockX() >> 4) & 0xffffffffL);
        p.sendMessage("DP-ARRIVED=" + p.getWorld().getEnvironment() + "/" + p.isChunkSent(chunk)
                + "/" + correctThread);
        if (!mode.startsWith("travel-")) return;
        ++changedCount;
        changedInfo = e.getFrom().getEnvironment() + "/" + p.getWorld().getEnvironment() + "/" +
                p.isChunkSent(chunk) + "/" + point(at);
    }

    private void asyncTeleport(Player p, org.bukkit.Location to) {
        try {
            p.teleportAsync(to).whenComplete((ok, error) -> {
                asyncReply = (error == null ? String.valueOf(ok) : error.getClass().getSimpleName()) + "/" +
                        (Thread.currentThread() == owner) + "/" + changedCount;
            });
            to.setX(9000);
        } catch (Throwable failure) {
            asyncReply = failure.getClass().getSimpleName();
        }
    }

    @EventHandler public void held(org.bukkit.event.player.PlayerItemHeldEvent event) {
        if (!mode.startsWith("hand-")) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        var inventory = event.getPlayer().getInventory();
        selections++;
        handInfo = event.getPreviousSlot() + "/" + event.getNewSlot() + "/" + inventory.getHeldItemSlot();
        if (mode.equals("hand-veto")) event.setCancelled(true);
        if (mode.equals("hand-stale")) inventory.setHeldItemSlot(3);
    }

    @EventHandler public void swap(org.bukkit.event.player.PlayerSwapHandItemsEvent event) {
        if (!mode.startsWith("hand-")) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        swaps++;
        handInfo = item(event.getMainHandItem()) + "," + item(event.getOffHandItem());
        switch (mode) {
            case "hand-veto" -> event.setCancelled(true);
            case "hand-edit" -> {
                retainedSwap = new ItemStack(Material.EMERALD, 4);
                event.setMainHandItem(retainedSwap);
                event.setOffHandItem(null);
                if (!event.getOffHandItem().isEmpty()) throw new AssertionError("expected empty offhand");
            }
            case "hand-stale" -> event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.COAL, 3));
        }
    }

    @EventHandler public void click(org.bukkit.event.player.PlayerInteractEvent event) {
        if (!mode.startsWith("hand-") || event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        clicks++;
        clickInfo = event.getHand() + "/" + item(event.getItem()) + "/" + event.useInteractedBlock()
                + "/" + event.useItemInHand() + "/" + event.isCancelled() + "/" + event.getBlockFace()
                + "/" + event.hasBlock();
        switch (mode) {
            case "hand-veto" -> event.setCancelled(true);
            case "hand-item-deny" -> {
                event.setUseInteractedBlock(org.bukkit.event.Event.Result.ALLOW);
                event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            }
            case "hand-click" -> {
                event.setUseItemInHand(org.bukkit.event.Event.Result.ALLOW);
                event.setCancelled(false);
                if (event.useItemInHand() != org.bukkit.event.Event.Result.ALLOW) correctThread = false;
                event.getItem().setAmount(99);
            }
            case "hand-stale" -> event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.COAL, 3));
        }
    }

    @EventHandler public void drop(org.bukkit.event.player.PlayerDropItemEvent event) {
        if (!mode.startsWith("hand-")) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        drops++;
        var p = event.getPlayer();
        var pending = lastDrop = event.getItemDrop();
        var v = pending.getVelocity();
        dropInfo = item(pending.getItemStack()) + "/" + pending.getPickupDelay()
                + "/" + p.getUniqueId().equals(pending.getThrower()) + "/" + (pending.getWorld() == p.getWorld())
                + "/" + !pending.getWorld().getEntities().contains(pending)
                + "/" + Math.round(v.getX()*100) + "/" + Math.round(v.getY()*100) + "/" + Math.round(v.getZ()*100);
        switch (mode) {
            case "hand-veto" -> event.setCancelled(true);
            case "hand-remove" -> pending.remove();
            case "hand-stale" -> p.getInventory().setItemInMainHand(new ItemStack(Material.COAL, 3));
            case "hand-reentry" -> {
                if (drops == 1) dropInfo += "/" + p.dropItem(false);
            }
            case "hand-edit" -> {
                var sword = new ItemStack(Material.DIAMOND_SWORD);
                sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 2);
                pending.setItemStack(sword);
                pending.getItemStack().setDurability((short) 37);
                pending.setPickupDelay(300);
                pending.setVelocity(new org.bukkit.util.Vector(0, 0.1, 0));
                pending.setOwner(p.getUniqueId());
            }
            case "hand-zero" -> pending.getItemStack().setAmount(0);
        }
    }

    private org.bukkit.entity.Item smaller, larger, reused;
    private String pileCase;
    private int mergeCount, expiryCount;

    @EventHandler public void merge(org.bukkit.event.entity.ItemMergeEvent event) {
        if (event.getEntity() != smaller && event.getTarget() != larger) return;
        mergeCount++;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous()
                && event.getEntity() == smaller && event.getTarget() == larger
                && smaller.isValid() && larger.isValid() && smaller.getWorld() == larger.getWorld();
        switch (pileCase) {
            case "veto" -> {
                event.setCancelled(true);
                event.getEntity().setPickupDelay(32767);
            }
            case "retag" -> event.getTarget().setOwner(new java.util.UUID(0L, 1234L));
            case "restack" -> event.getTarget().setItemStack(new ItemStack(Material.BREAD, 4));
            case "reuse" -> replaceDrop(event.getEntity());
        }
    }

    private void replaceDrop(org.bukkit.entity.Item old) {
        var at = old.getLocation();
        old.remove();
        reused = at.getWorld().dropItem(at, new ItemStack(Material.BREAD, 7));
        reused.setPickupDelay(32767);
    }

    @EventHandler public void expire(org.bukkit.event.entity.ItemDespawnEvent event) {
        if (event.getEntity() != larger) return;
        expiryCount++;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous() && larger.isValid()
                && event.getLocation().getWorld() == larger.getWorld()
                && event.getLocation().distanceSquared(larger.getLocation()) == 0 && larger.getTicksLived() >= 6000;
        if (pileCase.equals("expire-veto")) event.setCancelled(true);
        if (pileCase.equals("expire-reuse")) replaceDrop(event.getEntity());
    }

    private ItemStack stack(Material type, int count, int cap, boolean custom) {
        var stack = new ItemStack(type, count);
        if (cap == 0 && !custom) return stack;
        var meta = stack.getItemMeta();
        if (cap != 0) meta.setMaxStackSize(cap);
        if (custom) meta.getPersistentDataContainer().set(new org.bukkit.NamespacedKey(this, "pile"),
                org.bukkit.persistence.PersistentDataType.INTEGER, 321);
        stack.setItemMeta(meta);
        if (cap != 0 && stack.getMaxStackSize() != cap) correctThread = false;
        return stack;
    }

    private String inspectPile(org.bukkit.entity.Item entity) {
        if (entity == null || !entity.isValid()) return "-";
        var stack = entity.getItemStack();
        return stack.getType().name() + "/" + stack.getAmount() + "/" + stack.getMaxStackSize();
    }

    private String pileResult(Player player, String action) {
        if (action.equals("load")) {
            var counts = new java.util.ArrayList<Integer>();
            for (var entity : player.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class)) {
                var stack = entity.getItemStack();
                if (stack.getType() != Material.APPLE || stack.getMaxStackSize() != 99) continue;
                int code = stack.getItemMeta().getPersistentDataContainer().getOrDefault(
                        new org.bukkit.NamespacedKey(this, "pile"), org.bukkit.persistence.PersistentDataType.INTEGER, 0);
                if (code == 321) counts.add(stack.getAmount());
            }
            java.util.Collections.sort(counts);
            return "DP-PILE counts=" + counts.toString().replace(" ", "");
        }
        if (action.equals("wide-rows")) {
            var at = player.getLocation();
            var first = at.getWorld().dropItem(at, stack(Material.APPLE, 65, 99, true));
            first.setPickupDelay(32767);
            var second = at.getWorld().dropItem(at, stack(Material.APPLE, 99, 99, true));
            second.setPickupDelay(32767);
            int rejected = 0;
            try { first.setItemStack(stack(Material.APPLE, 99, 98, true)); }
            catch (IllegalArgumentException expected) { rejected++; }
            try { at.getWorld().dropItem(at, new ItemStack(Material.APPLE, 65)); }
            catch (IllegalArgumentException expected) { rejected++; }
            try { at.getWorld().dropItem(at, stack(Material.APPLE, 100, 99, true)); }
            catch (IllegalArgumentException expected) { rejected++; }
            return "DP-PILE wide=" + rejected + "/" + inspectPile(first) + "/" + inspectPile(second);
        }
        if (action.equals("bounds")) {
            var meta = new ItemStack(Material.APPLE).getItemMeta();
            int rejected = 0;
            meta.setMaxStackSize(99);
            for (int n : new int[]{-1, 0, 100, Integer.MAX_VALUE}) {
                try { meta.setMaxStackSize(n); }
                catch (IllegalArgumentException expected) { if (meta.getMaxStackSize() == 99) rejected++; }
            }
            meta.setMaxStackSize(1);
            boolean minimum = meta.getMaxStackSize() == 1;
            meta.setMaxStackSize(null);
            return "DP-PILE bounds=" + rejected + "/" + minimum + "/" + !meta.hasMaxStackSize();
        }
        if (action.equals("release")) {
            if (smaller != null && !pileCase.equals("fixed")) smaller.setPickupDelay(6000);
            larger.setPickupDelay(4000);
            if (pileCase.startsWith("expire")) larger.setTicksLived(5999);
        } else if (!action.equals("state")) {
            if (smaller != null && smaller.isValid()) smaller.remove();
            if (larger != null && larger.isValid()) larger.remove();
            if (reused != null && reused.isValid()) reused.remove();
            smaller = larger = reused = null;
            mergeCount = expiryCount = 0;
            pileCase = action;
            Material type = Material.APPLE;
            int a = 2, b = 3, max = 0;
            boolean custom = false;
            switch (action) {
                case "swords" -> { type = Material.DIAMOND_SWORD; a = b = 1; }
                case "snow" -> { type = Material.SNOWBALL; a = 4; b = 12; }
                case "over" -> { type = Material.SNOWBALL; a = 5; b = 12; }
                case "down" -> max = 4;
                case "pdc" -> { max = 4; custom = true; }
                case "up" -> { type = Material.SNOWBALL; a = 12; b = 15; max = 32; }
                case "mismatch" -> max = 16;
                case "wide" -> { a = 30; b = 40; max = 99; custom = true; }
            }
            var at = player.getLocation();
            if (!action.startsWith("expire")) {
                smaller = at.getWorld().dropItem(at, stack(type, a, max, custom));
                smaller.setPickupDelay(32767);
                smaller.setTicksLived(120);
            }
            larger = at.getWorld().dropItem(at, stack(type, b, max, custom || action.equals("mismatch")));
            larger.setPickupDelay(32767);
            larger.setTicksLived(40);
        }
        boolean alive = larger != null && larger.isValid();
        return "DP-PILE small=" + inspectPile(smaller) + " large=" + inspectPile(larger)
                + " new=" + inspectPile(reused) + " merged=" + mergeCount + " expired=" + expiryCount
                + " age=" + (alive ? larger.getTicksLived() : 0)
                + " delay=" + (alive ? larger.getPickupDelay() : 0)
                + " fixed=" + (smaller != null && smaller.isValid() ? smaller.getPickupDelay() : 0)
                + " thread=" + correctThread;
    }

    private Player pickupTarget;
    private org.bukkit.entity.Item pickupItem, pickupReplacement;
    private String pickupCase, pickupSteps = "";

    private boolean step(org.bukkit.event.Event event, org.bukkit.entity.Entity picker, org.bukkit.entity.Item drop,
                         String stage, int remaining, boolean cancelled) {
        if (drop != pickupItem) return false;
        correctThread &= picker == pickupTarget && Thread.currentThread() == owner && !event.isAsynchronous()
                && picker.getWorld() == drop.getWorld() && drop.isValid() && drop.isInWorld()
                && drop.getWorld().getEntity(drop.getUniqueId()) == drop;
        // A partial pickup or veto leaves an eligible entity in range. Freeze
        // the next tick to inspect exactly the first transaction.
        if (stage.equals("A") && !pickupSteps.isEmpty()) {
            drop.setPickupDelay(6000);
            return false;
        }
        pickupSteps += stage + drop.getItemStack().getAmount() + "/" + remaining + (cancelled ? "c" : "");
        return true;
    }

    @EventHandler public void attemptPickup(org.bukkit.event.player.PlayerAttemptPickupItemEvent e) {
        if (!step(e, e.getPlayer(), e.getItem(), "A", e.getRemaining(), e.isCancelled())) return;
        if (pickupCase.equals("attempt") || pickupCase.equals("fly")) {
            e.setCancelled(true);
            correctThread &= !e.getFlyAtPlayer();
            if (pickupCase.equals("fly")) e.setFlyAtPlayer(true);
        }
    }

    @EventHandler public void legacyPickup(org.bukkit.event.player.PlayerPickupItemEvent e) {
        if (!step(e, e.getPlayer(), e.getItem(), "L", e.getRemaining(), e.isCancelled())) return;
        switch (pickupCase) {
            case "legacy" -> e.setCancelled(true);
            case "override" -> e.setCancelled(false);
            case "silent" -> e.setFlyAtPlayer(false);
            case "replace" -> {
                var sword = new ItemStack(Material.DIAMOND_SWORD);
                sword.setDurability((short) 37);
                sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 3);
                e.getItem().setItemStack(sword);
            }
        }
    }

    @EventHandler public void entityPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (!step(e, e.getEntity(), e.getItem(), "E", e.getRemaining(), e.isCancelled())) return;
        switch (pickupCase) {
            case "modern" -> e.setCancelled(true);
            case "override" -> e.setCancelled(false);
            case "fill" -> fillStorage(pickupTarget);
            case "owner" -> e.getItem().setOwner(new java.util.UUID(0, 12345));
            case "move" -> {
                var target = e.getEntity().getLocation().add(12, 0, 0);
                correctThread &= e.getEntity().teleport(target);
            }
            case "reuse" -> {
                var at = e.getItem().getLocation();
                e.getItem().remove();
                pickupReplacement = at.getWorld().dropItem(at, new ItemStack(Material.BREAD, 7));
                pickupReplacement.setPickupDelay(6000);
            }
        }
    }

    private static void fillStorage(Player player) {
        for (int i = 0; i < 36; i++) player.getInventory().setItem(i, new ItemStack(Material.STONE, 64));
    }

    private String pickupResult(Player player, String action) {
        if (action.equals("release")) pickupItem.setPickupDelay(0);
        else if (!action.equals("state")) {
            if (pickupItem != null && pickupItem.isValid()) pickupItem.remove();
            if (pickupReplacement != null && pickupReplacement.isValid()) pickupReplacement.remove();
            pickupReplacement = null;
            pickupSteps = "";
            pickupCase = action;
            pickupTarget = player;
            player.setCanPickupItems(!action.equals("override"));
            player.getInventory().clear();
            if (action.equals("partial") || action.equals("full")) fillStorage(player);
            if (action.equals("partial")) player.getInventory().setItem(0, new ItemStack(Material.APPLE, 62));
            pickupItem = player.getWorld().dropItem(player.getLocation(), new ItemStack(Material.APPLE, 5));
            pickupItem.setOwner(player.getUniqueId());
            pickupItem.setPickupDelay(6000);
        }
        var first = player.getInventory().getItem(0);
        return "DP-CATCH id=" + pickupItem.getEntityId() + " steps=" + pickupSteps
                + " slot=" + item(first) + " enchant=" + (first == null ? 0 : first.getEnchantmentLevel(Enchantment.SHARPNESS))
                + " rest=" + (pickupItem.isValid() ? item(pickupItem.getItemStack()) : "-")
                + " new=" + (pickupReplacement == null ? "-" : item(pickupReplacement.getItemStack()))
                + " thread=" + correctThread;
    }

    private String trackDrop(Player player, String action) {
        switch (action) {
            case "create", "edge" -> {
                var at = new org.bukkit.Location(player.getWorld(), action.equals("edge") ? 15.9 : 0.5, -59, 0.5);
                lastObserved = player.getWorld().dropItem(at, new ItemStack(Material.APPLE));
                lastObserved.setPickupDelay(6000);
            }
            case "count" -> lastObserved.setItemStack(new ItemStack(Material.APPLE, 3));
            case "type", "patch" -> {
                var stack = new ItemStack(Material.DIAMOND_SWORD);
                stack.addUnsafeEnchantment(Enchantment.SHARPNESS, 2);
                stack.setDurability((short) (action.equals("type") ? 9 : 11));
                lastObserved.setItemStack(stack);
            }
            case "push" -> lastObserved.setVelocity(new org.bukkit.util.Vector(0.6, 0.15, 0));
            case "pickup" -> {
                lastObserved.setPickupDelay(0);
                player.setCanPickupItems(true);
            }
            case "remove" -> lastObserved.remove();
            case "state" -> { }
            default -> throw new IllegalArgumentException(action);
        }
        var item = lastObserved;
        var tracked = item.getTrackedBy();
        boolean valid = item.getTrackedPlayers().equals(tracked);
        var names = new java.util.TreeSet<String>();
        for (Player who : getServer().getOnlinePlayers()) {
            if (item.isTrackedBy(who) != tracked.contains(who)) valid = false;
            if (tracked.contains(who)) names.add(who.getName());
        }
        return "DP-TRACK id=" + item.getEntityId() + " uuid=" + item.getUniqueId()
                + " names=" + String.join(",", names) + " valid=" + item.isValid()
                + " stack=" + (item.isValid() ? item(item.getItemStack()) : "-")
                + " ok=" + valid;
    }

    private String viewDrops(Player player, String operation) {
        var world = player.getWorld();
        if (operation.equals("stale")) {
            var old = lastObserved;
            if (old == null || old.isValid() || old.isInWorld()) throw new AssertionError("pickup left old handle live");
            var replacement = world.dropItem(player.getLocation(), new ItemStack(Material.DIAMOND, 3));
            try {
                old.remove();
                try {
                    old.setItemStack(new ItemStack(Material.COAL));
                    throw new AssertionError("stale handle wrote through");
                } catch (IllegalStateException expected) { }
                return "DP-VIEW stale=" + (replacement.isValid() && replacement.getItemStack().getAmount() == 3
                        && world.getEntity(replacement.getUniqueId()) == replacement);
            } finally {
                replacement.remove();
            }
        }
        if (operation.equals("unloaded")) {
            var far = world.dropItem(player.getLocation().add(10000, 0, 0), new ItemStack(Material.IRON_INGOT));
            try {
                return "DP-VIEW hidden=" + (!far.isInWorld() && !far.isTicking()
                        && world.getEntity(far.getUniqueId()) == null && !world.getEntities().contains(far));
            } finally {
                far.remove();
            }
        }
        var items = world.getEntitiesByClass(org.bukkit.entity.Item.class);
        boolean valid = world.getEntityCount() == world.getEntities().size();
        var reply = new StringBuilder("DP-VIEW n=").append(items.size());
        for (var entity : items) {
            var id = entity.getUniqueId();
            var location = entity.getLocation();
            var chunk = entity.getChunk();
            valid &= entity.isInWorld() && entity.isValid() && entity.isTicking()
                    && world.getEntity(id) == entity && getServer().getEntity(id) == entity
                    && org.bukkit.Bukkit.getEntity(id) == entity && chunk.getWorld() == world
                    && java.util.Arrays.asList(chunk.getEntities()).contains(entity)
                    && world.getEntitiesByClasses(org.bukkit.entity.Item.class, Player.class).contains(entity)
                    && world.getNearbyEntitiesByType(org.bukkit.entity.Item.class, location, 1).contains(entity)
                    && !entity.getNearbyEntities(1, 1, 1).contains(entity);
            var box = entity.getBoundingBox();
            // Intersect the right edge of this item, excluding the location point.
            double x = box.getMaxX();
            var edge = new org.bukkit.util.BoundingBox(x - 0.01, box.getMinY(), box.getMinZ(),
                    x + 0.5, box.getMaxY(), box.getMaxZ());
            valid &= world.getNearbyEntities(edge, other -> other == entity).size() == 1;
            for (var other : getServer().getWorlds()) {
                if (other != world) valid &= other.getEntity(id) == null && !other.getEntities().contains(entity);
            }
            if (operation.equals("near")) {
                valid &= entity == lastDrop && player.getNearbyEntities(8, 8, 8).contains(entity)
                        && entity.getNearbyEntities(8, 8, 8).contains(player);
                entity.setTicksLived(33);
                valid &= entity.getTicksLived() == 33;
            }
            lastObserved = entity;
            reply.append(" row=").append(entity.getEntityId()).append('/').append(entity.getUniqueId())
                    .append('/').append(item(entity.getItemStack())).append('/').append(entity.getOwner());
        }
        return reply.append(" ok=").append(valid).toString();
    }

    private int hides, shows, swings, animationParents, allowedSwings;
    private boolean viewerEventsValid = true;
    private String lastSwing = "-";
    private io.papermc.paper.event.player.PlayerArmSwingEvent lastArm;

    @EventHandler public void hidden(org.bukkit.event.player.PlayerHideEntityEvent event) {
        ++hides;
        viewerEventsValid &= Thread.currentThread() == owner && !event.isAsynchronous()
                && !event.getPlayer().canSee(event.getEntity()) && event.getEntity() instanceof Player;
    }

    @EventHandler public void shown(org.bukkit.event.player.PlayerShowEntityEvent event) {
        ++shows;
        viewerEventsValid &= Thread.currentThread() == owner && !event.isAsynchronous()
                && event.getPlayer().canSee(event.getEntity()) && event.getEntity() instanceof Player;
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void swing(io.papermc.paper.event.player.PlayerArmSwingEvent event) {
        ++swings;
        lastArm = event;
        if (mode.equals("deny-swing")) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void allowed(org.bukkit.event.player.PlayerAnimationEvent event) {
        ++allowedSwings;
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    public void animated(org.bukkit.event.player.PlayerAnimationEvent event) {
        ++animationParents;
        viewerEventsValid &= event == lastArm && Thread.currentThread() == owner && !event.isAsynchronous();
        lastSwing = lastArm.getHand() + "/" + event.getAnimationType() + "/" + event.isCancelled();
    }

    private org.bukkit.plugin.Plugin otherOwner() {
        org.bukkit.plugin.Plugin found = getServer().getPluginManager().getPlugin("VisibilityOwnerProbe");
        if (found == null || !found.isEnabled()) throw new IllegalStateException("No second plugin");
        return found;
    }

    private int inputs, sneakEvents, sprintEvents, toggleAccepted;
    private boolean inputThread = true;
    private org.bukkit.Input retainedInput;
    private final StringBuilder inputLog = new StringBuilder();

    private static int bits(org.bukkit.Input value) {
        return (value.isForward() ? 1 : 0) | (value.isBackward() ? 2 : 0) | (value.isLeft() ? 4 : 0)
                | (value.isRight() ? 8 : 0) | (value.isJump() ? 16 : 0) | (value.isSneak() ? 32 : 0)
                | (value.isSprint() ? 64 : 0);
    }

    private void recordInput(org.bukkit.event.player.PlayerEvent event, String type, int before, int after) {
        inputThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
        if (inputLog.length() < 240) inputLog.append(type).append(before).append('>').append(after).append(',');
    }

    @EventHandler public void keys(org.bukkit.event.player.PlayerInputEvent event) {
        if (retainedInput == null) retainedInput = event.getInput();
        ++inputs;
        recordInput(event, "I", bits(event.getPlayer().getCurrentInput()), bits(event.getInput()));
    }

    @EventHandler public void sneak(org.bukkit.event.player.PlayerToggleSneakEvent event) {
        ++sneakEvents;
        recordInput(event, "C", event.getPlayer().isSneaking() ? 1 : 0, event.isSneaking() ? 1 : 0);
        if (mode.equals("deny-crouch")) event.setCancelled(true);
    }

    @EventHandler public void sprint(org.bukkit.event.player.PlayerToggleSprintEvent event) {
        ++sprintEvents;
        recordInput(event, "R", event.getPlayer().isSprinting() ? 1 : 0, event.isSprinting() ? 1 : 0);
        if (mode.equals("deny-run")) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true, priority = org.bukkit.event.EventPriority.MONITOR)
    public void accepted(org.bukkit.event.player.PlayerToggleSneakEvent event) { ++toggleAccepted; }

    @EventHandler(ignoreCancelled = true, priority = org.bukkit.event.EventPriority.MONITOR)
    public void accepted(org.bukkit.event.player.PlayerToggleSprintEvent event) { ++toggleAccepted; }

    private String bedInfo = "-", bedFail = "-", bedWake = "-", skipCause = "-";
    private int bedEnters, bedLeaves, bedDeep, skips, acceptedBeds;
    private long originalSkip, changedSkip;
    private boolean bedThread = true;

    private void sleepEvent(org.bukkit.event.Event event) {
        bedThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
    }

    @EventHandler public void enterBed(org.bukkit.event.player.PlayerBedEnterEvent event) {
        sleepEvent(event);
        var block = event.getBed();
        var action = event.enterAction();
        var rule = action.canSleep();
        String sleep = rule == io.papermc.paper.block.bed.BedRuleResult.ALLOWED ? "dark" :
                rule == io.papermc.paper.block.bed.BedRuleResult.TOO_MUCH_LIGHT ? "light" : "other";
        bedEnters++;
        bedInfo = event.getBedEnterResult() + "/" + block.getX() + "/" + sleep + "/" +
                action.canSetSpawn().success() + "/" + event.useBed() + "/" + event.isCancelled();
        if (mode.equals("bed-veto")) event.setCancelled(true);
        if (mode.equals("bed-force")) event.setUseBed(org.bukkit.event.Event.Result.ALLOW);
        if (mode.equals("bed-replace")) block.getRelative(-1, 0, 0).setType(Material.STONE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void acceptedBed(org.bukkit.event.player.PlayerBedEnterEvent event) { ++acceptedBeds; }

    @EventHandler public void failBed(io.papermc.paper.event.player.PlayerBedFailEnterEvent event) {
        sleepEvent(event);
        bedFail = event.getFailReason() + "/" + event.getBed().getX() + "/" +
                event.enterAction().canSleep().success() + "/" + event.getWillExplode();
        event.setMessage(net.kyori.adventure.text.Component.text("DP-FAILED-BED"));
    }

    @EventHandler public void leaveBed(org.bukkit.event.player.PlayerBedLeaveEvent event) {
        sleepEvent(event);
        bedLeaves++;
        bedWake = event.getBed().getX() + "/" + event.getPlayer().isSleeping() + "/" + event.shouldSetSpawnLocation();
        if (mode.equals("bed-stay")) event.setCancelled(true);
        if (mode.equals("bed-nospawn")) event.setSpawnLocation(false);
    }

    @EventHandler public void deepSleep(io.papermc.paper.event.player.PlayerDeepSleepEvent event) {
        sleepEvent(event);
        bedThread &= event.getPlayer().getSleepTicks() == 100 && event.getPlayer().isDeeplySleeping();
        ++bedDeep;
        if (mode.equals("bed-shallow")) event.setCancelled(true);
    }

    @EventHandler public void skipTime(org.bukkit.event.world.TimeSkipEvent event) {
        sleepEvent(event);
        ++skips;
        skipCause = event.getSkipReason().name();
        originalSkip = event.getSkipAmount();
        if (mode.equals("bed-freeze")) event.setCancelled(true);
        if (mode.equals("bed-clock")) event.setSkipAmount(432);
        if (mode.equals("bed-later")) event.setSkipAmount(1000);
        changedSkip = event.getSkipAmount();
    }

    private String sleepState(Player player, String action) {
        var world = player.getWorld();
        String result = "-";
        switch (action) {
            case "reset" -> {
                bedInfo = bedFail = bedWake = skipCause = "-";
                bedEnters = bedLeaves = bedDeep = skips = acceptedBeds = 0;
                originalSkip = changedSkip = 0;
            }
            case "sleep", "force" -> result = Boolean.toString(player.sleep(
                    new Location(world, 1, -59, 1), action.equals("force")));
            case "invalid" -> result = Boolean.toString(player.sleep(new Location(world, 0, -59, 4), true));
            case "wake" -> {
                try { player.wakeup(true); result = "ok"; }
                catch (IllegalStateException expected) { result = "awake"; }
            }
            case "ignore" -> player.setSleepingIgnored(true);
            case "include" -> player.setSleepingIgnored(false);
            case "time" -> world.setTime(7000);
            case "full" -> world.setFullTime(world.getFullTime() + 300);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        String bed;
        try {
            var pos = player.getBedLocation();
            bed = pos.getBlockX() + "/" + pos.getBlockY() + "/" + pos.getBlockZ();
        } catch (IllegalStateException expected) { bed = "-"; }
        String occupied = "";
        for (int x = 1; x <= 2; ++x) {
            var data = world.getBlockAt(x, -59, 1).getBlockData().getAsString();
            occupied += data.contains("occupied=true") ? '1' : data.contains("occupied=false") ? '0' : '-';
        }
        return "DP-SLEEP result=" + result + " active=" + player.isSleeping() + " bed=" + bed +
                " pose=" + player.getPose() + " eye=" + player.getEyeHeight() + " occupied=" + occupied +
                " ignored=" + player.isSleepingIgnored() + " deep=" + player.isDeeplySleeping() +
                " ticks=" + player.getSleepTicks() + " y=" + player.getY() +
                " phase=" + world.getTime() + " full=" + world.getFullTime() + " game=" + world.getGameTime() +
                " rule=" + world.getGameRuleValue(org.bukkit.GameRules.PLAYERS_SLEEPING_PERCENTAGE) +
                " events=" + bedEnters + "/" + acceptedBeds + "/" + bedLeaves + "/" + bedDeep +
                " enter=" + bedInfo + " failed=" + bedFail + " leave=" + bedWake + " skips=" + skips +
                " cause=" + skipCause + " original=" + originalSkip + " changed=" + changedSkip + " thread=" + bedThread;
    }

    private float landingDistance;
    private String landingState(Player player, String action) {
        var safe = player.getAttribute(org.bukkit.attribute.Attribute.SAFE_FALL_DISTANCE);
        var scale = player.getAttribute(org.bukkit.attribute.Attribute.FALL_DAMAGE_MULTIPLIER);
        switch (action) {
            case "reset" -> {
                player.setHealth(20);
                player.setSneaking(false);
                safe.setBaseValue(3);
                scale.setBaseValue(1);
                landingDistance = -1;
                player.setFallDistance(0);
            }
            case "safe" -> safe.setBaseValue(8);
            case "scale" -> scale.setBaseValue(1.75);
            case "immune" -> scale.setBaseValue(0);
            case "fragile" -> safe.setBaseValue(0);
            case "sneak" -> player.setSneaking(true);
            case "zero" -> player.setFallDistance(0);
            case "raise" -> player.setFallDistance(8);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        return "DP-LAND y=" + player.getY() + " ground=" + player.isOnGround() +
                " distance=" + player.getFallDistance() + " hp=" + player.getHealth() +
                " glide=" + player.isGliding() + " safe=" + safe.getValue() + " scale=" + scale.getValue() +
                " event=" + damageEvents + "/" + damage + " recorded=" + landingDistance +
                " original=" + (incoming == null ? "-" : incoming.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE)) +
                " thread=" + correctThread;
    }

    private int glideAttempts, acceptedGlide, glideWear;
    private boolean glideThread = true;
    private String glideTransition = "-";

    @EventHandler public void glide(org.bukkit.event.entity.EntityToggleGlideEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        glideThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
        ++glideAttempts;
        glideTransition = player.isGliding() + "/" + event.isGliding();
        if (event.isGliding()) {
            if (mode.equals("deny-glide")) event.setCancelled(true);
            if (mode.equals("replace-glide")) player.getInventory().setChestplate(null);
        } else if (mode.equals("hold-glide")) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = org.bukkit.event.EventPriority.MONITOR)
    public void accepted(org.bukkit.event.entity.EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player) ++acceptedGlide;
    }

    private String glideState(Player player, String action) {
        var inv = player.getInventory();
        switch (action) {
            case "reset" -> {
                glideAttempts = acceptedGlide = glideWear = 0;
                glideTransition = "-";
            }
            case "wrong-slot" -> {
                inv.setChestplate(null);
                inv.setBoots(new ItemStack(Material.ELYTRA));
            }
            case "custom" -> {
                var armor = new ItemStack(Material.LEATHER_CHESTPLATE);
                var meta = armor.getItemMeta();
                meta.setGlider(true);
                armor.setItemMeta(meta);
                inv.setChestplate(armor);
            }
            case "suppressed" -> {
                var wing = new ItemStack(Material.ELYTRA);
                wing.setDurability((short) 3);
                wing.unsetData(io.papermc.paper.datacomponent.DataComponentTypes.GLIDER);
                inv.setChestplate(wing);
            }
            case "wing", "fragile", "worn" -> {
                var wing = new ItemStack(Material.ELYTRA);
                if (!action.equals("wing")) wing.setDurability((short) (Material.ELYTRA.getMaxDurability() -
                        (action.equals("worn") ? 2 : 1)));
                inv.setBoots(null);
                inv.setChestplate(wing);
            }
            case "clear" -> inv.setChestplate(null);
            case "start" -> player.setGliding(true);
            case "stop" -> player.setGliding(false);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        var gear = inv.getChestplate();
        var key = io.papermc.paper.datacomponent.DataComponentTypes.GLIDER;
        String component = gear == null || gear.getType().isAir() ? "-" :
                gear.hasData(key) + "/" + gear.getDataTypes().contains(key) + "/" +
                gear.isDataOverridden(key) + "/" + gear.getItemMeta().isGlider();
        return "DP-GLIDE active=" + player.isGliding() + " pose=" + player.getPose() +
                " eye=" + player.getEyeHeight() + " ground=" + player.isOnGround() +
                " equipped=" + item(gear) + " component=" + component +
                " toggles=" + glideAttempts + "/" + acceptedGlide + " latest=" + glideTransition +
                " wear=" + glideWear + " thread=" + glideThread;
    }

    private int flightCalls, acceptedFlight, gameCalls, acceptedGame;
    private String flightTransition = "-", gameTransition = "-";
    private boolean flightThread = true;
    private org.bukkit.permissions.PermissionAttachment flightPermission;
    private static final String GAME_NODE = "minecraft.command.gamemode";

    @EventHandler public void flight(org.bukkit.event.player.PlayerToggleFlightEvent event) {
        flightThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
        ++flightCalls;
        Player player = event.getPlayer();
        flightTransition = player.isFlying() + "/" + event.isFlying() + "/" + player.getAllowFlight();
        if (mode.equals("deny-flight")) event.setCancelled(true);
        if (mode.equals("revoke-flight")) player.setAllowFlight(false);
    }

    @EventHandler public void switchMode(org.bukkit.event.player.PlayerGameModeChangeEvent event) {
        flightThread &= Thread.currentThread() == owner && !event.isAsynchronous() && getServer().isPrimaryThread();
        ++gameCalls;
        Player player = event.getPlayer();
        gameTransition = player.getGameMode() + "/" + event.getNewGameMode() + "/" + event.getCause();
        if (mode.equals("deny-mode")) {
            event.cancelMessage(net.kyori.adventure.text.Component.text("DP-CANCEL-MODE"));
            event.setCancelled(true);
        }
        if (mode.equals("revoke-op")) player.setOp(false);
        if (mode.equals("reentrant-mode")) player.setGameMode(org.bukkit.GameMode.SPECTATOR);
    }

    @EventHandler(ignoreCancelled = true, priority = org.bukkit.event.EventPriority.MONITOR)
    public void accepted(org.bukkit.event.player.PlayerToggleFlightEvent event) { ++acceptedFlight; }

    @EventHandler(ignoreCancelled = true, priority = org.bukkit.event.EventPriority.MONITOR)
    public void accepted(org.bukkit.event.player.PlayerGameModeChangeEvent event) { ++acceptedGame; }

    private String flightState(Player player, String action) {
        int rejected = 0;
        switch (action) {
            case "clear" -> {
                flightCalls = acceptedFlight = gameCalls = acceptedGame = 0;
                flightTransition = gameTransition = "-";
            }
            case "grant" -> player.setAllowFlight(true);
            case "revoke" -> player.setAllowFlight(false);
            case "fly" -> player.setFlying(true);
            case "land" -> player.setFlying(false);
            case "speed" -> {
                player.setFlySpeed(-.25f);
                player.setWalkSpeed(.50f);
            }
            case "invalid" -> {
                try { player.setFlying(true); } catch (IllegalArgumentException expected) { ++rejected; }
                try { player.setFlySpeed(-1.5f); } catch (IllegalArgumentException expected) { ++rejected; }
                try { player.setFlySpeed(Float.NaN); } catch (IllegalArgumentException expected) { ++rejected; }
                try { player.setWalkSpeed(1.01f); } catch (IllegalArgumentException expected) { ++rejected; }
                try { player.setWalkSpeed(Float.NEGATIVE_INFINITY); } catch (IllegalArgumentException expected) { ++rejected; }
            }
            case "fall" -> player.setFlyingFallDamage(net.kyori.adventure.util.TriState.TRUE);
            case "protect" -> player.setFlyingFallDamage(net.kyori.adventure.util.TriState.FALSE);
            case "op" -> player.setOp(true);
            case "deop" -> player.setOp(false);
            case "allow-node", "deny-node" -> {
                if (flightPermission != null) player.removeAttachment(flightPermission);
                flightPermission = player.addAttachment(this, GAME_NODE, action.equals("allow-node"));
            }
            case "clear-node" -> {
                player.removeAttachment(flightPermission);
                flightPermission = null;
            }
            case "creative" -> player.setGameMode(org.bukkit.GameMode.CREATIVE);
            case "survival" -> player.setGameMode(org.bukkit.GameMode.SURVIVAL);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        var movement = player.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED);
        return "DP-FLIGHT mode=" + player.getGameMode() + " previous=" + player.getPreviousGameMode() +
                " flying=" + player.getAllowFlight() + "/" + player.isFlying() +
                " fall=" + player.hasFlyingFallDamage() + " hp=" + player.getHealth() +
                " speed=" + player.getFlySpeed() + "/" + player.getWalkSpeed() + "/" +
                (movement == null ? "-" : movement.getBaseValue()) +
                " op=" + player.isOp() + "/" + player.hasPermission(GAME_NODE) +
                " toggles=" + flightCalls + "/" + acceptedFlight + " latest=" + flightTransition +
                " changes=" + gameCalls + "/" + acceptedGame + " game=" + gameTransition +
                " rejected=" + rejected + " thread=" + flightThread;
    }

    private String motion(Player player, String action) {
        switch (action) {
            case "clear" -> {
                inputs = sneakEvents = sprintEvents = toggleAccepted = 0;
                inputLog.setLength(0);
            }
            case "crouch" -> player.setSneaking(true);
            case "stand" -> player.setSneaking(false);
            case "run" -> player.setSprinting(true);
            case "walk" -> player.setSprinting(false);
            case "unlisten" -> {
                org.bukkit.event.player.PlayerInputEvent.getHandlerList().unregister((org.bukkit.plugin.Plugin) this);
                org.bukkit.event.player.PlayerToggleSneakEvent.getHandlerList().unregister((org.bukkit.plugin.Plugin) this);
                org.bukkit.event.player.PlayerToggleSprintEvent.getHandlerList().unregister((org.bukkit.plugin.Plugin) this);
            }
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        return "DP-MOTION keys=" + bits(player.getCurrentInput()) +
                " effective=" + (player.isSneaking() ? 1 : 0) + "/" + (player.isSprinting() ? 1 : 0) +
                " eye=" + player.getEyeHeight() + " pose=" + player.getPose() +
                " events=" + inputs + "/" + sneakEvents + "/" + sprintEvents + "/" + toggleAccepted +
                " first=" + (retainedInput == null ? -1 : bits(retainedInput)) +
                " trace=" + inputLog + " thread=" + inputThread;
    }

    private String joinVisibility = "pending";

    @EventHandler public void concealOnJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        Player viewer = event.getPlayer();
        if (!viewer.getName().equals("GearMasked")) return;
        Player actor = getServer().getPlayerExact("DeathVictim");
        var here = viewer.getLocation();
        long chunk = ((long) (here.getBlockZ() >> 4) << 32) | Integer.toUnsignedLong(here.getBlockX() >> 4);
        boolean sent = viewer.isChunkSent(chunk);
        viewer.hidePlayer(this, actor);
        joinVisibility = !viewer.canSee(actor) && getServer().isPrimaryThread() ? (sent ? "late" : "early") : "bad";
    }

    private String playerTrack(Player actor, Player viewer, String action) {
        var inv = actor.getInventory();
        switch (action) {
            case "gear" -> {
                inv.clear();
                inv.setHeldItemSlot(0);
                for (int i = 0; i < 2; ++i) {
                    var sword = new ItemStack(Material.DIAMOND_SWORD);
                    sword.setDurability((short) (7 + i));
                    inv.setItem(i, sword);
                }
                inv.setItemInOffHand(new ItemStack(Material.SHIELD));
                inv.setBoots(new ItemStack(Material.LEATHER_BOOTS));
                inv.setLeggings(new ItemStack(Material.IRON_LEGGINGS));
                inv.setChestplate(new ItemStack(Material.GOLDEN_CHESTPLATE));
                inv.setHelmet(new ItemStack(Material.DIAMOND_HELMET));
                actor.updateInventory();
            }
            // No setter or updateInventory: in-place metadata edits must be observed.
            case "wear" -> inv.getItemInMainHand().setDurability((short) 11);
            case "enchant" -> inv.getItemInMainHand().addUnsafeEnchantment(Enchantment.SHARPNESS, 3);
            case "stamp" -> {
                var stack = inv.getItemInMainHand();
                var meta = stack.getItemMeta();
                meta.getPersistentDataContainer().set(new org.bukkit.NamespacedKey(this, "worn"),
                        org.bukkit.persistence.PersistentDataType.INTEGER, 4242);
                stack.setItemMeta(meta);
            }
            case "off-clear" -> inv.setItemInOffHand(null);
            case "clear" -> inv.clear();
            case "shield" -> actor.startUsingItem(org.bukkit.inventory.EquipmentSlot.OFF_HAND);
            case "release" -> actor.clearActiveItem();
            case "hide" -> viewer.hidePlayer(this, actor);
            case "show" -> viewer.showPlayer(this, actor);
            case "hideEntity" -> viewer.hideEntity(this, actor);
            case "showEntity" -> viewer.showEntity(this, actor);
            case "resetEvents" -> {
                hides = shows = swings = animationParents = allowedSwings = 0;
                lastSwing = "-";
                lastArm = null;
            }
            case "swingMain" -> actor.swingMainHand();
            case "swingOff" -> actor.swingOffHand();
            case "hideOwner" -> viewer.hidePlayer(otherOwner(), actor);
            case "disableOwner" -> {
                var plugin = otherOwner();
                getServer().getPluginManager().disablePlugin(plugin);
                viewerEventsValid &= !plugin.isEnabled();
            }
            case "hideLegacy" -> viewer.hidePlayer(actor);
            case "showLegacy" -> viewer.showPlayer(actor);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        var peers = actor.getTrackedBy();
        var names = new java.util.TreeSet<String>();
        boolean ok = !peers.contains(actor) && peers.equals(actor.getTrackedPlayers()) &&
                viewer.canSee(actor) == viewer.canSee((org.bukkit.entity.Entity) actor);
        for (Player candidate : getServer().getOnlinePlayers()) {
            boolean paired = peers.contains(candidate);
            ok &= paired == actor.isTrackedBy(candidate);
            if (paired) names.add(candidate.getName());
        }
        return "DP-PEER id=" + actor.getEntityId() + " names=" + String.join(",", names) +
                " see=" + viewer.canSee(actor) + " tracked=" + peers.contains(viewer) +
                " slot=" + inv.getHeldItemSlot() + " main=" + item(inv.getItemInMainHand()) +
                " visible=" + hides + "/" + shows + " arms=" + swings + "/" + animationParents + "/" +
                allowedSwings + "/" + lastSwing + " join=" + joinVisibility + " ok=" + (ok && viewerEventsValid);
    }

    private String handResult(Player p, String operation) {
        var inv = p.getInventory();
        switch (operation) {
            case "gear" -> {
                var sword = new ItemStack(Material.DIAMOND_SWORD);
                sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 2);
                sword.setDurability((short) 37);
                inv.setItemInMainHand(sword);
                inv.setItemInOffHand(new ItemStack(Material.APPLE, 5));
                p.updateInventory();
            }
            case "seed" -> {
                inv.setItemInMainHand(new ItemStack(Material.APPLE, 5));
                inv.setItemInOffHand(new ItemStack(Material.SHIELD));
                inv.setItem(12, new ItemStack(Material.IRON_INGOT, 6));
                p.updateInventory();
            }
            case "mutate" -> retainedSwap.setAmount(19);
            case "stop" -> p.clearActiveItem();
            case "start" -> p.startUsingItem(org.bukkit.inventory.EquipmentSlot.HAND);
            case "slot" -> directDrop = String.valueOf(p.dropItem(12, 2, false, it -> it.setPickupDelay(99)) != null);
            case "all" -> directDrop = String.valueOf(p.dropItem(org.bukkit.inventory.EquipmentSlot.OFF_HAND) != null);
            case "boolean" -> directDrop = String.valueOf(p.dropItem(false));
            case "stack" -> {
                var template = new ItemStack(Material.GOLD_INGOT, 2);
                var sent = p.dropItem(template);
                template.setAmount(17);
                directDrop = String.valueOf(sent != null);
            }
            case "async" -> new Thread(() -> {
                try { directDrop = "accepted-" + p.dropItem(false); }
                catch (IllegalStateException expected) { directDrop = "denied"; }
            }, "probe-hand-worker").start();
            case "query-async" -> new Thread(() -> {
                try { directDrop = "accepted-" + p.getWorld().getEntities().size(); }
                catch (IllegalStateException expected) { directDrop = "denied"; }
            }, "probe-world-worker").start();
            case "capacity" -> {
                var reserved = new java.util.ArrayList<org.bukkit.entity.Item>();
                var place = p.getLocation().add(10000, 0, 0);
                try {
                    for (int i = 0; i < 4097; i++) {
                        try { reserved.add(p.getWorld().dropItem(place, new ItemStack(Material.STONE))); }
                        catch (IllegalStateException full) { break; }
                    }
                    if (reserved.size() < 4000 || reserved.size() > 4096) throw new AssertionError(reserved.size());
                    try { directDrop = "accepted-" + p.dropItem(false); }
                    catch (IllegalStateException expected) { directDrop = "full"; }
                } finally {
                    for (var item : reserved) item.remove();
                }
            }
            case "" -> { }
            default -> throw new IllegalArgumentException(operation);
        }
        var main = inv.getItemInMainHand();
        var off = inv.getItemInOffHand();
        boolean valid = lastDrop != null && lastDrop.isValid();
        String published = valid ? item(lastDrop.getItemStack()) + "/"
                + lastDrop.getItemStack().getEnchantmentLevel(Enchantment.SHARPNESS) + "/"
                + p.getUniqueId().equals(lastDrop.getOwner()) + "/" + lastDrop.getEntityId() : "-";
        return "DP-HANDS selected=" + inv.getHeldItemSlot() + " events=" + selections + "/" + swaps + "/" + drops
                + "/" + clicks + " main=" + item(main) + " off=" + item(off) + " pack=" + item(inv.getItem(12))
                + " sharp=" + (main == null ? 0 : main.getEnchantmentLevel(Enchantment.SHARPNESS))
                + "/" + (off == null ? 0 : off.getEnchantmentLevel(Enchantment.SHARPNESS))
                + " active=" + p.hasActiveItem() + " info=" + handInfo + " drop=" + dropInfo
                + " click=" + clickInfo + " published=" + published + " api=" + directDrop + " thread=" + correctThread;
    }

    @EventHandler public void consume(org.bukkit.event.player.PlayerItemConsumeEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        Player p = event.getPlayer();
        ++consumed;
        var view = event.getItem();
        int count = view.getAmount();
        view.setAmount(99);
        consumedItem = event.getHand() + "/" + item(event.getItem()) + "/" + p.getActiveItemUsedTime() +
                "/" + p.getActiveItemRemainingTime() + "/" + (event.getItem().getAmount() == count &&
                event.getReplacement() == null && p.hasActiveItem() && !p.isBlocking());
        switch (mode) {
            case "consume-cancel" -> event.setCancelled(true);
            case "consume-edit" -> {
                event.setItem(new ItemStack(Material.BREAD, 2));
                var result = new ItemStack(Material.DIAMOND_SWORD);
                result.setDurability((short) 23);
                event.setReplacement(result);
            }
            case "consume-swap" -> p.getInventory().setItemInMainHand(new ItemStack(Material.EMERALD, 4));
            case "consume-reentrant" -> p.completeUsingActiveItem();
            case "consume-clear" -> p.clearActiveItem();
            case "consume-empty" -> event.setItem(null);
            case "consume-substitute" -> event.setItem(new ItemStack(Material.BREAD, 3));
            case "consume-air" -> event.setReplacement(new ItemStack(Material.AIR));
            default -> { }
        }
    }

    @EventHandler public void stopUsing(io.papermc.paper.event.player.PlayerStopUsingItemEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        ++stops;
        stopped = item(event.getItem());
        heldTicks = event.getTicksHeldFor();
    }

    @EventHandler public void broken(org.bukkit.event.player.PlayerItemBreakEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        broken++;
        brokenItem = event.getBrokenItem().getType().name();
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player)) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        damageEvents++;
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            landingDistance = ((Player) event.getEntity()).getFallDistance();
        }
        incoming = event;
        damage = event.getDamageSource().getDamageType().getKey().getKey();
        if (mode.equals("mob-deny") || mode.equals("hazard-deny") ||
                mode.startsWith("hunt-") || mode.startsWith("reward-")) {
            event.setCancelled(true);
        }
        if (mode.equals("mob-edit") || mode.equals("hazard-edit")) event.setDamage(8);
        if (mode.equals("deny")) event.setCancelled(true);
        if (mode.equals("immune-during-hit")) {
            ((Player) event.getEntity()).setGameMode(org.bukkit.GameMode.CREATIVE);
        }
        if (mode.equals("adjust")) event.setDamage(2);
    }

    @EventHandler public void death(PlayerDeathEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        deaths++;
        initialReward = event.getDroppedExp();
        initialDrops = event.getDrops().size();
        source = event.getDamageSource().getDamageType().getKey().getKey();
        if (mode.equals("zero")) {
            source = event.getPlayer().getLastDamageCause() == null && event.getPlayer().getKiller() == null
                    ? event.getDamageSource().getDamageType().getKey().getKey() : "stale";
        } else if (attack != null) {
            killer = event.getPlayer().getKiller() != null && event.getPlayer().getLastDamageCause() == attack
                    && event.getPlayer().getKiller() == attack.getDamager()
                    ? event.getPlayer().getKiller().getName() : "wrong-killer";
        }
        if (event.getPlayer() != event.getEntity() || (!mode.equals("zero") &&
                (event.getPlayer().getLastDamageCause() == null ||
                    event.getDamageSource() != event.getPlayer().getLastDamageCause().getDamageSource()))) {
            source = "wrong-source";
        }
        switch (mode) {
            case "revive" -> {
                event.setReviveHealth(13);
                event.setCancelled(true);
            }
            case "loot" -> {
                for (ItemStack item : event.getDrops()) {
                    if (item.getType() == Material.SHIELD) event.getItemsToKeep().add(item);
                }
                event.getDrops().clear();
                event.getDrops().add(new ItemStack(Material.DIAMOND, 2));
                event.setDroppedExp(7);
                event.setNewLevel(3);
                event.setNewTotalExp(41);
                event.setNewExp(2);
                event.deathMessage(Component.text("DEATH-PUBLIC", NamedTextColor.AQUA));
                event.deathScreenMessageOverride(Component.text("DEATH-SCREEN", NamedTextColor.RED));
                event.setDeathSoundVolume(0.25f);
                event.setDeathSoundPitch(0.75f);
            }
            case "silent" -> {
                event.setKeepInventory(true);
                event.getDrops().clear();
                event.setKeepLevel(false);
                event.setShouldDropExperience(false);
                event.setShouldPlayDeathSound(false);
                event.setDeathMessage("INVISIBLE-DEATH");
                event.setShowDeathMessages(false);
            }
            case "levels" -> {
                event.setKeepLevel(true);
                event.setKeepInventory(false);
                event.getDrops().clear();
                event.setDeathMessage(null);
            }
            case "overflow" -> {
                event.getDrops().clear();
                for (int i = 0; i < 4097; ++i) event.getDrops().add(new ItemStack(Material.STONE));
            }
            case "fault" -> throw new IllegalStateException("probe-fault-intended");
            default -> {}
        }
    }

    @EventHandler public void rewards(EntityDeathEvent event) {
        if (!mode.startsWith("reward-") || event instanceof PlayerDeathEvent) return;
        mobDeaths++;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        var mob = event.getEntity();
        var hit = event.getDamageSource();
        boolean linked = hunt != null && mob == hunt.getEntity() && mob.isValid() && mob.isDead() &&
                mob.getHealth() == 0 && mob.getLastDamageCause() == hunt &&
                mob.getKiller() == hunt.getDamager() && hit.getDirectEntity() == hunt.getDamager() &&
                hit.getCausingEntity() == hunt.getDamager() && hit.getDamageType().getKey().getKey().equals("player_attack") &&
                event.getReviveHealth() == mob.getMaxHealth() && !event.isCancelled() && huntSource;
        rewardInfo = linked + "/" + event.getDroppedExp() + "/" + event.getDrops().size() + "/" +
                (event.getDeathSound() == null ? "-" : event.getDeathSound().getKey().getKey()) + "/" +
                event.getDeathSoundCategory() + "/" + mob.getUniqueId() + "/" + mob.getWorld().getEnvironment();
        if (mode.equals("reward-no")) return;
        event.getDrops().clear();
        event.setDroppedExp(17);
        if (mode.equals("reward-revive")) {
            event.setReviveHealth(4.5);
            event.setCancelled(true);
            event.getDrops().add(new ItemStack(Material.DIAMOND, 13));
        } else if (mode.equals("reward-hold")) {
            event.setShouldPlayDeathSound(false);
            event.getDrops().add(new ItemStack(Material.APPLE, 3));
            var sword = new ItemStack(Material.DIAMOND_SWORD);
            sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 2);
            sword.setDurability((short) 37);
            event.getDrops().add(sword);
        } else if (mode.equals("reward-volume")) {
            event.setDroppedExp(0);
            event.setDeathSoundVolume(.35f);
            event.setDeathSoundPitch(1.25f);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR) public void parent(EntityDeathEvent event) {
        if (event instanceof PlayerDeathEvent) parents++;
    }

    @EventHandler public void pickup(PlayerPickupExperienceEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        final ExperienceOrb orb = event.getExperienceOrb();
        ++pickups;
        orbOrigin = orb.getSpawnReason() + "/" + orb.getSourceEntityId() + "/" + orb.getTriggerEntityId() +
                "/" + (orb.isValid() && orb.getEntityId() > 0) + "/" + orb.getExperience();
        if (orb.getEntityId() <= 0 || orb.getSpawnReason() != ExperienceOrb.SpawnReason.PLAYER_DEATH ||
                orb.getSourceEntityId() == null || !orb.isValid()) {
            pickupSource = "invalid";
        } else {
            pickupSource = orb.getSourceEntityId().toString();
            trigger = String.valueOf(orb.getTriggerEntityId());
        }
        if (mode.equals("hold-orb") || mode.equals("reward-hold")) event.setCancelled(true);
        if (mode.equals("loot") && pickups == 1) {
            orb.setExperience(9);
            event.setCancelled(true);
        }
    }

    @EventHandler public void change(PlayerExpChangeEvent event) {
        if (!(event.getSource() instanceof ExperienceOrb)) {
            if (mode.equals("reward-full")) {
                directReward += event.getAmount();
                event.setAmount(event.getAmount() + 2);
            }
            return;
        }
        xpChanges++;
        if (mode.equals("orb-cross")) {
            // Pause this one real pickup while a separate connection crosses
            // x=0. The tick captured its old view before invoking the listener.
            Player watcher = getServer().getPlayer("OrbWatcher");
            var previous = watcher.getSentChunkKeys();
            watcher.sendMessage("DP-ORB-CROSS");
            long end = System.nanoTime() + 2_000_000_000L;
            while (previous.equals(watcher.getSentChunkKeys()) && System.nanoTime() < end) {
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            }
            correctThread &= !previous.isEmpty() && !previous.equals(watcher.getSentChunkKeys());
        }
        if (mode.equals("loot")) event.setAmount(event.getAmount() + 2);
    }

    @EventHandler public void cooldown(PlayerExpCooldownChangeEvent event) {
        if (event.getReason() == PlayerExpCooldownChangeEvent.ChangeReason.PICKUP_ORB) cooldowns++;
    }

    @EventHandler public void level(PlayerLevelChangeEvent event) {
        if (event.getNewLevel() > event.getOldLevel()) levelUps++;
    }

    @EventHandler public void placeBed(org.bukkit.event.block.BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() != Material.BLUE_BED) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        bedPlaced++;
        if (mode.equals("deny-place")) event.setCancelled(true);
        if (mode.equals("replace-head")) {
            event.getPlayer().getWorld().getBlockAt(2, -59, 16).setType(Material.STONE);
        }
    }

    @EventHandler public void breakBed(org.bukkit.event.block.BlockBreakEvent event) {
        if (event.getBlock().getType() != Material.BLUE_BED) return;
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        bedBroken++;
        if (mode.equals("deny-break")) event.setCancelled(true);
        if (mode.equals("no-bed-drop")) event.setDropItems(false);
    }

    @EventHandler public void spawnChange(org.bukkit.event.player.PlayerSpawnChangeEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        spawnCause = event.getCause().name();
        spawnWorld = dimension(event.getNewSpawn());
        paperCause = "-";
        if (mode.equals("reject-point")) event.setCancelled(true);
        if (mode.equals("edit-point")) {
            event.setNewSpawn(new org.bukkit.Location(event.getPlayer().getWorld(), -5, -59, -3));
            event.setForced(true);
        }
    }

    @EventHandler public void paperPoint(com.destroystokyo.paper.event.player.PlayerSetSpawnEvent event) {
        correctThread &= Thread.currentThread() == owner && !event.isAsynchronous();
        paperCause = event.getCause().name();
        paperWorld = dimension(event.getLocation());
        if (mode.equals("cross-point")) {
            var at = event.getLocation();
            at.setWorld(world(org.bukkit.World.Environment.THE_END));
            event.setLocation(at);
        }
        if (mode.equals("reject-paper")) event.setCancelled(true);
        if (mode.equals("edit-point")) {
            if (event.getLocation().getBlockX() != -5 || !event.isForced()) throw new AssertionError();
            event.setLocation(new org.bukkit.Location(event.getPlayer().getWorld(), -3, -59, -6, 24, 6));
            event.setNotifyPlayer(true);
            event.setNotification(net.kyori.adventure.text.Component.text("DP-NOTIFIED"));
        }
    }

    @EventHandler public void respawn(PlayerRespawnEvent event) {
        ++respawns;
        respawnWorld = dimension(event.getRespawnLocation());
        if (mode.equals("cross-anchor")) {
            var at = event.getRespawnLocation();
            at.setWorld(world(org.bukkit.World.Environment.THE_END));
            event.setRespawnLocation(at);
        }
        if (mode.equals("cross-respawn")) {
            var at = event.getRespawnLocation();
            at.setWorld(world(org.bukkit.World.Environment.NETHER));
            event.setRespawnLocation(at);
        }
        final AbstractRespawnEvent parent = event;
        spawnFlags = parent.isBedSpawn() + "/" + parent.isAnchorSpawn() + "/" + parent.isMissingRespawnBlock();
        correctThread &= Thread.currentThread() == owner && !parent.isAsynchronous()
                && parent.getRespawnReason() == PlayerRespawnEvent.RespawnReason.DEATH;
        if (mode.equals("redirect") || mode.equals("redirect-anchor")) {
            final var location = event.getRespawnLocation();
            location.setX(11.5);
            location.setY(mode.equals("redirect-anchor") ? 128 : -59);
            location.setZ(8.5);
            location.setYaw(63);
            location.setPitch(-14);
            event.setRespawnLocation(location);
            location.setX(31.5);
        }
        if (mode.equals("invalid")) {
            final var location = event.getRespawnLocation();
            location.setY(Double.NaN);
            event.setRespawnLocation(location);
        }
    }

    @EventHandler public void mend(PlayerItemMendEvent event) {
        repairs++;
        if (mode.equals("deny-mend")) event.setCancelled(true);
    }

    private org.bukkit.World world(org.bukkit.World.Environment env) {
        return getServer().getWorlds().stream().filter(w -> w.getEnvironment() == env)
                .findFirst().orElseThrow();
    }

    private static String dimension(org.bukkit.Location at) {
        return at == null ? "-" : at.getWorld().getEnvironment().name();
    }

    private static String point(org.bukkit.Location at) {
        return at == null ? "-" : at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ() +
                "," + (int) at.getYaw() + "," + (int) at.getPitch();
    }

    private static String item(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR ? "-" :
                stack.getType().name() + "/" + stack.getAmount() + "/" + stack.getDurability();
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 2 && args[0].equals("mode")) {
            mode = args[1];
            selections = swaps = drops = clicks = 0;
            handInfo = dropInfo = clickInfo = directDrop = "-";
            lastDrop = null;
            retainedSwap = null;
            byEntity = bedPlaced = bedBroken = 0;
            mobActor = mobStrikeTick = mobFirstTick = 0;
            resetEvents = wearEvents = broken = requestedWear = 0;
            stops = heldTicks = disabled = itemCooldowns = groupCooldowns = 0;
            stopped = cooldownGroup = disableSource = "-";
            consumed = teleportCount = changedCount = 0;
            teleportInfo = changedInfo = asyncReply = "-";
            consumedItem = "-";
            cooldownBefore = -1;
            brokenItem = "-";
            attack = hunt = null;
            attempts = mobDeaths = directReward = 0;
            rewardInfo = orbOrigin = "-";
            huntSource = false;
            incoming = null;
            mobInfo = "-";
            damager = killer = trigger = "-";
            damageEvents = deaths = parents = pickups = xpChanges = cooldowns = levelUps = repairs = respawns = 0;
            source = damage = pickupSource = mealItem = exhaustionReason = "-";
            fast = slow = exhaustions = meals = hungerEvents = mealStart = 0;
            sender.sendMessage("DP-MODE=" + mode);
        } else if (args.length == 3 && args[0].equals("sleep")) {
            sender.sendMessage(sleepState(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("landing")) {
            sender.sendMessage(landingState(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("glide")) {
            sender.sendMessage(glideState(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("flight")) {
            sender.sendMessage(flightState(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("motion")) {
            sender.sendMessage(motion(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 4 && args[0].equals("playertrack")) {
            sender.sendMessage(playerTrack(getServer().getPlayer(args[1]), getServer().getPlayer(args[2]), args[3]));
        } else if (args.length == 3 && args[0].equals("pile")) {
            sender.sendMessage(pileResult(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("catchitem")) {
            sender.sendMessage(pickupResult(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length == 3 && args[0].equals("trackdrop")) {
            sender.sendMessage(trackDrop(getServer().getPlayer(args[1]), args[2]));
        } else if (args.length >= 2 && args[0].equals("viewdrop")) {
            sender.sendMessage(viewDrops(getServer().getPlayer(args[1]), args.length > 2 ? args[2] : ""));
        } else if (args.length >= 2 && args[0].equals("hands")) {
            sender.sendMessage(handResult(getServer().getPlayer(args[1]), args.length > 2 ? args[2] : ""));
        } else if (args.length >= 2 && args[0].equals("point")) {
            final Player p = getServer().getPlayer(args[1]);
            if (args.length == 3) switch (args[2]) {
                case "force" -> {
                    final var at = new org.bukkit.Location(p.getWorld(), 13, 82, -4, 103, -18);
                    p.setBedSpawnLocation(at, true);
                    at.setX(12345);
                    p.getRespawnLocation().setX(54321);
                    p.getBedSpawnLocation().setX(10000);
                }
                case "edge-half", "edge-exit", "edge-load", "edge-state" -> {
                    final var overworld = world(org.bukkit.World.Environment.NORMAL);
                    if (args[2].equals("edge-half")) {
                        overworld.loadChunk(9, 8);
                        overworld.getBlockAt(159, 300, 136).setBlockData(
                                getServer().createBlockData("minecraft:red_bed[part=head,facing=west]"), false);
                        p.setRespawnLocation(new Location(overworld, 159, 300, 136), false);
                    } else if (args[2].equals("edge-exit")) {
                        // The bed fits inside chunk 9. Only the unloaded east side can offer a floor.
                        overworld.getBlockAt(159, 300, 136).setBlockData(
                                getServer().createBlockData("minecraft:red_bed[part=head,facing=east]"), false);
                        overworld.getBlockAt(158, 300, 136).setBlockData(
                                getServer().createBlockData("minecraft:red_bed[part=foot,facing=east]"), false);
                        for (int x = 158; x <= 159; ++x) {
                            overworld.getBlockAt(x, 299, 136).setType(Material.STONE, false);
                            overworld.getBlockAt(x, 301, 136).setType(Material.STONE, false);
                        }
                    } else if (args[2].equals("edge-load")) {
                        overworld.loadChunk(10, 8);
                        overworld.getBlockAt(160, 299, 136).setType(Material.STONE, false);
                    }
                    if (overworld.isChunkLoaded(10, 8) != args[2].equals("edge-load")) {
                        throw new AssertionError("Respawn must not implicitly load the adjacent chunk");
                    }
                }
                case "remote" -> p.setRespawnLocation(new org.bukkit.Location(
                        world(org.bukkit.World.Environment.NORMAL), 4, 128, -3, 60, 14), true);
                case "last" -> p.setLastDeathLocation(new org.bukkit.Location(
                        world(org.bukkit.World.Environment.THE_END), -23, 79, 7));
                case "clear" -> p.setRespawnLocation(null);
                case "forget" -> p.setLastDeathLocation(null);
                default -> throw new IllegalArgumentException(args[2]);
            }
            final var last = p.getLastDeathLocation();
            if (last != null) last.setX(11111);
            sender.sendMessage("DP-POINT=" + point(p.getRespawnLocation()) +
                    " bed=" + point(p.getBedSpawnLocation()) + " last=" + point(p.getLastDeathLocation()) +
                    " flags=" + spawnFlags + " thread=" + correctThread + " causes=" + spawnCause + "/" + paperCause +
                    " beds=" + bedPlaced + "/" + bedBroken +
                    " worlds=" + p.getWorld().getEnvironment() + "/" + dimension(p.getRespawnLocation()) +
                    "/" + dimension(p.getLastDeathLocation()) + " events=" + spawnWorld + "/" + paperWorld +
                    "/" + respawnWorld);
        } else if (args.length == 2 && args[0].equals("owned")) {
            final Player p = (Player) sender;
            final Player recipient = getServer().getPlayer(args[1]);
            final StringBuilder answer = new StringBuilder("DP-OWNED=");
            final var location = p.getLocation();
            for (int count = 2; count <= 4; ++count) {
                final org.bukkit.entity.Item item = p.getWorld().dropItem(location, new ItemStack(Material.APPLE, count));
                final var uuid = count == 2 ? recipient.getUniqueId() : p.getUniqueId();
                item.setOwner(uuid);
                if (!uuid.equals(item.getOwner())) throw new AssertionError("owner mismatch");
                if (count == 4) {
                    item.setOwner(null);
                    if (item.getOwner() != null) throw new AssertionError("owner not cleared");
                }
                item.setPickupDelay(0);
                answer.append(item.getEntityId()).append('/').append(item.getUniqueId()).append(' ');
            }
            sender.sendMessage(answer.toString());
        } else if (args.length == 3 && args[0].equals("pickup")) {
            final Player p = getServer().getPlayer(args[1]);
            p.setCanPickupItems(Boolean.parseBoolean(args[2]));
            sender.sendMessage("DP-PICKUP=" + p.getCanPickupItems());
        } else if (args.length == 5 && args[0].equals("gear")) {
            var player = (Player) sender;
            var victim = getServer().getPlayer(args[1]);
            var weapon = new ItemStack(switch (args[2]) {
                case "axe" -> Material.IRON_AXE;
                case "spear" -> Material.DIAMOND_SPEAR;
                case "mace" -> Material.MACE;
                default -> Material.DIAMOND_SWORD;
            });
            switch (args[2]) {
                case "sharp" -> weapon.addUnsafeEnchantment(Enchantment.SHARPNESS, 5);
                case "smite" -> weapon.addUnsafeEnchantment(Enchantment.SMITE, 3);
                case "bane" -> weapon.addUnsafeEnchantment(Enchantment.BANE_OF_ARTHROPODS, 3);
                case "impale" -> weapon.addUnsafeEnchantment(Enchantment.IMPALING, 3);
                case "push" -> weapon.addUnsafeEnchantment(Enchantment.KNOCKBACK, 2);
                case "mace" -> weapon.addUnsafeEnchantment(Enchantment.BREACH, 4);
                case "break" -> weapon.setDurability((short) 1560);
                case "eternal" -> {
                    var meta = weapon.getItemMeta();
                    meta.setUnbreakable(true);
                    weapon.setItemMeta(meta);
                }
            }
            player.getInventory().setItemInMainHand(weapon);
            var armor = new ItemStack[4];
            if (!args[3].equals("none")) {
                String material = args[3].equals("netherite") ? "NETHERITE" : "DIAMOND";
                String[] slots = {"BOOTS", "LEGGINGS", "CHESTPLATE", "HELMET"};
                for (int i = 0; i < slots.length; i++) {
                    armor[i] = new ItemStack(Material.valueOf(material + "_" + slots[i]));
                    if (args[3].equals("protect")) armor[i].addUnsafeEnchantment(Enchantment.PROTECTION, 4);
                    if (args[3].equals("feather") && i == 0) armor[i].addUnsafeEnchantment(Enchantment.FEATHER_FALLING, 4);
                    if (args[3].equals("blast") && i == 0) armor[i].addUnsafeEnchantment(Enchantment.BLAST_PROTECTION, 4);
                    if (args[3].equals("fire") && i == 1) armor[i].addUnsafeEnchantment(Enchantment.FIRE_PROTECTION, 4);
                    if (args[3].equals("arrow") && i == 2) armor[i].addUnsafeEnchantment(Enchantment.PROJECTILE_PROTECTION, 4);
                }
            }
            victim.getInventory().setArmorContents(armor);
            victim.setHealth(20);
            victim.setAbsorptionAmount(Double.parseDouble(args[4]));
            sender.sendMessage("DP-GEAR=" + item(player.getInventory().getItemInMainHand()));
        } else if (args.length == 2 && args[0].equals("speed")) {
            Player player = (Player) sender;
            player.getAttribute(org.bukkit.attribute.Attribute.ATTACK_SPEED).setBaseValue(
                    args[1].equals("normal") ? 4 : 1);
            if (args[1].equals("reset")) player.resetCooldown();
            sender.sendMessage("DP-SPEED=" + player.getAttackCooldown() + "/" + player.getCooledAttackStrength(0));
        } else if (args.length == 2 && args[0].equals("defense")) {
            Player p = getServer().getPlayer(args[1]);
            var last = incoming;
            sender.sendMessage("DP-DEFENSE hp=" + p.getHealth() + "/" + p.getAbsorptionAmount()
                    + " event=" + damageEvents + "/" + damage + " mob=" + mobInfo
                    + " retained=" + (retained != null && retained.isValid()) + "/"
                    + (retained == null ? "none" : retained.getHealth())
                    + " cause=" + (last != null && p.getLastDamageCause() == last)
                    + " wear=" + wearEvents + "/" + requestedWear
                    + " hit=" + (last == null ? "-" :
                        last.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE) + "/" + last.getDamage() +
                        "/" + last.getDamage(EntityDamageEvent.DamageModifier.ARMOR) +
                        "/" + last.getDamage(EntityDamageEvent.DamageModifier.RESISTANCE) +
                        "/" + last.getDamage(EntityDamageEvent.DamageModifier.MAGIC) +
                        "/" + last.getDamage(EntityDamageEvent.DamageModifier.ABSORPTION) +
                        "/" + last.getFinalDamage())
                    + " thread=" + correctThread);
        } else if (args.length >= 2 && args[0].equals("travel")) {
            final Player p = getServer().getPlayer(args[1]);
            String response = "-";
            if (args.length > 2) {
                var to = new org.bukkit.Location(p.getWorld(), 10.5, -59, 3.5, 54, -13);
                switch (args[2]) {
                    case "local" -> response = String.valueOf(p.teleport(to));
                    case "remote", "async", "worker", "stale" -> {
                        to.setWorld(world(org.bukkit.World.Environment.NETHER));
                        to.setY(130);
                        if (args[2].equals("remote")) response = String.valueOf(p.teleport(to));
                        else if (args[2].equals("worker")) {
                            var thread = new Thread(() -> asyncTeleport(p, to), "travel-probe");
                            thread.setDaemon(true);
                            thread.start();
                        } else asyncTeleport(args[2].equals("stale") ? retainedPlayer : p, to);
                    }
                    case "same" -> {
                        var copy = p.getLocation();
                        copy.setWorld(world(org.bukkit.World.Environment.THE_END));
                        response = String.valueOf(p.teleport(copy));
                    }
                    case "home" -> {
                        to.setWorld(world(org.bukkit.World.Environment.NORMAL));
                        response = String.valueOf(p.teleport(to));
                    }
                    case "retain" -> retainedPlayer = p;
                    case "entity" -> response = String.valueOf(p.teleport((org.bukkit.entity.Entity) sender));
                    case "remote-flags" -> {
                        to.setWorld(world(org.bukkit.World.Environment.THE_END));
                        to.setY(110);
                        response = String.valueOf(p.teleport(to, io.papermc.paper.entity.TeleportFlag.Relative.values()));
                    }
                    case "flags" -> response = String.valueOf(p.teleport(to,
                            org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN,
                            io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_X,
                            io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_Z,
                            io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_ROTATION));
                    case "nan" -> {
                        to.setYaw(Float.NaN);
                        try { p.teleport(to); response = "accepted"; }
                        catch (IllegalArgumentException expected) { response = "invalid"; }
                    }
                    default -> throw new IllegalArgumentException(args[2]);
                }
            }
            sender.sendMessage("DP-TRAVEL ok=" + response + " location=" + dimension(p.getLocation()) +
                    "/" + point(p.getLocation()) + " events=" + teleportCount + "/" + teleportInfo +
                    " changed=" + changedCount + "/" + changedInfo + " async=" + asyncReply +
                    " thread=" + correctThread);
        } else if (args.length >= 2 && args[0].equals("meal")) {
            Player p = getServer().getPlayer(args[1]);
            if (p == null) {
                sender.sendMessage("DP-MEAL offline=true");
                return true;
            }
            var inv = p.getInventory();
            if (args.length == 3) switch (args[2]) {
                case "start" -> p.startUsingItem(org.bukkit.inventory.EquipmentSlot.HAND);
                case "finish" -> p.completeUsingActiveItem();
                case "skip" -> p.setActiveItemRemainingTime(2);
                case "clear" -> p.clearActiveItem();
                case "full" -> {
                    for (int i = 0; i < 36; ++i) inv.setItem(i, new ItemStack(Material.STONE, 64));
                    inv.setItemInOffHand(new ItemStack(Material.HONEY_BOTTLE, 2));
                    p.updateInventory();
                }
                case "space" -> { inv.setItem(35, null); p.updateInventory(); }
                default -> throw new IllegalArgumentException(args[2]);
            }
            int bottles = 0;
            for (var stack : inv.getStorageContents()) {
                if (stack != null && stack.getType() == Material.GLASS_BOTTLE) bottles += stack.getAmount();
            }
            var effects = new StringBuilder();
            for (var effect : p.getActivePotionEffects()) {
                effects.append(effect.getType().getKey().getKey()).append('/').append(effect.getAmplifier()).append(',');
            }
            sender.sendMessage("DP-MEAL hp=" + p.getHealth() + "/" + p.getAbsorptionAmount() +
                    " main=" + item(inv.getItemInMainHand()) + " off=" + item(inv.getItemInOffHand()) +
                    " bottles=" + bottles + " active=" + p.hasActiveItem() + "/" + p.isBlocking() +
                    " ticks=" + p.getActiveItemUsedTime() + "/" + p.getActiveItemRemainingTime() +
                    " events=" + consumed + "/" + consumedItem + " food=" + p.getFoodLevel() + "/" + p.getSaturation() +
                    " meals=" + meals + "/" + mealItem + " stop=" + stops + "/" + heldTicks + "/" + stopped +
                    " effects=" + effects + " cool=" + p.getCooldown(Material.CHORUS_FRUIT) +
                    " loc=" + point(p.getLocation()) + " thread=" + correctThread);
        } else if (args.length >= 2 && args[0].equals("guard")) {
            Player p = getServer().getPlayer(args[1]);
            var inv = p.getInventory();
            var shield = new ItemStack(Material.SHIELD);
            var shieldKey = net.kyori.adventure.key.Key.key("minecraft:shield");
            var custom = net.kyori.adventure.key.Key.key("probe:other");
            if (args.length == 3) switch (args[2]) {
                case "main", "off", "fragile" -> {
                    p.clearActiveItem();
                    if (args[2].equals("fragile")) shield.setDurability((short) 335);
                    var apple = new ItemStack(Material.APPLE, 3);
                    inv.setItemInMainHand(args[2].equals("main") ? shield : apple);
                    inv.setItemInOffHand(args[2].equals("main") ? apple : shield);
                    p.setShieldBlockingDelay(5);
                    p.updateInventory();
                }
                case "slow" -> p.setShieldBlockingDelay(100);
                case "normal" -> p.setShieldBlockingDelay(5);
                case "now" -> p.setShieldBlockingDelay(0);
                case "swap" -> inv.setItemInOffHand(new ItemStack(Material.APPLE, 7));
                case "api" -> p.startUsingItem(org.bukkit.inventory.EquipmentSlot.OFF_HAND);
                case "clear" -> p.clearActiveItem();
                case "timer" -> p.setActiveItemRemainingTime(71930);
                case "item" -> p.setCooldown(shield, 200);
                case "material" -> p.setCooldown(Material.SHIELD, 200);
                case "reset" -> p.setCooldown(shieldKey, 0);
                case "group" -> p.setCooldown(custom, 45);
                default -> throw new IllegalArgumentException(args[2]);
            }
            var hit = attack;
            var block = EntityDamageEvent.DamageModifier.BLOCKING;
            int cooldown = p.getCooldown(shield);
            boolean same = p.getCooldown(Material.SHIELD) == cooldown && p.getCooldown(shieldKey) == cooldown &&
                    p.hasCooldown(Material.SHIELD) == (cooldown > 0) && p.hasCooldown(shield) == (cooldown > 0) &&
                    p.hasActiveItem() == p.isHandRaised() && p.getActiveItemHand() == p.getHandRaised() &&
                    p.getActiveItemUsedTime() == p.getHandRaisedTime() &&
                    p.getActiveItemRemainingTime() == p.getItemInUseTicks() &&
                    p.getActiveItemRemainingTime() == p.getItemUseRemainingTime() &&
                    item(p.getActiveItem()).equals(item(p.getItemInUse()));
            sender.sendMessage("DP-GUARD hp=" + p.getHealth() + "/" + p.getAbsorptionAmount() +
                    " clock=" + getServer().getCurrentTick() + " actor=" + mobActor +
                    " ticks=" + mobFirstTick + "/" + mobStrikeTick + " pose=" + p.getPose() +
                    " main=" + item(inv.getItemInMainHand()) + " off=" + item(inv.getItemInOffHand()) +
                    " facing=" + p.getYaw() + " active=" + p.hasActiveItem() + "/" + p.isBlocking() + "/" +
                    p.getActiveItemHand() + "/" + p.getShieldBlockingDelay() +
                    " use=" + item(p.getItemInUse()) + " timer=" + p.getActiveItemUsedTime() +
                    "/" + p.getActiveItemRemainingTime() + " stop=" + stops + "/" + heldTicks + "/" + stopped +
                    " shield=" + disabled + "/" + disableSource + " cooldown=" + cooldown + "/" +
                    p.getCooldown(custom) + " events=" + itemCooldowns + "/" + groupCooldowns + "/" + cooldownGroup +
                    " hit=" + byEntity + (hit == null ? "" : "/" + hit.getDamage() + "/" +
                        hit.getDamage(block) + "/" + hit.getFinalDamage()) +
                    " reset=" + resetEvents + "/" + ((Player) sender).getAttackCooldown() +
                    " wear=" + wearEvents + "/" + requestedWear + " broken=" + broken + "/" + brokenItem +
                    " thread=" + (same && correctThread));
        } else if (args.length == 1 && args[0].equals("rewards")) {
            var p = (Player) sender;
            int apples = 0, swords = 0;
            for (var stack : p.getInventory().getStorageContents()) {
                if (stack == null) continue;
                if (stack.getType() == Material.APPLE) apples += stack.getAmount();
                if (stack.getType() == Material.DIAMOND_SWORD && stack.getDurability() == 37 &&
                        stack.getEnchantmentLevel(Enchantment.SHARPNESS) == 2) swords += stack.getAmount();
            }
            sender.sendMessage("DP-REWARDS count=" + mobDeaths + " info=" + rewardInfo +
                    " items=" + apples + "/" + swords + " xp=" + p.getTotalExperience() +
                    " origin=" + orbOrigin + " pickups=" + pickups + "/" + xpChanges +
                    " direct=" + directReward + " thread=" + correctThread);
        } else if (args.length == 1 && args[0].equals("hunt")) {
            var p = (Player) sender;
            String result = "DP-HUNT count=" + attempts + " hand=" + item(p.getInventory().getItemInMainHand())
                    + " wear=" + wearEvents + "/" + requestedWear + " reset=" + resetEvents + "/"
                    + cooldownBefore + "/" + p.getAttackCooldown() + " broken=" + broken + "/" + brokenItem;
            if (hunt != null) {
                var mob = (org.bukkit.entity.LivingEntity) hunt.getEntity();
                result += " mob=" + mob.getEntityId() + "/" + mob.getUniqueId() + "/" + mob.getType().name() +
                        " hp=" + beforeMob + "/" + mob.getHealth() + "/" + mob.getMaxHealth() +
                        " alive=" + mob.isValid() + "/" + !mob.isDead() + " hit=" +
                        hunt.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE) + "/" + hunt.getDamage() + "/" +
                        hunt.getDamage(EntityDamageEvent.DamageModifier.ARMOR) + "/" + hunt.getFinalDamage() +
                        " source=" + huntSource + " crit=" + hunt.isCritical();
            }
            sender.sendMessage(result + " thread=" + correctThread);
        } else if (args.length == 2 && args[0].equals("melee")) {
            Player player = (Player) sender;
            Player victim = getServer().getPlayer(args[1]);
            String armor = "";
            for (var piece : victim.getInventory().getArmorContents()) {
                armor += (piece == null || piece.getType() == Material.AIR ? "-" : piece.getDurability()) + "/";
            }
            var hit = attack;
            String modifiers = hit == null ? "-" :
                    hit.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE) + "/" + hit.getDamage() + "/"
                    + hit.getDamage(EntityDamageEvent.DamageModifier.ARMOR) + "/"
                    + hit.getDamage(EntityDamageEvent.DamageModifier.RESISTANCE) + "/"
                    + hit.getDamage(EntityDamageEvent.DamageModifier.MAGIC) + "/"
                    + hit.getDamage(EntityDamageEvent.DamageModifier.ABSORPTION) + "/" + hit.getFinalDamage();
            sender.sendMessage("DP-MELEE hp=" + victim.getHealth() + "/" + victim.getAbsorptionAmount() +
                    " hand=" + item(player.getInventory().getItemInMainHand()) + " armor=" + armor +
                    " hit=" + modifiers + " crit=" + (hit != null && hit.isCritical()) +
                    " reset=" + resetEvents + "/" + cooldownBefore + "/" + player.getAttackCooldown() +
                    " wear=" + wearEvents + "/" + requestedWear + " broken=" + broken + "/" + brokenItem +
                    " cause=" + (hit != null && victim.getLastDamageCause() == hit) +
                    " damage=" + damageEvents + "/" + byEntity + "/" + damager + " thread=" + correctThread);
        } else if (args.length == 3 && args[0].equals("injure")) {
            final Player victim = getServer().getPlayer(args[1]);
            switch (args[2]) {
                case "generic" -> victim.damage(1.0);
                case "entity" -> victim.damage(1.0, (Player) sender);
                case "empty" -> victim.damage(0.0, (Player) sender);
                case "source", "fire", "drown", "freeze" -> victim.damage(1.0,
                        org.bukkit.damage.DamageSource.builder(switch (args[2]) {
                            case "fire" -> org.bukkit.damage.DamageType.LAVA;
                            case "drown" -> org.bukkit.damage.DamageType.DROWN;
                            case "freeze" -> org.bukkit.damage.DamageType.FREEZE;
                            default -> org.bukkit.damage.DamageType.FALL;
                        }).build());
                case "zero" -> victim.setHealth(0);
                default -> throw new IllegalArgumentException(args[2]);
            }
            sender.sendMessage("DP-INJURE=" + victim.getHealth());
        } else if (args.length == 2 && args[0].equals("experience")) {
            final Player p = getServer().getPlayer(args[1]);
            p.setTotalExperience(41);
            p.setExperienceLevelAndProgress(29);
            p.giveExpLevels(1);
            boolean good = p.getTotalExperience() == 41 && p.getLevel() == 4
                    && Math.abs(p.getExp() - 2f / 13f) < 1e-6;
            p.giveExpLevels(-1);
            p.giveExp(2);
            good &= p.getTotalExperience() == 43 && p.getLevel() == 3 && p.calculateTotalExperiencePoints() == 31;
            int errors = 0;
            try { p.setLevel(-1); } catch (IllegalArgumentException expected) { ++errors; }
            try { p.setTotalExperience(-1); } catch (IllegalArgumentException expected) { ++errors; }
            try { p.setExperienceLevelAndProgress(-1); } catch (IllegalArgumentException expected) { ++errors; }
            try { p.setExp(Float.NaN); } catch (IllegalArgumentException expected) { ++errors; }
            sender.sendMessage("DP-XP-API=" + good + "/" + errors);
        } else if (args.length >= 2 && args[0].equals("food")) {
            final Player p = getServer().getPlayer(args[1]);
            if (args.length == 9) {
                p.setHealth(Double.parseDouble(args[2]));
                p.setFoodLevel(Integer.parseInt(args[3]));
                p.setSaturation(Float.parseFloat(args[4]));
                p.setExhaustion(Float.parseFloat(args[5]));
                p.setSaturatedRegenRate(Integer.parseInt(args[6]));
                p.setUnsaturatedRegenRate(Integer.parseInt(args[7]));
                p.setStarvationRate(Integer.parseInt(args[8]));
                p.sendHealthUpdate();
            }
            sender.sendMessage("DP-FOOD " + p.getHealth() + "/" + p.getFoodLevel() + "/" + p.getSaturation()
                    + "/" + p.getExhaustion() + " rates=" + p.getSaturatedRegenRate() + "/"
                    + p.getUnsaturatedRegenRate() + "/" + p.getStarvationRate()
                    + " heal=" + fast + "/" + slow + " exhaust=" + exhaustions + "/" + exhaustionReason
                    + " hunger=" + hungerEvents + " meals=" + meals + "/" + mealItem + "/" + mealStart
                    + " thread=" + correctThread);
        } else if (args.length == 2 && args[0].equals("state")) {
            Player player = getServer().getPlayer(args[1]);
            sender.sendMessage("DP-STATE hp=" + player.getHealth() + " xp=" + player.getLevel() +
                    "/" + player.getTotalExperience() + " main=" + item(player.getInventory().getItemInMainHand()) +
                    " off=" + item(player.getInventory().getItemInOffHand()));
        } else if (args.length == 2 && args[0].equals("tool")) {
            final Player player = getServer().getPlayer(args[1]);
            final var sword = new ItemStack(Material.DIAMOND_SWORD);
            sword.addUnsafeEnchantment(Enchantment.MENDING, 1);
            sword.setDurability((short) 8);
            player.getInventory().setItemInMainHand(sword);
            sender.sendMessage("DP-TOOL=" + item(sword));
        } else if (args.length == 2 && args[0].equals("vanish")) {
            final Player player = getServer().getPlayer(args[1]);
            final var sword = new ItemStack(Material.DIAMOND_SWORD);
            sword.addUnsafeEnchantment(Enchantment.VANISHING_CURSE, 1);
            player.getInventory().setItemInMainHand(sword);
            sender.sendMessage("DP-VANISH=" + item(sword));
        } else {
            sender.sendMessage("DP-COUNTS damage=" + damageEvents + "/" + damage +
                    " death=" + deaths + "/" + parents + "/" + source + " initial=" +
                    initialReward + "/" + initialDrops + " pickups=" + pickups + "/" + xpChanges +
                    "/" + cooldowns + " levelups=" + levelUps + " repairs=" + repairs +
                    " thread=" + correctThread + " respawns=" + respawns + " from=" + pickupSource +
                    " attack=" + byEntity + "/" + damager + " killer=" + killer + " trigger=" + trigger);
        }
        return true;
    }
}
