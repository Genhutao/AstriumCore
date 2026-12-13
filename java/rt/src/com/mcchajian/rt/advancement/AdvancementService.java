package com.mcchajian.rt.advancement;

import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiPredicate;

/** Protocol 774 advancement service for one world's advancements directory. Invoke on the server thread. */
public final class AdvancementService {
    private final Path directory;
    private final AdvancementDefinitions definitions;
    private final BiPredicate<UUID, List<String>> awardRecipes;
    private final Clock clock;

    /** The recipe callback returns true once the reward is committed, including recipes already known. */
    public AdvancementService(Path advancementsDirectory, BiPredicate<UUID, List<String>> awardRecipes) throws IOException {
        this(advancementsDirectory, awardRecipes, Clock.systemUTC());
    }

    AdvancementService(Path advancementsDirectory, BiPredicate<UUID, List<String>> awardRecipes, Clock clock) throws IOException {
        this.directory = Objects.requireNonNull(advancementsDirectory).toAbsolutePath().normalize();
        this.awardRecipes = Objects.requireNonNull(awardRecipes);
        this.clock = Objects.requireNonNull(clock);
        this.definitions = SharedDefinitions.VALUE;
        if (definitions == null) {
            throw new IOException("Cannot load the embedded advancement definitions", SharedDefinitions.FAILURE);
        }
    }

    /** Resolve a loaded advancement, or return null for an unknown key. */
    public static Advancement getAdvancement(NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        return bukkitAdvancement(key.asString());
    }

    /** Iterate the loaded definitions independently of player progress. */
    public static Iterator<Advancement> advancementIterator() {
        return BukkitDefinitions.VALUES.values().iterator();
    }

    /** Return the namespaced ID of a canonical runtime handle, or null for a foreign handle. */
    public static String canonicalKey(Advancement advancement) {
        if (advancement instanceof BukkitAdvancement handle && bukkitAdvancement(handle.id()) == handle) {
            return handle.id();
        }
        return null;
    }

    static Advancement bukkitAdvancement(String id) {
        return BukkitDefinitions.VALUES.get(id);
    }

    private static final class SharedDefinitions {
        private static final AdvancementDefinitions VALUE;
        private static final IOException FAILURE;

        static {
            AdvancementDefinitions loaded = null;
            IOException failure = null;
            try {
                loaded = AdvancementDefinitions.load();
            } catch (IOException ex) {
                failure = ex;
            }
            VALUE = loaded;
            FAILURE = failure;
        }
    }

    private static final class BukkitDefinitions {
        private static final Map<String, Advancement> VALUES = create();

        private static Map<String, Advancement> create() {
            AdvancementDefinitions definitions = SharedDefinitions.VALUE;
            if (definitions == null) {
                throw new IllegalStateException("Cannot load the embedded advancement definitions", SharedDefinitions.FAILURE);
            }
            Map<String, Advancement> wrappers = new LinkedHashMap<>();
            for (var definition : definitions.all()) {
                wrappers.put(definition.id(), new BukkitAdvancement(definitions, definition));
            }
            return java.util.Collections.unmodifiableMap(wrappers);
        }
    }

    /** Canonical namespaced IDs which may trigger progress when a player inventory slot changes. */
    public Set<String> trackedInventoryItems() {
        return definitions.trackedInventoryItems();
    }

    public boolean tracksInventoryItem(String itemId) {
        return itemId != null && trackedInventoryItems().contains(itemId);
    }

    /** Open once per accepted player session. The caller owns saving it before reopening the same UUID. */
    public Player open(UUID uuid) throws IOException {
        return new Player(Objects.requireNonNull(uuid));
    }

    public final class Player {
        private final UUID uuid;
        private final AdvancementStore store;
        private final Map<String, Map<String, Instant>> progress = new HashMap<>();
        private final Set<String> unsaved = new LinkedHashSet<>();
        private Map<String, Map<String, Instant>> sent = Map.of();
        private PendingUpdate pending;
        private String selectedTab;
        private boolean firstPacket = true;
        private boolean networkDirty = true;
        private boolean awarding;

        private Player(UUID uuid) throws IOException {
            this.uuid = uuid;
            this.store = new AdvancementStore(directory.resolve(uuid + ".json"));
            for (var definition : definitions.all()) {
                progress.put(definition.id(), store.read(definition));
            }
        }

        /** Trigger on an accepted PLAY tick. False means a recipe reward needs retry on the next tick. */
        public boolean tick() {
            return trigger(AdvancementDefinitions.Trigger.TICK, null);
        }

        /** Trigger after an independent recipe discovery commits. False means the trigger needs retry. */
        public boolean recipeUnlocked(String recipeId) {
            return trigger(AdvancementDefinitions.Trigger.RECIPE_UNLOCKED, Objects.requireNonNull(recipeId));
        }

        /** Trigger for the nonempty stack in a committed player inventory slot change. */
        public boolean inventoryChanged(String itemId) {
            boolean granted = false;
            for (var target : definitions.inventoryTargets(itemId)) {
                String id = target.definition().id();
                if (!isDone(id) && grant(id, target.criterion())) {
                    granted = true;
                }
            }
            return granted;
        }

        private boolean trigger(AdvancementDefinitions.Trigger trigger, String recipe) {
            boolean processed = true;
            for (var definition : definitions.all()) {
                for (var entry : definition.criteria().entrySet()) {
                    if (isDone(definition.id())) {
                        break;
                    }
                    var criterion = entry.getValue();
                    if (criterion.trigger() == trigger && Objects.equals(criterion.recipe(), recipe)
                            && obtainedAt(definition.id(), entry.getKey()) == null
                            && !grant(definition.id(), entry.getKey())) {
                        processed = false;
                    }
                }
            }
            return processed;
        }

        public Set<String> criteria(String id) {
            var definition = id == null ? null : definitions.get(id);
            return definition == null ? Set.of() : definition.criteria().keySet();
        }

        public Instant obtainedAt(String id, String criterion) {
            var obtained = progress.get(id);
            return obtained == null ? null : obtained.get(criterion);
        }

        public boolean isDone(String id) {
            var definition = id == null ? null : definitions.get(id);
            return definition != null && definition.isDone(progress.get(id)::containsKey);
        }

        /** Explicit criterion grant, as used by administrative and Bukkit progress APIs. */
        public boolean grant(String id, String criterion) {
            if (awarding || criterion == null || !criteria(id).contains(criterion)) {
                return false;
            }
            var obtained = progress.get(id);
            if (obtained.containsKey(criterion)) {
                return false;
            }
            var definition = definitions.get(id);
            var rewards = definition.recipeRewards();
            Instant timestamp = clock.instant();
            if (!rewards.isEmpty() && !definition.isDone(obtained::containsKey)
                    && definition.isDone(name -> name.equals(criterion) || obtained.containsKey(name))) {
                // Recipe discovery can itself invoke a recipe-unlocked listener. Live completion removes
                // this advancement's listeners before granting its reward, so suppress reentrant grants.
                awarding = true;
                try {
                    if (!awardRecipes.test(uuid, rewards)) {
                        return false;
                    }
                } finally {
                    awarding = false;
                }
            }
            obtained.put(criterion, timestamp);
            markChanged(id);
            return true;
        }

        public boolean revoke(String id, String criterion) {
            var obtained = progress.get(id);
            if (awarding || obtained == null || obtained.remove(criterion) == null) {
                return false;
            }
            markChanged(id);
            return true;
        }

        private void markChanged(String id) {
            unsaved.add(id);
            networkDirty = true;
        }

        /** Payload for a changed, visible root selection. Null requests clear an existing selection. */
        public byte[] selectTab(String requestedId) {
            return canSelect(requestedId) ? AdvancementPacket.selectTab(requestedId) : null;
        }

        /** Record a selection after the corresponding select-tab payload has been sent successfully. */
        public void acknowledgeTab(String requestedId) {
            if (!canSelect(requestedId)) {
                throw new IllegalArgumentException("Tab is not an eligible selection");
            }
            selectedTab = requestedId;
        }

        private boolean canSelect(String requestedId) {
            if (Objects.equals(requestedId, selectedTab)) {
                return false;
            }
            if (requestedId == null) {
                return true;
            }
            var definition = definitions.get(requestedId);
            return definition != null && definition.parent() == null && definition.display() != null
                    && sent.containsKey(requestedId);
        }

        /** Clear the acknowledged client view. The next visible update is a reset. */
        public void resetClient() {
            sent = Map.of();
            pending = null;
            selectedTab = null;
            firstPacket = true;
            networkDirty = true;
        }

        /** Compute a packet snapshot. The caller sends it before attempting to acknowledge it. */
        public PendingUpdate flush() {
            if (!networkDirty) {
                return pending;
            }
            Map<String, Map<String, Instant>> visible = new TreeMap<>();
            for (String id : definitions.visible(definition -> isDone(definition.id()))) {
                visible.put(id, Map.copyOf(progress.get(id)));
            }
            Set<String> removed = new TreeSet<>(sent.keySet());
            removed.removeAll(visible.keySet());
            Set<String> added = new LinkedHashSet<>();
            Map<String, Map<String, Instant>> changed = new LinkedHashMap<>();
            visible.forEach((id, criteria) -> {
                if (!sent.containsKey(id)) {
                    added.add(id);
                }
                if (!criteria.equals(sent.get(id))) {
                    changed.put(id, criteria);
                }
            });
            pending = null;
            if (!added.isEmpty() || !removed.isEmpty() || !changed.isEmpty()) {
                byte[] payload = AdvancementPacket.encode(firstPacket, added, removed, changed, definitions);
                pending = new PendingUpdate(payload, visible);
            }
            networkDirty = false;
            return pending;
        }

        /** Commit the exact snapshot returned by the most recent flush, after a successful send. */
        public void acknowledge(PendingUpdate update) {
            if (update == null || update != pending) {
                throw new IllegalArgumentException("Update is not the current advancement snapshot");
            }
            sent = update.visible;
            if (selectedTab != null && !sent.containsKey(selectedTab)) {
                selectedTab = null;
            }
            pending = null;
            firstPacket = false;
        }

        public void save() throws IOException {
            store.save(unsaved, definitions, progress);
            unsaved.clear();
        }
    }

    public static final class PendingUpdate {
        private final byte[] payload;
        private final Map<String, Map<String, Instant>> visible;

        private PendingUpdate(byte[] payload, Map<String, Map<String, Instant>> visible) {
            this.payload = payload;
            this.visible = visible;
        }

        /** Packet payload, excluding packet ID 0x80. */
        public byte[] payload() {
            return payload.clone();
        }
    }
}
