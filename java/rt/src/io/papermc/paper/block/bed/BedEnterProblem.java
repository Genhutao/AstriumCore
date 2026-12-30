package io.papermc.paper.block.bed;

import net.kyori.adventure.text.Component;

public interface BedEnterProblem {
    BedEnterProblem TOO_FAR_AWAY = () -> Component.translatable("block.minecraft.bed.too_far_away");
    BedEnterProblem OBSTRUCTED = () -> Component.translatable("block.minecraft.bed.obstructed");
    BedEnterProblem NOT_SAFE = () -> Component.translatable("block.minecraft.bed.not_safe");
    BedEnterProblem EXPLOSION = () -> null;
    BedEnterProblem OTHER = () -> null;

    Component errorMessage();
}
