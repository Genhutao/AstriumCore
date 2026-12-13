package com.mcchajian.rt.recipe;

import com.mcchajian.rt.inventory.ItemRegistryIds;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;

/** Protocol 774 recipe-book display subset for the first-tick advancement reward. */
final class RecipeBookWire {
    static final String CRAFTING_TABLE = "minecraft:crafting_table";

    // Vanilla RecipeManager assigns display IDs across its sorted recipes' enabled displays.
    // The native recipe ABI does not export that index, group, category, or notification.
    // This entry's metadata is from the vanilla recipe JSON and identical Paper/Bukkit R7 captures.
    static final int CRAFTING_TABLE_DISPLAY_ID = 284;
    private static final int NO_GROUP = 0; // optional VarInt encoded as zero, otherwise value + 1
    private static final int CRAFTING_MISC = 3;
    private static final int SHAPED_CRAFTING = 1;
    private static final int SLOT_ITEM = 2;
    private static final int SLOT_ITEM_STACK = 3;
    private static final int SLOT_TAG = 4;
    private static final int HIGHLIGHT = 2;

    private RecipeBookWire() {}

    record Display(int width, int height, List<String> tags, byte[] resultStack, int stationItemId) {}
    record Entry(Display display, boolean highlight) {}

    /** Only attach the vanilla display metadata when the registered recipe matches its shape and result. */
    static Display resolve(final String id) {
        if (!CRAFTING_TABLE.equals(id)) {
            return null;
        }
        final Recipe registered = RecipeRegistry.getRecipeById(id);
        if (!(registered instanceof ShapedRecipe shaped)) {
            return null;
        }
        final ItemStack result = shaped.getResult();
        final String[] rows = shaped.getShape();
        if (result.getType() != Material.CRAFTING_TABLE || result.getAmount() != 1 || result.hasItemMeta()
                || rows.length != 2 || rows[0].length() != 2 || rows[1].length() != 2) {
            return null;
        }
        final Map<Character, RecipeChoice> choices = shaped.getChoiceMap();
        final List<String> tags = new ArrayList<>(4);
        for (final String row : rows) {
            for (int i = 0; i < row.length(); i++) {
                final char symbol = row.charAt(i);
                if (symbol == ' ' || !(choices.get(symbol) instanceof RecipeChoice.TagChoice choice)
                        || !"#minecraft:planks".equals(choice.getTag())) {
                    return null;
                }
                tags.add(choice.getTag().substring(1));
            }
        }
        final int itemId = ItemRegistryIds.idOf(result.getType());
        return itemId > 0 ? new Display(rows[0].length(), rows.length, List.copyOf(tags),
                result.serializeToWireBytes(itemId), itemId) : null;
    }

    /** Payload of ClientboundRecipeBookAddPacket, with neither packet ID nor framing. */
    static byte[] add(final List<Entry> entries, final boolean replace) {
        final ByteArrayOutputStream payload = new ByteArrayOutputStream();
        writeVarInt(payload, entries.size());
        for (final Entry entry : entries) {
            final Display display = entry.display();
            writeVarInt(payload, CRAFTING_TABLE_DISPLAY_ID);
            writeVarInt(payload, SHAPED_CRAFTING);
            writeVarInt(payload, display.width());
            writeVarInt(payload, display.height());
            writeVarInt(payload, display.tags().size());
            for (final String tag : display.tags()) {
                writeVarInt(payload, SLOT_TAG);
                writeIdentifier(payload, tag);
            }
            writeVarInt(payload, SLOT_ITEM_STACK);
            payload.writeBytes(display.resultStack());
            writeVarInt(payload, SLOT_ITEM);
            writeVarInt(payload, display.stationItemId());
            writeVarInt(payload, NO_GROUP);
            writeVarInt(payload, CRAFTING_MISC);
            payload.write(1); // crafting requirements present
            writeVarInt(payload, display.tags().size());
            for (final String tag : display.tags()) {
                writeVarInt(payload, 0); // HolderSet named tag marker
                writeIdentifier(payload, tag);
            }
            // Vanilla crafting_table has show_notification=false. Reconnect also suppresses notifications.
            payload.write(entry.highlight() ? HIGHLIGHT : 0);
        }
        payload.write(replace ? 1 : 0);
        return payload.toByteArray();
    }

    private static void writeIdentifier(final ByteArrayOutputStream payload, final String id) {
        final byte[] bytes = id.getBytes(StandardCharsets.UTF_8);
        writeVarInt(payload, bytes.length);
        payload.writeBytes(bytes);
    }

    private static void writeVarInt(final ByteArrayOutputStream payload, int value) {
        while ((value & ~0x7f) != 0) {
            payload.write((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        payload.write(value);
    }
}
