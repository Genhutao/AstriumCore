package com.destroystokyo.paper;

public interface SkinParts {
    static com.destroystokyo.paper.SkinParts.Mutable allParts() { throw new UnsupportedOperationException("stub"); }
    boolean hasCapeEnabled();
    boolean hasJacketEnabled();
    boolean hasLeftSleeveEnabled();
    boolean hasRightSleeveEnabled();
    boolean hasLeftPantsEnabled();
    boolean hasRightPantsEnabled();
    boolean hasHatsEnabled();
    int getRaw();
    com.destroystokyo.paper.SkinParts.Mutable mutableCopy();
    public interface Mutable extends com.destroystokyo.paper.SkinParts {
        void setCapeEnabled(boolean p0);
        void setJacketEnabled(boolean p0);
        void setLeftSleeveEnabled(boolean p0);
        void setRightSleeveEnabled(boolean p0);
        void setLeftPantsEnabled(boolean p0);
        void setRightPantsEnabled(boolean p0);
        void setHatsEnabled(boolean p0);
        com.destroystokyo.paper.SkinParts immutableCopy();
    }
}
