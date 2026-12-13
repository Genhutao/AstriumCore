package io.papermc.paper.datacomponent.item;

public interface SwingAnimation {
    static io.papermc.paper.datacomponent.item.SwingAnimation.Builder swingAnimation() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.SwingAnimation.Animation type();
    int duration();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.SwingAnimation> {
        io.papermc.paper.datacomponent.item.SwingAnimation.Builder type(io.papermc.paper.datacomponent.item.SwingAnimation.Animation p0);
        io.papermc.paper.datacomponent.item.SwingAnimation.Builder duration(int p0);
    }
    enum Animation {
        NONE, WHACK, STAB;
    }
}
