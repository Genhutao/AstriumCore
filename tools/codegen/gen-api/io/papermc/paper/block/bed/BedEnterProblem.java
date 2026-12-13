package io.papermc.paper.block.bed;

public interface BedEnterProblem {
    io.papermc.paper.block.bed.BedEnterProblem TOO_FAR_AWAY = null;
    io.papermc.paper.block.bed.BedEnterProblem OBSTRUCTED = null;
    io.papermc.paper.block.bed.BedEnterProblem NOT_SAFE = null;
    io.papermc.paper.block.bed.BedEnterProblem EXPLOSION = null;
    io.papermc.paper.block.bed.BedEnterProblem OTHER = null;
    net.kyori.adventure.text.Component errorMessage();
}
