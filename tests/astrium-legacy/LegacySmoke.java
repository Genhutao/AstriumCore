import astrium.ClientVersion;
import astrium.Events;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class LegacySmoke {
    public static void main(String[] args) {
        if (ClientVersion.current() != ClientVersion.V1_12_2) {
            throw new AssertionError("legacy override was not selected");
        }
        List<String> calls = new ArrayList<>();
        Events.onClientStart(() -> {
            throw new IllegalStateException("startup callback test");
        });
        Events.onClientStart(() -> calls.add("startup"));
        Events.onClientTick(() -> calls.add("tick"));
        bib client = new bib(calls);
        try {
            client.initialize(true);
            throw new AssertionError("expected vanilla startup failure");
        } catch (IllegalStateException expected) {
            if (!calls.isEmpty()) {
                throw new AssertionError("startup fired after an exceptional exit: " + calls);
            }
        }
        client.initialize(false);
        client.initialize(false);
        client.t();
        client.t();
        if (!calls.equals(Arrays.asList("vanilla init", "startup", "vanilla init", "tick", "vanilla tick",
                "tick", "vanilla tick")) || Events.isolatedExceptionCount() != 1) {
            throw new AssertionError("unexpected callback results: " + calls);
        }
        System.out.println("PASS legacy startup and tick callbacks in runtime order");
    }
}

/** Local target with the same descriptors as the official class. */
final class bib {
    private final List<String> calls;
    private boolean fail;

    bib(List<String> calls) {
        this.calls = calls;
    }

    void initialize(boolean failure) {
        fail = failure;
        aq();
    }

    private void aq() {
        if (fail) {
            throw new IllegalStateException("vanilla startup failure");
        }
        calls.add("vanilla init");
    }

    public void t() {
        calls.add("vanilla tick");
    }
}
