// ============================================================================
//  org.bukkit.Note —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 嵌套 Tone 枚举与 paper-api 完全一致（14 + 6 个方法，另有 (int) 与
//  (int,Tone,boolean) 构造器）；实现逐方法对照 paper-api 字节码。
//  音高表 / 音名 id 表 = Bukkit 冻结常量（与音符盒协议一致），无运行期数据依赖。
// ============================================================================
package org.bukkit;

import java.util.HashMap;
import java.util.Map;

import com.google.common.base.Preconditions;

/**
 * 音符——<b>真实实现</b>（生成壳 20 个方法全部 UOE）。
 *
 * <p>id 编码（0..24）= octave*12 + toneId，与原版音符盒一致：
 * {@link #getId()} → 0..24；{@link #getOctave()} = id/12；
 * {@link #getPitch()} = 2^((id-12)/12)（Bukkit 冻结公式）。
 */
public class Note {

    /** 25 个半音的音高（2^((i-12)/12)），类加载期生成一次。 */
    private static final float[] pitchArray = new float[25];

    static {
        for (int i = 0; i <= 24; i++) {
            pitchArray[i] = (float) Math.pow(2.0d, (float) (i - 12) / 12.0f);
        }
    }

    private final byte note;

    public Note(final int note) {
        Preconditions.checkArgument(note >= 0 && note <= 24,
                "The note value has to be between 0 and 24.");
        this.note = (byte) note;
    }

    public Note(final int octave, Tone tone, boolean sharped) {
        if (sharped && !tone.isSharpable()) {
            tone = Tone.values()[tone.ordinal() + 1];
            sharped = false;
        }
        if (octave < 0 || octave > 2 || (octave == 2 && (tone != Tone.F || !sharped))) {
            throw new IllegalArgumentException("Tone and octave have to be between F#0 and F#2");
        }
        this.note = (byte) (octave * 12 + tone.getId(sharped));
    }

    public static Note flat(final int octave, final Tone tone) {
        Preconditions.checkArgument(octave != 2, "Octave cannot be 2 for flats");
        Tone resolved = (tone == Tone.G) ? Tone.F : Tone.values()[tone.ordinal() - 1];
        return new Note(octave, resolved, resolved.isSharpable());
    }

    public static Note sharp(final int octave, final Tone tone) {
        return new Note(octave, tone, true);
    }

    public static Note natural(final int octave, final Tone tone) {
        Preconditions.checkArgument(octave != 2, "Octave cannot be 2 for naturals");
        return new Note(octave, tone, false);
    }

    public Note sharped() {
        Preconditions.checkArgument(note < 24,
                "This note cannot be sharped because it is the highest known note!");
        return new Note(note + 1);
    }

    public Note flattened() {
        Preconditions.checkArgument(note > 0,
                "This note cannot be flattened because it is the lowest known note!");
        return new Note(note - 1);
    }

    public byte getId() {
        return note;
    }

    public int getOctave() {
        return note / 12;
    }

    private byte getToneByte() {
        return (byte) (note % 12);
    }

    public Tone getTone() {
        return Tone.getById(getToneByte());
    }

    public boolean isSharped() {
        final byte toneByte = getToneByte();
        return Tone.getById(toneByte).isSharped(toneByte);
    }

    public float getPitch() {
        return pitchArray[note];
    }

    @Override
    public int hashCode() {
        int hash = 31;
        hash = 31 * hash + note;
        return hash;
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || getClass() != obj.getClass()) {
            return false;
        }
        return note == ((Note) obj).note;
    }

    @Override
    public String toString() {
        return "Note{" + getTone() + (isSharped() ? "#" : "") + "}";
    }

    /** 音名（id 为半音序号 mod 12 的冻结表）。 */
    public enum Tone {
        G(1, true),
        A(3, true),
        B(5, false),
        C(6, true),
        D(8, true),
        E(10, false),
        F(11, true);

        private final boolean sharpable;
        private final byte id;

        private static final Map<Byte, Tone> BY_DATA = new HashMap<>();

        public static final byte TONES_COUNT = 12;

        static {
            for (final Tone tone : values()) {
                int data = tone.id % 12;
                BY_DATA.put((byte) data, tone);
                if (tone.isSharpable()) {
                    data = (data + 1) % 12;
                    BY_DATA.put((byte) data, tone);
                }
            }
        }

        Tone(final int id, final boolean sharpable) {
            this.id = (byte) (id % 12);
            this.sharpable = sharpable;
        }

        public byte getId() {
            return getId(false);
        }

        public byte getId(final boolean sharped) {
            final int result = (sharped && sharpable) ? id + 1 : id;
            return (byte) (result % 12);
        }

        public boolean isSharpable() {
            return sharpable;
        }

        public boolean isSharped(final byte id) {
            if (id == getId(false)) {
                return false;
            } else if (id == getId(true)) {
                return true;
            } else {
                throw new IllegalArgumentException("The id isn't matching to the tone.");
            }
        }

        public static Tone getById(final byte id) {
            return BY_DATA.get(id);
        }
    }
}
