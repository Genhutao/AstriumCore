package com.destroystokyo.paper.entity.ai;

public interface MobGoals {
    <T extends org.bukkit.entity.Mob> void addGoal(T p0, int p1, com.destroystokyo.paper.entity.ai.Goal<T> p2);
    <T extends org.bukkit.entity.Mob> void removeGoal(T p0, com.destroystokyo.paper.entity.ai.Goal<T> p1);
    <T extends org.bukkit.entity.Mob> void removeAllGoals(T p0);
    <T extends org.bukkit.entity.Mob> void removeAllGoals(T p0, com.destroystokyo.paper.entity.ai.GoalType p1);
    <T extends org.bukkit.entity.Mob> void removeGoal(T p0, com.destroystokyo.paper.entity.ai.GoalKey<T> p1);
    <T extends org.bukkit.entity.Mob> boolean hasGoal(T p0, com.destroystokyo.paper.entity.ai.GoalKey<T> p1);
    <T extends org.bukkit.entity.Mob> com.destroystokyo.paper.entity.ai.Goal<T> getGoal(T p0, com.destroystokyo.paper.entity.ai.GoalKey<T> p1);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getGoals(T p0, com.destroystokyo.paper.entity.ai.GoalKey<T> p1);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getAllGoals(T p0);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getAllGoals(T p0, com.destroystokyo.paper.entity.ai.GoalType p1);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getAllGoalsWithout(T p0, com.destroystokyo.paper.entity.ai.GoalType p1);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getRunningGoals(T p0);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getRunningGoals(T p0, com.destroystokyo.paper.entity.ai.GoalType p1);
    <T extends org.bukkit.entity.Mob> java.util.Collection<com.destroystokyo.paper.entity.ai.Goal<T>> getRunningGoalsWithout(T p0, com.destroystokyo.paper.entity.ai.GoalType p1);
}
