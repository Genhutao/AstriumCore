import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.vibrations.VibrationSystem;

/** Independent local metadata check for the registry IDs referenced by Update Tags. */
public final class BukkitTagProbe {
    private static <T> void write(BufferedWriter out, String name, Registry<T> registry) throws IOException {
        for (T value : registry) {
            String row = name + "\t" + registry.getId(value) + "\t" + registry.getKey(value);
            if (value instanceof GameEvent event) {
                var key = BuiltInRegistries.GAME_EVENT.getResourceKey(event).orElseThrow();
                row += "\t" + event.notificationRadius() + "\t" + VibrationSystem.getGameEventFrequency(key);
            }
            out.write(row);
            out.newLine();
        }
    }

    public static void main(String[] args) throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try (var out = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.UTF_8)) {
            write(out, "block", BuiltInRegistries.BLOCK);
            write(out, "item", BuiltInRegistries.ITEM);
            write(out, "fluid", BuiltInRegistries.FLUID);
            write(out, "entity_type", BuiltInRegistries.ENTITY_TYPE);
            write(out, "game_event", BuiltInRegistries.GAME_EVENT);
        }
    }
}
