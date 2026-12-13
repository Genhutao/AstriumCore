package org.bukkit.block.data.type;

public interface NoteBlock extends org.bukkit.block.data.Powerable {
    org.bukkit.Instrument getInstrument();
    void setInstrument(org.bukkit.Instrument p0);
    org.bukkit.Note getNote();
    void setNote(org.bukkit.Note p0);
}
