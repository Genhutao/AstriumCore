import astrium.ClientVersion;
import astrium.Events;
import net.minecraft.client.Minecraft;
import java.util.ArrayList;
import java.util.List;

public final class ClientLoop {
    public static void main(String[] args) {
        String version = args[0];
        if (!ClientVersion.current().id().equals(version)) {
            throw new AssertionError(version + " explicit selection failed");
        }
        List<String> calls = new ArrayList<>();
        Events.onClientStart(() -> {
            calls.add("startup callback");
            Events.onClientTick(() -> calls.add("tick callback"));
        });
        Minecraft client = new Minecraft(calls);
        client.run();
        client.run();
        if (!calls.equals(List.of("startup callback", "run", "tick callback", "tick", "run", "tick callback", "tick"))) {
            throw new AssertionError("wrong lifecycle callback order: " + calls);
        }
        System.out.println("PASS " + version + " startup callback is one-shot and precedes the first tick");
    }
}
