package astrium;

/** Client entry point selected by {@code entrypoint} in a mod's {@code astrium.mod.json}. */
public interface ClientMod {
    /** Called once during premain, after all declared dependencies have initialized. */
    void onInitializeClient() throws Exception;
}
