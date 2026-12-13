package org.bukkit;

public @interface Warning {
    boolean value() default false;
    java.lang.String reason() default "";
    public static enum WarningState {
        ON, OFF, DEFAULT;
        private static final java.util.Map<java.lang.String, org.bukkit.Warning.WarningState> values = null;
        public boolean printFor(org.bukkit.Warning p0) { throw new UnsupportedOperationException("stub"); }
        public static org.bukkit.Warning.WarningState value(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
