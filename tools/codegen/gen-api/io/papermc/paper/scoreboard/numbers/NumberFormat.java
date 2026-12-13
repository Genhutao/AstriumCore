package io.papermc.paper.scoreboard.numbers;

public interface NumberFormat {
    static io.papermc.paper.scoreboard.numbers.NumberFormat blank() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.scoreboard.numbers.StyledFormat noStyle() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.scoreboard.numbers.StyledFormat styled(net.kyori.adventure.text.format.Style p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.scoreboard.numbers.StyledFormat styled(net.kyori.adventure.text.format.StyleBuilderApplicable[] p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.scoreboard.numbers.FixedFormat fixed(net.kyori.adventure.text.ComponentLike p0) { throw new UnsupportedOperationException("stub"); }
}
