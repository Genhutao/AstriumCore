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

/** Per-player recipe discovery and vanilla 1.21.11 recipeBook state. */
public final class RecipeBook {
    public static final String PLAYERDATA_KEY = "recipeBook";
    public static final int ADD_PACKET_ID = 0x48;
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
     * Resolve and send newly discovered recipes before committing the award locally. A false
     * result leaves the book untouched so the advancement can retry. An already-known recipe
     * is an acknowledged no-op. The sender receives the 0x48 payload, with no ID or framing.
     */
    public synchronized boolean discover(final Collection<String> ids, final Predicate<byte[]> sendAdd) {
        Objects.requireNonNull(sendAdd, "sendAdd");
        final Set<String> discovered = new LinkedHashSet<>();
        final List<RecipeBookWire.Entry> entries = new ArrayList<>();
        for (final String id : ids) {
            final String key = canonicalId(id);
            if (key == null) {
                return false;
            }
            if (known.contains(key) || !discovered.add(key)) {
                continue;
            }
            final RecipeBookWire.Display display = RecipeBookWire.resolve(key);
            if (display == null) {
                return false;
            }
            entries.add(new RecipeBookWire.Entry(display, true));
        }
        if (entries.isEmpty()) {
            return true;
        }
        if (!sendAdd.test(RecipeBookWire.add(entries, false))) {
            return false;
        }
        known.addAll(discovered);
        highlight.addAll(discovered);
        dirty = true;
        return true;
    }

    /** 0x4a payload, sent before the initial or reconnect 0x48 replacement. */
    public synchronized byte[] settingsPacket() {
        return settings.clone();
    }

    /** 0x48 replacement payload, including an empty replacement for a fresh book. */
    public synchronized byte[] initialPacket() {
        final List<RecipeBookWire.Entry> entries = new ArrayList<>();
        for (final String id : known) {
            final RecipeBookWire.Display display = RecipeBookWire.resolve(id);
            if (display != null) {
                entries.add(new RecipeBookWire.Entry(display, highlight.contains(id)));
            }
        }
        return RecipeBookWire.add(entries, true);
    }

    /** Remove highlighting for the supported display if its seen notification belongs to this book. */
    public synchronized boolean markSeen(final int displayId) {
        final boolean changed = displayId == RecipeBookWire.CRAFTING_TABLE_DISPLAY_ID
                && highlight.remove(RecipeBookWire.CRAFTING_TABLE);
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
