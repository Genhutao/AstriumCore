package io.papermc.paper.scoreboard.numbers;

public interface StyledFormat extends io.papermc.paper.scoreboard.numbers.NumberFormat, net.kyori.adventure.text.format.StyleBuilderApplicable {
    net.kyori.adventure.text.format.Style style();
}
