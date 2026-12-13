package com.destroystokyo.paper.brigadier;

public interface BukkitBrigadierCommand<S extends com.destroystokyo.paper.brigadier.BukkitBrigadierCommandSource> extends com.mojang.brigadier.Command<S>, java.util.function.Predicate<S>, com.mojang.brigadier.suggestion.SuggestionProvider<S> {
}
