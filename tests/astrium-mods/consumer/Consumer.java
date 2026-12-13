package fixtures.consumer;

import astrium.ClientMod;
import astrium.Events;
import fixtures.provider.Provider;

public final class Consumer implements ClientMod {
    static {
        System.out.println("consumer:class-init");
    }

    @Override
    public void onInitializeClient() {
        System.out.println("consumer:initialize");
        ClassLoader own = getClass().getClassLoader();
        if (own != Thread.currentThread().getContextClassLoader()
                || own == Provider.class.getClassLoader()) {
            throw new AssertionError("expected a distinct mod loader and mod context class loader");
        }
        Events.onClientTick(() -> System.out.println("consumer:tick=" + Provider.word()));
    }
}
