package com.mcchajian.rt.recipe;

import com.mcchajian.rt.inventory.Nbt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.bukkit.NamespacedKey;

/**
 * Per-player recipe discovery and vanilla 1.21.11 recipeBook state, backed by the real
 * Paper-captured display set ({@link RecipeBookDisplays}).
 *
 * <p>{@code known} holds vanilla recipe ids; {@code highlight} holds ids whose display was
 * added with the highlight flag (cleared when the client acknowledges via
 * {@code markSeen}). Persisted in playerdata {@code recipeBook} compound ({@code recipes},
 * {@code toBeDisplayed}, 8 settings bytes, preserved unknown fields).
 */
public final class RecipeBook {
    public static final String PLAYERDATA_KEY = "recipeBook";
    public static final int ADD_PACKET_ID = 0x48;
    public static final int REMOVE_PACKET_ID = 0x49;
    public static final int SETTINGS_PACKET_ID = 0x4a;

    private static final String KNOWN_KEY = "recipes";
    private static final String HIGHLIGHT_KEY = "toBeDisplayed";
    // Wire order: crafting, furnace, blast furnace, smoker; each is open then filtering.
    private static final String[] SETTING_KEYS = {
        "isGuiOpen", "isFilteringCraftable",
        "isFurnaceGuiOpen", "isFurnaceFilteringCraftable",
        "isBlastingFurnaceGuiOpen", "isBlastingFurnaceFilteringCraftable",
        "isSmokerGuiOpen", "isSmokerFilteringCraftable"
    };

    private final Set<String> known = new LinkedHashSet<>();
    private final Set<String> highlight = new LinkedHashSet<>();
    private final byte[] settings = new byte[SETTING_KEYS.length];
    private final Nbt.CompoundTag preservedFields = new Nbt.CompoundTag();
    private boolean dirty;

    /**
     * Advancement reward path: resolve and send newly discovered recipes before committing.
     * Entries use highlight-only flags (no toast notification), matching the prior
     * first-tick advancement reward behaviour. A false result leaves the book untouched so
     * the advancement can retry; an already-known or display-less recipe is a no-op.
     */
    public synchronized boolean discover(final Collection<String> ids, final Predicate<byte[]> sendAdd) {
        Objects.requireNonNull(sendAdd, "sendAdd");
        final Set<String> added = new LinkedHashSet<>();
        final List<byte[]> raws = new ArrayList<>();
        for (final String id : ids) {
            final String key = canonicalId(id);
            if (key == null) {
                return false;
            }
            if (known.contains(key) || added.contains(key)) {
                continue;
            }
            final RecipeBookDisplays.Entry entry = RecipeBookDisplays.entry(key);
            if (entry == null) {
                return false; // unknown recipe id: preserve retry/fail semantics
            }
            final byte[] raw = RecipeBookDisplays.rawEntry(key,
                    RecipeBookDisplays.FLAG_HIGHLIGHT);
            if (raw == null) {
                continue; // custom/special recipe: no display to unlock
            }
            added.add(key);
            raws.add(raw);
        }
        if (raws.isEmpty()) {
            return true;
        }
        if (!sendAdd.test(RecipeBookWire.addRaw(raws, false))) {
            return false;
        }
        known.addAll(added);
        highlight.addAll(added);
        dirty = true;
        return true;
    }

    /**
     * {@code /recipe give}: unlock the given recipes' displays. Returns the number of
     * display entries added (0 = nothing new; -1 = send failed, book unchanged). Entries
     * replay Paper's captured flags (notification + highlight).
     */
    public synchronized int learn(final Collection<String> ids, final Predicate<byte[]> sendAdd) {
        Objects.requireNonNull(sendAdd, "sendAdd");
        final List<String> added = new ArrayList<>();
        final List<byte[]> raws = new ArrayList<>();
        for (final String id : ids) {
            final String key = canonicalId(id);
            if (key == null || known.contains(key) || added.contains(key)) {
                continue;
            }
            if (!RecipeBookDisplays.isKnownRecipe(key)) {
                continue;
            }
            final byte[] raw = RecipeBookDisplays.rawEntry(key, -1);
            if (raw == null) {
                continue; // special recipe: no display
            }
            added.add(key);
            raws.add(raw);
        }
        if (raws.isEmpty()) {
            return 0;
        }
        if (!sendAdd.test(RecipeBookWire.addRaw(raws, false))) {
            return -1;
        }
        known.addAll(added);
        highlight.addAll(added);
        dirty = true;
        return raws.size();
    }

    /**
     * {@code /recipe take}: forget the given recipes' displays. Returns the number of
     * display entries removed (0 = nothing forgotten; -1 = send failed, book unchanged).
     */
    public synchronized int forget(final Collection<String> ids, final Predicate<byte[]> sendRemove) {
        Objects.requireNonNull(sendRemove, "sendRemove");
        final List<String> removed = new ArrayList<>();
        final List<Integer> displayIds = new ArrayList<>();
        for (final String id : ids) {
            final String key = canonicalId(id);
            if (key == null || !known.contains(key) || removed.contains(key)) {
                continue;
            }
            removed.add(key);
            final RecipeBookDisplays.Entry entry = RecipeBookDisplays.entry(key);
            if (entry != null && entry.raw != null) {
                displayIds.add(Integer.valueOf(entry.displayId));
            }
        }
        if (removed.isEmpty()) {
            return 0;
        }
        if (!displayIds.isEmpty() && !sendRemove.test(RecipeBookWire.remove(displayIds))) {
            return -1;
        }
        for (final String key : removed) {
            known.remove(key);
            highlight.remove(key);
        }
        dirty = true;
        return displayIds.size();
    }

    /** 0x4a payload, sent before the initial or reconnect 0x48 replacement. */
    public synchronized byte[] settingsPacket() {
        return settings.clone();
    }

    /**
     * 0x48 replacement payload listing the current book (oldest first). Highlighted entries
     * carry flags=highlight (2); others flags=0 (notifications suppressed on join/reconnect).
     */
    public synchronized byte[] initialPacket() {
        final List<byte[]> raws = new ArrayList<>();
        for (final String id : known) {
            final int flags = highlight.contains(id) ? RecipeBookDisplays.FLAG_HIGHLIGHT : 0;
            final byte[] raw = RecipeBookDisplays.rawEntry(id, flags);
            if (raw != null) {
                raws.add(raw);
            }
        }
        return RecipeBookWire.addRaw(raws, true);
    }

    /** Remove highlighting for a display when the client acknowledges it (seen packet). */
    public synchronized boolean markSeen(final int displayId) {
        final String id = RecipeBookDisplays.recipeForDisplay(displayId);
        if (id == null) {
            return false;
        }
        final boolean changed = highlight.remove(id);
        dirty |= changed;
        return changed;
    }

    /** Accept UI updates in RecipeBookType wire order. Invalid type IDs leave state alone. */
    public synchronized boolean setSettings(final int bookType, final boolean open, final boolean filtering) {
        if (bookType < 0 || bookType >= settings.length / 2) {
            return false;
        }
        final int index = bookType * 2;
        final byte openFlag = (byte) (open ? 1 : 0);
        final byte filteringFlag = (byte) (filtering ? 1 : 0);
        dirty |= settings[index] != openFlag || settings[index + 1] != filteringFlag;
        settings[index] = openFlag;
        settings[index + 1] = filteringFlag;
        return true;
    }

    /** Load the playerdata root's recipeBook child. A missing child is an empty book. */
    public synchronized void load(final Nbt.CompoundTag compound) {
        known.clear();
        highlight.clear();
        preservedFields.entries().clear();
        if (compound != null) {
            preservedFields.entries().putAll(compound.entries());
        }
        for (int i = 0; i < settings.length; i++) {
            final Nbt.Tag value = preservedFields.entries().remove(SETTING_KEYS[i]);
            if (value != null && !(value instanceof Nbt.ByteTag)) {
                throw new IllegalArgumentException("Invalid recipeBook setting: " + SETTING_KEYS[i]);
            }
            settings[i] = (byte) ((value instanceof Nbt.ByteTag flag && flag.value() != 0) ? 1 : 0);
        }
        readRecipes(preservedFields.entries().remove(KNOWN_KEY), known);
        readRecipes(preservedFields.entries().remove(HIGHLIGHT_KEY), highlight);
        highlight.retainAll(known);
        dirty = false;
    }

    /** Save the recipeBook child, including registry-recognized recipes outside the display subset. */
    public synchronized Nbt.CompoundTag save() {
        final Nbt.CompoundTag compound = new Nbt.CompoundTag();
        compound.entries().putAll(preservedFields.entries());
        for (int i = 0; i < settings.length; i++) {
            if (settings[i] != 0) {
                compound.putByte(SETTING_KEYS[i], settings[i]);
            }
        }
        return compound.put(KNOWN_KEY, recipeList(known)).put(HIGHLIGHT_KEY, recipeList(highlight));
    }

    /** Load native playerdata's extracted compound payload. Null or empty means no book was saved. */
    public void loadPayload(final byte[] payload) {
        if (payload == null || payload.length == 0) {
            load(null);
            return;
        }
        final byte[] root = new byte[payload.length + 1];
        root[0] = Nbt.TAG_COMPOUND;
        System.arraycopy(payload, 0, root, 1, payload.length);
        load((Nbt.CompoundTag) Nbt.fromBytes(root));
    }

    /** Return just the compound payload for the native playerdata recipeBook child. */
    public synchronized byte[] savePayload() {
        if (!dirty) {
            return null;
        }
        final byte[] root = Nbt.toBytes(save());
        return Arrays.copyOfRange(root, 1, root.length);
    }

    /** 当前已知配方 id 快照（诊断/自测用）。 */
    public synchronized java.util.Set<String> knownIds() {
        return new LinkedHashSet<String>(known);
    }

    /** 当前高亮配方 id 快照（诊断/自测用）。 */
    public synchronized java.util.Set<String> highlightIds() {
        return new LinkedHashSet<String>(highlight);
    }

    private static String canonicalId(final String id) {
        try {
            return NamespacedKey.fromString(id).toString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static void readRecipes(final Nbt.Tag tag, final Set<String> recipes) {
        if (tag == null) {
            return;
        }
        if (!(tag instanceof Nbt.ListTag list)
                || (!list.values().isEmpty() && list.elementId() != Nbt.TAG_STRING)) {
            throw new IllegalArgumentException("Invalid recipeBook recipe list");
        }
        for (final Nbt.Tag element : list.values()) {
            final String key = canonicalId(((Nbt.StringTag) element).value());
            if (key == null) {
                throw new IllegalArgumentException("Invalid recipe ID in recipeBook");
            }
            recipes.add(key);
        }
    }

    private static Nbt.ListTag recipeList(final Set<String> recipes) {
        final List<Nbt.Tag> values = new ArrayList<>(recipes.size());
        for (final String recipe : recipes) {
            values.add(new Nbt.StringTag(recipe));
        }
        return new Nbt.ListTag(values.isEmpty() ? Nbt.TAG_END : Nbt.TAG_STRING, values);
    }
}
