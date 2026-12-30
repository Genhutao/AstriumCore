package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.bukkit.PlayerAbilities.State;
import com.mcchajian.rt.inventory.Nbt;
import org.bukkit.GameMode;

import java.util.Arrays;
import java.util.HexFormat;

/** Named abilities data only. The Paper sample contains no player identity. */
public final class SavedAbilitiesSelfTest {
    private static final State NORMAL = new State(GameMode.SURVIVAL, false, false, .1f, .2f);
    private static final State CUSTOM = new State(GameMode.CREATIVE, true, true, -.25f, .5f);

    private static byte[] packed(Nbt.CompoundTag value) {
        return Nbt.toNamedBytes(value, "abilities");
    }

    private static SavedPlayerAbilities load(byte[] bytes) {
        return SavedPlayerAbilities.read(bytes, NORMAL);
    }

    public static void main(String[] args) {
        byte[] sample = HexFormat.of().parseHex(
                "0a00096162696c697469657305000977616c6b53706565643dcccccd050008666c7953706565643d4ccccd" +
                "01000a696e7374616275696c6400010006666c79696e67000100066d6179666c790001000c696e76756c6e" +
                "657261626c65000100086d61794275696c640100");
        var source = load(sample);
        assert source != null && source.initial().equals(NORMAL);
        assert source.write(NORMAL) == null;
        for (int size = 1; size < sample.length; size++) assert load(Arrays.copyOf(sample, size)) == null;
        assert load(null) == null;
        assert load(new byte[2 * 1024 * 1024 + 1]) == null;
        byte[] wrongName = sample.clone();
        wrongName[3] = 'b';
        assert load(wrongName) == null;
        assert load(Arrays.copyOf(sample, sample.length + 1)) == null;
        var unknown = new Nbt.CompoundTag().putString("opaque", "ok")
                .put("nested", new Nbt.CompoundTag().putInt("custom", -53));
        var root = (Nbt.CompoundTag) Nbt.fromNamedBytes(sample);
        root.put("other:attributes", unknown);
        byte[] withExtras = packed(root);
        var edited = load(withExtras);
        withExtras[5] = 0;
        var custom = edited.write(CUSTOM);
        assert custom != null;
        assert Arrays.equals(packed(root), edited.write(NORMAL));
        var roundTrip = (Nbt.CompoundTag) Nbt.fromNamedBytes(custom);
        assert Arrays.equals(Nbt.toBytes(unknown), Nbt.toBytes(roundTrip.get("other:attributes")));
        assert Arrays.equals(custom, edited.write(CUSTOM));
        assert SavedPlayerAbilities.read(custom, NORMAL.forMode(GameMode.CREATIVE)).initial().equals(CUSTOM);
        assert SavedPlayerAbilities.read(custom, NORMAL.forMode(GameMode.ADVENTURE)).initial()
                .equals(new State(GameMode.ADVENTURE, false, false, -.25f, .5f));
        assert load(custom).initial().equals(new State(GameMode.SURVIVAL, false, false, -.25f, .5f));
        assert SavedPlayerAbilities.read(sample, NORMAL.forMode(GameMode.SPECTATOR)).initial().flying();
        for (float invalid : new float[]{ Float.NaN, Float.POSITIVE_INFINITY, -.51f, 1f }) {
            root.put("walkSpeed", new Nbt.FloatTag(invalid));
            assert load(packed(root)) == null;
        }
        root.putInt("walkSpeed", 1);
        assert load(packed(root)) == null;
        assert load(packed(new Nbt.CompoundTag().putByte("mayfly", (byte) 2))) == null;
        var absent = load(new byte[0]);
        assert absent.write(NORMAL) == null;
        assert absent.write(CUSTOM).length > 0;
        assert absent.write(NORMAL).length == 0;
        byte[] empty = packed(new Nbt.CompoundTag());
        var present = load(empty);
        assert present.write(NORMAL) == null;
        assert present.write(CUSTOM).length > 0;
        assert Arrays.equals(present.write(NORMAL), empty);
        System.out.println("PASS Paper abilities sample, bounded decoding, saved privileges, unknown tags and reversions");
    }
}
