package org.bukkit;

/**
 * L-P1-04：手写真实 {@code Statistic} 枚举（替换 codegen 生成壳）。
 *
 * <p>数据来源 = 真实 paper-api 1.21.11：每个常量的 {@link Type} 与 {{@link NamespacedKey}}
 * 都由运行期反射实测后固化进本表（不是按名字猜的）；{@code getType()/getKey()/
 * isSubstatistic()/isBlock()} 返回真实值。
 *
 * <p>统计文件（{@code world/stats/<uuid>.json}）的分类映射见
 * {@code com.mcchajian.rt.playerdata.PlayerStatistics}：UNTYPED → minecraft:custom、
 * BLOCK → minecraft:mined、ITEM → used/crafted/broken/picked_up/dropped、
 * ENTITY → killed/killed_by。
 *
 * <p>本类登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public enum Statistic implements Keyed {
    ANIMALS_BRED(Type.UNTYPED, "minecraft:animals_bred"),
    AVIATE_ONE_CM(Type.UNTYPED, "minecraft:aviate_one_cm"),
    BELL_RING(Type.UNTYPED, "minecraft:bell_ring"),
    BOAT_ONE_CM(Type.UNTYPED, "minecraft:boat_one_cm"),
    ARMOR_CLEANED(Type.UNTYPED, "minecraft:armor_cleaned"),
    BANNER_CLEANED(Type.UNTYPED, "minecraft:banner_cleaned"),
    CLEAN_SHULKER_BOX(Type.UNTYPED, "minecraft:clean_shulker_box"),
    CLIMB_ONE_CM(Type.UNTYPED, "minecraft:climb_one_cm"),
    CROUCH_ONE_CM(Type.UNTYPED, "minecraft:crouch_one_cm"),
    DAMAGE_ABSORBED(Type.UNTYPED, "minecraft:damage_absorbed"),
    DAMAGE_BLOCKED_BY_SHIELD(Type.UNTYPED, "minecraft:damage_blocked_by_shield"),
    DAMAGE_DEALT(Type.UNTYPED, "minecraft:damage_dealt"),
    DAMAGE_DEALT_ABSORBED(Type.UNTYPED, "minecraft:damage_dealt_absorbed"),
    DAMAGE_DEALT_RESISTED(Type.UNTYPED, "minecraft:damage_dealt_resisted"),
    DAMAGE_RESISTED(Type.UNTYPED, "minecraft:damage_resisted"),
    DAMAGE_TAKEN(Type.UNTYPED, "minecraft:damage_taken"),
    DEATHS(Type.UNTYPED, "minecraft:deaths"),
    DROP_COUNT(Type.UNTYPED, "minecraft:drop_count"),
    CAKE_SLICES_EATEN(Type.UNTYPED, "minecraft:cake_slices_eaten"),
    ITEM_ENCHANTED(Type.UNTYPED, "minecraft:item_enchanted"),
    FALL_ONE_CM(Type.UNTYPED, "minecraft:fall_one_cm"),
    CAULDRON_FILLED(Type.UNTYPED, "minecraft:cauldron_filled"),
    FISH_CAUGHT(Type.UNTYPED, "minecraft:fish_caught"),
    FLY_ONE_CM(Type.UNTYPED, "minecraft:fly_one_cm"),
    HAPPY_GHAST_ONE_CM(Type.UNTYPED, "minecraft:happy_ghast_one_cm"),
    HORSE_ONE_CM(Type.UNTYPED, "minecraft:horse_one_cm"),
    DISPENSER_INSPECTED(Type.UNTYPED, "minecraft:dispenser_inspected"),
    DROPPER_INSPECTED(Type.UNTYPED, "minecraft:dropper_inspected"),
    HOPPER_INSPECTED(Type.UNTYPED, "minecraft:hopper_inspected"),
    INTERACT_WITH_ANVIL(Type.UNTYPED, "minecraft:interact_with_anvil"),
    BEACON_INTERACTION(Type.UNTYPED, "minecraft:beacon_interaction"),
    INTERACT_WITH_BLAST_FURNACE(Type.UNTYPED, "minecraft:interact_with_blast_furnace"),
    BREWINGSTAND_INTERACTION(Type.UNTYPED, "minecraft:brewingstand_interaction"),
    INTERACT_WITH_CAMPFIRE(Type.UNTYPED, "minecraft:interact_with_campfire"),
    INTERACT_WITH_CARTOGRAPHY_TABLE(Type.UNTYPED, "minecraft:interact_with_cartography_table"),
    CRAFTING_TABLE_INTERACTION(Type.UNTYPED, "minecraft:crafting_table_interaction"),
    FURNACE_INTERACTION(Type.UNTYPED, "minecraft:furnace_interaction"),
    INTERACT_WITH_GRINDSTONE(Type.UNTYPED, "minecraft:interact_with_grindstone"),
    INTERACT_WITH_LECTERN(Type.UNTYPED, "minecraft:interact_with_lectern"),
    INTERACT_WITH_LOOM(Type.UNTYPED, "minecraft:interact_with_loom"),
    INTERACT_WITH_SMITHING_TABLE(Type.UNTYPED, "minecraft:interact_with_smithing_table"),
    INTERACT_WITH_SMOKER(Type.UNTYPED, "minecraft:interact_with_smoker"),
    INTERACT_WITH_STONECUTTER(Type.UNTYPED, "minecraft:interact_with_stonecutter"),
    JUMP(Type.UNTYPED, "minecraft:jump"),
    LEAVE_GAME(Type.UNTYPED, "minecraft:leave_game"),
    MINECART_ONE_CM(Type.UNTYPED, "minecraft:minecart_one_cm"),
    MOB_KILLS(Type.UNTYPED, "minecraft:mob_kills"),
    NAUTILUS_ONE_CM(Type.UNTYPED, "minecraft:nautilus_one_cm"),
    OPEN_BARREL(Type.UNTYPED, "minecraft:open_barrel"),
    CHEST_OPENED(Type.UNTYPED, "minecraft:chest_opened"),
    ENDERCHEST_OPENED(Type.UNTYPED, "minecraft:enderchest_opened"),
    SHULKER_BOX_OPENED(Type.UNTYPED, "minecraft:shulker_box_opened"),
    PIG_ONE_CM(Type.UNTYPED, "minecraft:pig_one_cm"),
    NOTEBLOCK_PLAYED(Type.UNTYPED, "minecraft:noteblock_played"),
    RECORD_PLAYED(Type.UNTYPED, "minecraft:record_played"),
    PLAY_ONE_MINUTE(Type.UNTYPED, "minecraft:play_one_minute"),
    PLAYER_KILLS(Type.UNTYPED, "minecraft:player_kills"),
    FLOWER_POTTED(Type.UNTYPED, "minecraft:flower_potted"),
    RAID_TRIGGER(Type.UNTYPED, "minecraft:raid_trigger"),
    RAID_WIN(Type.UNTYPED, "minecraft:raid_win"),
    SLEEP_IN_BED(Type.UNTYPED, "minecraft:sleep_in_bed"),
    SNEAK_TIME(Type.UNTYPED, "minecraft:sneak_time"),
    SPRINT_ONE_CM(Type.UNTYPED, "minecraft:sprint_one_cm"),
    STRIDER_ONE_CM(Type.UNTYPED, "minecraft:strider_one_cm"),
    SWIM_ONE_CM(Type.UNTYPED, "minecraft:swim_one_cm"),
    TALKED_TO_VILLAGER(Type.UNTYPED, "minecraft:talked_to_villager"),
    TARGET_HIT(Type.UNTYPED, "minecraft:target_hit"),
    TIME_SINCE_DEATH(Type.UNTYPED, "minecraft:time_since_death"),
    TIME_SINCE_REST(Type.UNTYPED, "minecraft:time_since_rest"),
    TOTAL_WORLD_TIME(Type.UNTYPED, "minecraft:total_world_time"),
    TRADED_WITH_VILLAGER(Type.UNTYPED, "minecraft:traded_with_villager"),
    TRAPPED_CHEST_TRIGGERED(Type.UNTYPED, "minecraft:trapped_chest_triggered"),
    NOTEBLOCK_TUNED(Type.UNTYPED, "minecraft:noteblock_tuned"),
    CAULDRON_USED(Type.UNTYPED, "minecraft:cauldron_used"),
    WALK_ON_WATER_ONE_CM(Type.UNTYPED, "minecraft:walk_on_water_one_cm"),
    WALK_ONE_CM(Type.UNTYPED, "minecraft:walk_one_cm"),
    WALK_UNDER_WATER_ONE_CM(Type.UNTYPED, "minecraft:walk_under_water_one_cm"),
    BREAK_ITEM(Type.ITEM, "minecraft:break_item"),
    CRAFT_ITEM(Type.ITEM, "minecraft:craft_item"),
    DROP(Type.ITEM, "minecraft:drop"),
    KILL_ENTITY(Type.ENTITY, "minecraft:kill_entity"),
    ENTITY_KILLED_BY(Type.ENTITY, "minecraft:entity_killed_by"),
    MINE_BLOCK(Type.BLOCK, "minecraft:mine_block"),
    PICKUP(Type.ITEM, "minecraft:pickup"),
    USE_ITEM(Type.ITEM, "minecraft:use_item");

    /** 统计类型（决定 stats JSON 的分类与是否带子键）。 */
    public enum Type {
        UNTYPED, ITEM, BLOCK, ENTITY
    }

    private final Type type;
    private final NamespacedKey key;

    Statistic(final Type type, final String key) {
        this.type = type;
        this.key = NamespacedKey.minecraft(key.substring("minecraft:".length()));
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    public Type getType() {
        return type;
    }

    /** 带子键的统计（ITEM/BLOCK/ENTITY）返回 true（vanilla 语义）。 */
    public boolean isSubstatistic() {
        return type != Type.UNTYPED;
    }

    public boolean isBlock() {
        return type == Type.BLOCK;
    }
}
