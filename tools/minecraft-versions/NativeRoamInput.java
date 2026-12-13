package fixture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;

/** Disposable 26.4 GUI fixture: set stock movement keys before the normal player tick. */
final class NativeRoamInput {
    private enum Stage { WAIT_OUT, OUTBOUND, WAIT_RETURN, RETURNING, WAIT_QUIT, QUITTING, FAILED }

    private final Path control;
    private final double outboundZ;
    private final double returnZ;
    private Stage stage = Stage.WAIT_OUT;
    private long started;
    private int focusedTicks;
    private int unfocusedTicks;

    NativeRoamInput(String path, double outboundZ, double returnZ) {
        this.control = Path.of(path);
        this.outboundZ = outboundZ;
        this.returnZ = returnZ;
    }

    private boolean permitted(String command) {
        // Created once by the host-side test, only after the preceding protocol gate.
        return Files.isRegularFile(control.resolve(command));
    }

    private void record(String marker, double z) throws IOException {
        Files.writeString(control.resolve("input.txt"),
                String.format(Locale.ROOT, "%s %.9f %d %d%n", marker, z, focusedTicks, unfocusedTicks),
                StandardOpenOption.APPEND);
    }

    private void begin(Stage next, String marker, double z) throws IOException {
        started = System.nanoTime();
        focusedTicks = 0;
        unfocusedTicks = 0;
        record(marker, z);
        stage = next;
    }

    private static void keys(Minecraft game, boolean forward, boolean backward) {
        var options = game.options;
        options.keyUp.setDown(forward);
        options.keyDown.setDown(backward);
        // Neutral only in this disposable instance; don't rebind or persist any key.
        options.keyLeft.setDown(false);
        options.keyRight.setDown(false);
        options.keyJump.setDown(false);
        options.keyShift.setDown(false);
        options.keySprint.setDown(false);
    }

    void tick(Minecraft game, boolean eligible, boolean cacheReady, double z) {
        if (stage == Stage.FAILED || stage == Stage.QUITTING) return;
        try {
            if (!eligible) {
                if (stage == Stage.WAIT_OUT) {
                    keys(game, false, false);
                    return;
                }
                throw new IllegalStateException("left loaded, unpaused spectator PLAY during roam");
            }
            switch (stage) {
                case WAIT_OUT -> {
                    if (cacheReady && permitted("forward")) begin(Stage.OUTBOUND, "OUTBOUND_START", z);
                }
                case OUTBOUND -> {
                    if (z >= outboundZ) {
                        record("OUTBOUND_STOP", z);
                        stage = Stage.WAIT_RETURN;
                    }
                }
                case WAIT_RETURN -> {
                    if (permitted("return")) begin(Stage.RETURNING, "RETURN_START", z);
                }
                case RETURNING -> {
                    if (z <= returnZ) {
                        record("RETURN_STOP", z);
                        stage = Stage.WAIT_QUIT;
                    }
                }
                case WAIT_QUIT -> {
                    if (permitted("quit")) {
                        focusedTicks = 0;
                        unfocusedTicks = 0;
                        record("QUIT", z);
                        stage = Stage.QUITTING;
                        game.stop(); // Same stock shutdown path as a window close, without targeting any window.
                    }
                }
                default -> throw new AssertionError(stage);
            }
            boolean moving = stage == Stage.OUTBOUND || stage == Stage.RETURNING;
            if (moving) {
                if (System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(30)) {
                    throw new IllegalStateException("scripted leg did not reach its threshold in 30 seconds");
                }
                if (game.isWindowActive()) focusedTicks++;
                else unfocusedTicks++;
            }
            keys(game, stage == Stage.OUTBOUND, stage == Stage.RETURNING);
        } catch (IOException | RuntimeException failure) {
            keys(game, false, false);
            stage = Stage.FAILED;
            try {
                record("FAILED", Double.NaN);
            } catch (IOException markerFailure) {
                failure.addSuppressed(markerFailure);
            }
            throw new IllegalStateException("[native-778-input] scripted drive failed", failure);
        }
    }
}
