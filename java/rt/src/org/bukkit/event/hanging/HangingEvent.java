package org.bukkit.event.hanging;

import org.bukkit.entity.Hanging;
import org.bukkit.event.Event;

public abstract class HangingEvent extends Event {
    protected Hanging hanging;

    protected HangingEvent(Hanging hanging) { this.hanging = hanging; }

    public Hanging getEntity() { return hanging; }
}
