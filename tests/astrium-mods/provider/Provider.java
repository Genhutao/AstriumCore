package fixtures.provider;

import astrium.ClientMod;
import astrium.Events;
import fixtures.library.Words;

public final class Provider implements ClientMod {
    static {
        System.out.println("provider:class-init");
    }

    private static boolean initialized;

    public static String word() {
        if (!initialized) {
            throw new IllegalStateException("provider was not initialized first");
        }
        return Words.read();
    }

    @Override
    public void onInitializeClient() {
        System.out.println("provider:initialize");
        if (Boolean.getBoolean("fixture.fail.provider")) {
            throw new IllegalStateException("fixture provider failed");
        }
        initialized = true;
        // Resolve the nested library and read its resources only after premain has returned.
        Events.onClientTick(() -> System.out.println("provider:tick=" + word()));
    }
}
