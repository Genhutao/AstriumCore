package io.papermc.paper.scoreboard.numbers;

public interface FixedFormat extends io.papermc.paper.scoreboard.numbers.NumberFormat, net.kyori.adventure.text.ComponentLike {
    net.kyori.adventure.text.Component component();
}
