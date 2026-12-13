package com.mcchajian.rt.mixin;

/**
 * Which side of a Fabric mixin config a class belongs to.
 *
 * <p>Mixin configs carry three class lists — {@code mixins}, {@code client},
 * {@code server}. Our converter is a server-side host, so {@code registerJar(...,
 * MixinSide.SERVER)} loads {@code mixins + server} and skips {@code client} entries
 * (recorded as a note, not an error — client-only mixins are legitimately absent on a
 * dedicated server).</p>
 */
public enum MixinSide {

    /** Dedicated server: load {@code mixins} + {@code server}, skip {@code client}. */
    SERVER,

    /** Client: load {@code mixins} + {@code client}, skip {@code server}. */
    CLIENT,

    /** Load every list (useful for tests). */
    ALL;

    /** True if a class list of the given kind contributes on this side. */
    public boolean includes(ClassListKind kind) {
        switch (kind) {
            case MIXINS:
                return true;
            case CLIENT:
                return this == CLIENT || this == ALL;
            case SERVER:
                return this == SERVER || this == ALL;
            default:
                return false;
        }
    }

    /** The three class lists of a mixin config. */
    public enum ClassListKind {
        MIXINS,
        CLIENT,
        SERVER
    }
}
