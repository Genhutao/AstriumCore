package com.mcchajian.rt.player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.advancement.AdvancementService;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.recipe.RecipeBook;
import org.bukkit.Material;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Session-owned recipe book and advancements for connections that have entered PLAY. */
public final class PlayerProgression {
    private static final int ADVANCEMENTS_PACKET = 0x80;
    private static final int SELECT_ADVANCEMENT_TAB_PACKET = 0x53;
    private static final int READY_PER_TICK = 16;
    private static final ConcurrentHashMap<Integer, Session> SESSIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Session> OWNERS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Session> READY = new ConcurrentLinkedQueue<>();

    private static WorldProgression worldProgression;

    private record WorldProgression(Path directory, AdvancementService service, Map<Material, String> inventoryItems) {
    }

    private PlayerProgression() {}

    static void load(McPlayer player, byte[] payload) {
        UUID uuid = player.getUniqueId();
        if (uuid == null) {
            return;
        }
        int id = player.getNetworkEntityId();
        WorldProgression world = null;
        try {
            Path directory = player.getWorld().getWorldPath().toAbsolutePath().normalize().resolve("advancements");
            world = world(directory);
        } catch (IOException | RuntimeException failure) {
            System.err.println("[advancements] Could not initialize world progress for " + uuid + ": " + failure);
        }
        Session session = new Session(player, uuid, world);
        session.book.loadPayload(payload);
        if (OWNERS.putIfAbsent(uuid, session) != null) {
            return;
        }
        if (SESSIONS.putIfAbsent(id, session) != null) {
            OWNERS.remove(uuid, session);
            return;
        }
        if (world != null && !world.inventoryItems().isEmpty()) {
            session.inventory.setCommittedStackListener(session::inventoryChanged);
        }
    }

    static void ready(int entityId) {
        Session session = SESSIONS.get(entityId);
        if (session != null) {
            session.markReady();
        }
    }

    static void requestTab(int entityId, String id) {
        Session session = SESSIONS.get(entityId);
        if (session != null) {
            session.requestTab(id);
        }
    }

    static AdvancementProgress progress(McPlayer player, Advancement advancement) {
        String id = AdvancementService.canonicalKey(advancement);
        if (id == null) {
            throw new IllegalArgumentException("Unknown advancement");
        }
        Session session = SESSIONS.get(player.getNetworkEntityId());
        if (session == null || session.player != player || !session.openAdvancements()) {
            throw new IllegalStateException("Advancement progress is unavailable for " + player.getName());
        }
        return new BukkitProgress(session, advancement, id);
    }

    static boolean isDone(UUID uuid, String id) {
        Session session = OWNERS.get(uuid);
        return session != null && session.isDone(id);
    }

    static boolean changeCriterion(UUID uuid, String id, String criterion, boolean grant) {
        Session session = OWNERS.get(uuid);
        return session != null && session.changeCriterion(id, criterion, grant);
    }

    static void tick() {
        if (READY.isEmpty()) {
            return;
        }
        List<Session> retries = null;
        for (int i = 0; i < READY_PER_TICK; ++i) {
            Session session = READY.poll();
            if (session == null) {
                break;
            }
            if (!session.tick()) {
                if (retries == null) {
                    retries = new ArrayList<>();
                }
                retries.add(session);
            }
        }
        if (retries != null) {
            READY.addAll(retries);
        }
    }

    static void updateSettings(int entityId, int bookType, boolean open, boolean filtering) {
        Session session = SESSIONS.get(entityId);
        if (session != null) {
            session.updateSettings(bookType, open, filtering);
        }
    }

    static void markSeen(int entityId, int displayId) {
        Session session = SESSIONS.get(entityId);
        if (session != null) {
            session.markSeen(displayId);
        }
    }

    /** /recipe give：向该玩家解锁配方显示；返回新增显示数（0=无新增；-1=发送失败；-2=会话未就绪）。 */
    public static int recipeGive(int entityId, List<String> ids) {
        Session session = SESSIONS.get(entityId);
        return session == null ? -2 : session.recipeGive(ids);
    }

    /** /recipe take：从该玩家配方书移除配方显示；返回移除显示数（0=无移除；-1=发送失败；-2=会话未就绪）。 */
    public static int recipeTake(int entityId, List<String> ids) {
        Session session = SESSIONS.get(entityId);
        return session == null ? -2 : session.recipeTake(ids);
    }

    static byte[] savedRecipeBook(int entityId) {
        Session session = SESSIONS.get(entityId);
        return session == null ? null : session.sealAndSnapshot();
    }

    static void leave(int entityId) {
        Session session = SESSIONS.remove(entityId);
        if (session == null) {
            return;
        }
        try {
            session.close();
        } finally {
            OWNERS.remove(session.uuid, session);
        }
    }

    static void shutdown() {
        for (Integer entityId : SESSIONS.keySet()) {
            leave(entityId);
        }
        READY.clear();
        synchronized (PlayerProgression.class) {
            worldProgression = null;
        }
    }

    private static synchronized WorldProgression world(Path directory) throws IOException {
        if (worldProgression == null || !directory.equals(worldProgression.directory())) {
            AdvancementService service = new AdvancementService(directory, PlayerProgression::awardRecipes);
            Map<Material, String> inventoryItems = new EnumMap<>(Material.class);
            for (String id : service.trackedInventoryItems()) {
                Material material = Material.matchMaterial(id);
                if (material != null) {
                    inventoryItems.put(material, id);
                }
            }
            worldProgression = new WorldProgression(directory, service, Map.copyOf(inventoryItems));
        }
        return worldProgression;
    }

    private static boolean awardRecipes(UUID uuid, List<String> ids) {
        Session session = OWNERS.get(uuid);
        return session != null && session.bookSent
                && session.book.discover(ids, bytes -> session.send(RecipeBook.ADD_PACKET_ID, bytes));
    }

    private record BukkitProgress(Session session, Advancement advancement, String id) implements AdvancementProgress {
        @Override
        public Advancement getAdvancement() {
            return advancement;
        }

        @Override
        public boolean isDone() {
            return session.isDone(id);
        }

        @Override
        public boolean awardCriteria(String criterion) {
            return session.changeCriterion(id, criterion, true);
        }

        @Override
        public boolean revokeCriteria(String criterion) {
            return session.changeCriterion(id, criterion, false);
        }

        @Override
        public Date getDateAwarded(String criterion) {
            Instant awarded = session.obtainedAt(id, criterion);
            return awarded == null ? null : Date.from(awarded);
        }

        @Override
        public Collection<String> getRemainingCriteria() {
            return session.criteria(id, false);
        }

        @Override
        public Collection<String> getAwardedCriteria() {
            return session.criteria(id, true);
        }
    }

    private static final class Session {
        final McPlayer player;
        final UUID uuid;
        final RecipeBook book = new RecipeBook();
        final PlayerInventoryImpl inventory;
        final WorldProgression world;
        // Keep inventory publication independent of socket sends and disk reads.
        final Object events = new Object();
        final EnumSet<Material> changedItems = EnumSet.noneOf(Material.class);
        AdvancementService.Player advancements;
        boolean ready;
        boolean queued;
        volatile boolean sealed;
        String requestedTab;
        boolean settingsSent;
        boolean bookSent;
        boolean initialCriteriaProcessed;

        Session(McPlayer player, UUID uuid, WorldProgression world) {
            this.player = player;
            this.uuid = uuid;
            this.inventory = (PlayerInventoryImpl) player.getInventory();
            this.world = world;
        }

        void markReady() {
            synchronized (events) {
                ready = true;
                enqueue();
            }
        }

        void inventoryChanged(Material material) {
            if (world == null || sealed || !world.inventoryItems().containsKey(material)) {
                return;
            }
            synchronized (events) {
                if (!sealed && changedItems.add(material)) {
                    enqueue();
                }
            }
        }

        void requestTab(String id) {
            synchronized (events) {
                if (!sealed && ready) {
                    requestedTab = id;
                    enqueue();
                }
            }
        }

        private void enqueue() {
            if (ready && !sealed && !queued) {
                queued = true;
                READY.add(this);
            }
        }

        synchronized boolean openAdvancements() {
            if (advancements == null && world != null) {
                try {
                    advancements = world.service().open(uuid);
                } catch (IOException | RuntimeException failure) {
                    System.err.println("[advancements] Could not load progress for " + uuid + ": " + failure);
                }
            }
            return advancements != null;
        }

        synchronized boolean isDone(String id) {
            return openAdvancements() && advancements.isDone(id);
        }

        synchronized boolean changeCriterion(String id, String criterion, boolean grant) {
            if (sealed || !openAdvancements()) {
                return false;
            }
            boolean changed = grant ? advancements.grant(id, criterion) : advancements.revoke(id, criterion);
            if (changed) {
                synchronized (events) {
                    enqueue();
                }
            }
            return changed;
        }

        synchronized Instant obtainedAt(String id, String criterion) {
            return advancements.obtainedAt(id, criterion);
        }

        synchronized List<String> criteria(String id, boolean awarded) {
            return advancements.criteria(id).stream()
                    .filter(criterion -> (advancements.obtainedAt(id, criterion) != null) == awarded)
                    .toList();
        }

        synchronized boolean tick() {
            if (sealed) {
                return true;
            }
            if (!settingsSent) {
                settingsSent = send(RecipeBook.SETTINGS_PACKET_ID, book.settingsPacket());
                if (!settingsSent) {
                    return false;
                }
            }
            if (!bookSent) {
                bookSent = send(RecipeBook.ADD_PACKET_ID, book.initialPacket());
                if (!bookSent) {
                    return false;
                }
            }
            if (openAdvancements()) {
                try {
                    if (!initialCriteriaProcessed) {
                        initialCriteriaProcessed = advancements.tick();
                    }
                    if (!flushProgress()) {
                        return false;
                    }
                    String tab;
                    synchronized (events) {
                        tab = requestedTab;
                        requestedTab = null;
                    }
                    applyInventoryChanges();
                    if (!flushProgress()) {
                        retryTab(tab);
                        return false;
                    }
                    if (tab != null) {
                        byte[] selection = advancements.selectTab(tab);
                        if (selection != null) {
                            if (!send(SELECT_ADVANCEMENT_TAB_PACKET, selection)) {
                                retryTab(tab);
                                return false;
                            }
                            advancements.acknowledgeTab(tab);
                        }
                    }
                    if (!initialCriteriaProcessed) {
                        return false;
                    }
                } catch (RuntimeException failure) {
                    System.err.println("[advancements] Could not update progress for " + uuid + ": " + failure);
                }
            }
            synchronized (events) {
                queued = false;
                if (world != null && advancements != null && (!changedItems.isEmpty() || requestedTab != null)) {
                    enqueue();
                }
            }
            return true;
        }

        private void applyInventoryChanges() {
            EnumSet<Material> items;
            synchronized (events) {
                if (changedItems.isEmpty()) {
                    return;
                }
                items = changedItems.clone();
                changedItems.clear();
            }
            for (Material material : items) {
                advancements.inventoryChanged(world.inventoryItems().get(material));
            }
        }

        private boolean flushProgress() {
            AdvancementService.PendingUpdate pending = advancements.flush();
            if (pending == null) {
                return true;
            }
            if (!send(ADVANCEMENTS_PACKET, pending.payload())) {
                return false;
            }
            advancements.acknowledge(pending);
            return true;
        }

        private void retryTab(String tab) {
            synchronized (events) {
                if (requestedTab == null) {
                    requestedTab = tab;
                }
            }
        }

        boolean send(int id, byte[] bytes) {
            return bytes != null && NativeBridge.sendPlayPacket(player.getNetworkEntityId(), id, bytes) == 1;
        }

        synchronized void updateSettings(int bookType, boolean open, boolean filtering) {
            if (!sealed && bookSent) {
                book.setSettings(bookType, open, filtering);
            }
        }

        synchronized void markSeen(int displayId) {
            if (!sealed && bookSent) {
                book.markSeen(displayId);
            }
        }

        synchronized int recipeGive(List<String> ids) {
            if (sealed || !bookSent) {
                return -2;
            }
            return book.learn(ids, bytes -> send(RecipeBook.ADD_PACKET_ID, bytes));
        }

        synchronized int recipeTake(List<String> ids) {
            if (sealed || !bookSent) {
                return -2;
            }
            return book.forget(ids, bytes -> send(RecipeBook.REMOVE_PACKET_ID, bytes));
        }

        private void seal() {
            if (!sealed) {
                inventory.setCommittedStackListener(null);
                sealed = true;
            }
        }

        synchronized byte[] sealAndSnapshot() {
            seal();
            return book.savePayload();
        }

        synchronized void close() {
            seal();
            // The current inventory criteria have no recipe reward. Finish committed
            // inventory changes even when the connection closes before the next tick.
            if (!changedItems.isEmpty() && openAdvancements()) {
                applyInventoryChanges();
            }
            if (advancements != null) {
                try {
                    advancements.save();
                } catch (IOException failure) {
                    System.err.println("[advancements] Could not save progress for " + uuid + ": " + failure);
                }
            }
        }
    }
}
