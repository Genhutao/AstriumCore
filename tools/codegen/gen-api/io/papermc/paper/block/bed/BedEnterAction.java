package io.papermc.paper.block.bed;

public interface BedEnterAction {
    io.papermc.paper.block.bed.BedRuleResult canSleep();
    io.papermc.paper.block.bed.BedRuleResult canSetSpawn();
    io.papermc.paper.block.bed.BedEnterProblem problem();
    net.kyori.adventure.text.Component errorMessage();
}
