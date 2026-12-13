package net.minecraft.client;

import java.util.List;

/** Named bytecode target used to exercise the agent without a window or a server. */
public final class Minecraft {
    private final List<String> calls;

    public Minecraft(List<String> calls) {
        this.calls = calls;
    }

    public void run() {
        calls.add("run");
        tick();
    }

    public void tick() {
        calls.add("tick");
    }
}
