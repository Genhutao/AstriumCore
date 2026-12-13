// ============================================================================
//  org.bukkit.damage.DamageType —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：reference/mcdata/damage_types.json（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftDamageType 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit.damage;

public interface DamageType extends org.bukkit.Keyed, org.bukkit.Translatable {

    /** {@code minecraft:arrow}（messageId={@code arrow}，注册表 id=0）。 */
    DamageType ARROW = DamageTypeSupport.make(0);

    /** {@code minecraft:bad_respawn_point}（messageId={@code badRespawnPoint}，注册表 id=1）。 */
    DamageType BAD_RESPAWN_POINT = DamageTypeSupport.make(1);

    /** {@code minecraft:cactus}（messageId={@code cactus}，注册表 id=2）。 */
    DamageType CACTUS = DamageTypeSupport.make(2);

    /** {@code minecraft:campfire}（messageId={@code inFire}，注册表 id=3）。 */
    DamageType CAMPFIRE = DamageTypeSupport.make(3);

    /** {@code minecraft:cramming}（messageId={@code cramming}，注册表 id=4）。 */
    DamageType CRAMMING = DamageTypeSupport.make(4);

    /** {@code minecraft:dragon_breath}（messageId={@code dragonBreath}，注册表 id=5）。 */
    DamageType DRAGON_BREATH = DamageTypeSupport.make(5);

    /** {@code minecraft:drown}（messageId={@code drown}，注册表 id=6）。 */
    DamageType DROWN = DamageTypeSupport.make(6);

    /** {@code minecraft:dry_out}（messageId={@code dryout}，注册表 id=7）。 */
    DamageType DRY_OUT = DamageTypeSupport.make(7);

    /** {@code minecraft:ender_pearl}（messageId={@code fall}，注册表 id=8）。 */
    DamageType ENDER_PEARL = DamageTypeSupport.make(8);

    /** {@code minecraft:explosion}（messageId={@code explosion}，注册表 id=9）。 */
    DamageType EXPLOSION = DamageTypeSupport.make(9);

    /** {@code minecraft:fall}（messageId={@code fall}，注册表 id=10）。 */
    DamageType FALL = DamageTypeSupport.make(10);

    /** {@code minecraft:falling_anvil}（messageId={@code anvil}，注册表 id=11）。 */
    DamageType FALLING_ANVIL = DamageTypeSupport.make(11);

    /** {@code minecraft:falling_block}（messageId={@code fallingBlock}，注册表 id=12）。 */
    DamageType FALLING_BLOCK = DamageTypeSupport.make(12);

    /** {@code minecraft:falling_stalactite}（messageId={@code fallingStalactite}，注册表 id=13）。 */
    DamageType FALLING_STALACTITE = DamageTypeSupport.make(13);

    /** {@code minecraft:fireball}（messageId={@code fireball}，注册表 id=14）。 */
    DamageType FIREBALL = DamageTypeSupport.make(14);

    /** {@code minecraft:fireworks}（messageId={@code fireworks}，注册表 id=15）。 */
    DamageType FIREWORKS = DamageTypeSupport.make(15);

    /** {@code minecraft:fly_into_wall}（messageId={@code flyIntoWall}，注册表 id=16）。 */
    DamageType FLY_INTO_WALL = DamageTypeSupport.make(16);

    /** {@code minecraft:freeze}（messageId={@code freeze}，注册表 id=17）。 */
    DamageType FREEZE = DamageTypeSupport.make(17);

    /** {@code minecraft:generic}（messageId={@code generic}，注册表 id=18）。 */
    DamageType GENERIC = DamageTypeSupport.make(18);

    /** {@code minecraft:generic_kill}（messageId={@code genericKill}，注册表 id=19）。 */
    DamageType GENERIC_KILL = DamageTypeSupport.make(19);

    /** {@code minecraft:hot_floor}（messageId={@code hotFloor}，注册表 id=20）。 */
    DamageType HOT_FLOOR = DamageTypeSupport.make(20);

    /** {@code minecraft:in_fire}（messageId={@code inFire}，注册表 id=21）。 */
    DamageType IN_FIRE = DamageTypeSupport.make(21);

    /** {@code minecraft:in_wall}（messageId={@code inWall}，注册表 id=22）。 */
    DamageType IN_WALL = DamageTypeSupport.make(22);

    /** {@code minecraft:indirect_magic}（messageId={@code indirectMagic}，注册表 id=23）。 */
    DamageType INDIRECT_MAGIC = DamageTypeSupport.make(23);

    /** {@code minecraft:lava}（messageId={@code lava}，注册表 id=24）。 */
    DamageType LAVA = DamageTypeSupport.make(24);

    /** {@code minecraft:lightning_bolt}（messageId={@code lightningBolt}，注册表 id=25）。 */
    DamageType LIGHTNING_BOLT = DamageTypeSupport.make(25);

    /** {@code minecraft:mace_smash}（messageId={@code mace_smash}，注册表 id=26）。 */
    DamageType MACE_SMASH = DamageTypeSupport.make(26);

    /** {@code minecraft:magic}（messageId={@code magic}，注册表 id=27）。 */
    DamageType MAGIC = DamageTypeSupport.make(27);

    /** {@code minecraft:mob_attack}（messageId={@code mob}，注册表 id=28）。 */
    DamageType MOB_ATTACK = DamageTypeSupport.make(28);

    /** {@code minecraft:mob_attack_no_aggro}（messageId={@code mob}，注册表 id=29）。 */
    DamageType MOB_ATTACK_NO_AGGRO = DamageTypeSupport.make(29);

    /** {@code minecraft:mob_projectile}（messageId={@code mob}，注册表 id=30）。 */
    DamageType MOB_PROJECTILE = DamageTypeSupport.make(30);

    /** {@code minecraft:on_fire}（messageId={@code onFire}，注册表 id=31）。 */
    DamageType ON_FIRE = DamageTypeSupport.make(31);

    /** {@code minecraft:out_of_world}（messageId={@code outOfWorld}，注册表 id=32）。 */
    DamageType OUT_OF_WORLD = DamageTypeSupport.make(32);

    /** {@code minecraft:outside_border}（messageId={@code outsideBorder}，注册表 id=33）。 */
    DamageType OUTSIDE_BORDER = DamageTypeSupport.make(33);

    /** {@code minecraft:player_attack}（messageId={@code player}，注册表 id=34）。 */
    DamageType PLAYER_ATTACK = DamageTypeSupport.make(34);

    /** {@code minecraft:player_explosion}（messageId={@code explosion.player}，注册表 id=35）。 */
    DamageType PLAYER_EXPLOSION = DamageTypeSupport.make(35);

    /** {@code minecraft:sonic_boom}（messageId={@code sonic_boom}，注册表 id=36）。 */
    DamageType SONIC_BOOM = DamageTypeSupport.make(36);

    /** {@code minecraft:spear}（messageId={@code spear}，注册表 id=37）。 */
    DamageType SPEAR = DamageTypeSupport.make(37);

    /** {@code minecraft:spit}（messageId={@code mob}，注册表 id=38）。 */
    DamageType SPIT = DamageTypeSupport.make(38);

    /** {@code minecraft:stalagmite}（messageId={@code stalagmite}，注册表 id=39）。 */
    DamageType STALAGMITE = DamageTypeSupport.make(39);

    /** {@code minecraft:starve}（messageId={@code starve}，注册表 id=40）。 */
    DamageType STARVE = DamageTypeSupport.make(40);

    /** {@code minecraft:sting}（messageId={@code sting}，注册表 id=41）。 */
    DamageType STING = DamageTypeSupport.make(41);

    /** {@code minecraft:sweet_berry_bush}（messageId={@code sweetBerryBush}，注册表 id=42）。 */
    DamageType SWEET_BERRY_BUSH = DamageTypeSupport.make(42);

    /** {@code minecraft:thorns}（messageId={@code thorns}，注册表 id=43）。 */
    DamageType THORNS = DamageTypeSupport.make(43);

    /** {@code minecraft:thrown}（messageId={@code thrown}，注册表 id=44）。 */
    DamageType THROWN = DamageTypeSupport.make(44);

    /** {@code minecraft:trident}（messageId={@code trident}，注册表 id=45）。 */
    DamageType TRIDENT = DamageTypeSupport.make(45);

    /** {@code minecraft:unattributed_fireball}（messageId={@code onFire}，注册表 id=46）。 */
    DamageType UNATTRIBUTED_FIREBALL = DamageTypeSupport.make(46);

    /** {@code minecraft:wind_charge}（messageId={@code mob}，注册表 id=47）。 */
    DamageType WIND_CHARGE = DamageTypeSupport.make(47);

    /** {@code minecraft:wither}（messageId={@code wither}，注册表 id=48）。 */
    DamageType WITHER = DamageTypeSupport.make(48);

    /** {@code minecraft:wither_skull}（messageId={@code witherSkull}，注册表 id=49）。 */
    DamageType WITHER_SKULL = DamageTypeSupport.make(49);


    private static DamageType getDamageType(final String name) {
        return DamageTypeSupport.byKeyPath(name);
    }

    /**
     * Paper 语义：返回 vanilla 的 msgId（CraftDamageType.getTranslationKey 直接返回
     * {@code DamageType.msgId()}，不带 {@code death.attack.} 前缀）。
     */
    String getTranslationKey();

    DamageScaling getDamageScaling();

    DamageEffect getDamageEffect();

    DeathMessageType getDeathMessageType();

    float getExhaustion();
}

/** DamageType 真实数据表（wire 顺序 = 数据文件按 key 字典序，与 native tags_data 一致）。 */
final class DamageTypeSupport {

    private static final int N = 50;

    /** 每行：name, keyPath, messageId, exhaustion, scaling, effects, deathMessageType, id。 */
    private static final Object[] DATA = {
                "ARROW", "arrow", "arrow", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 0,
                "BAD_RESPAWN_POINT", "bad_respawn_point", "badRespawnPoint", 0.1f, DamageScaling.ALWAYS, DamageEffect.HURT, DeathMessageType.INTENTIONAL_GAME_DESIGN, 1,
                "CACTUS", "cactus", "cactus", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 2,
                "CAMPFIRE", "campfire", "inFire", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 3,
                "CRAMMING", "cramming", "cramming", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 4,
                "DRAGON_BREATH", "dragon_breath", "dragonBreath", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 5,
                "DROWN", "drown", "drown", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.DROWNING, DeathMessageType.DEFAULT, 6,
                "DRY_OUT", "dry_out", "dryout", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 7,
                "ENDER_PEARL", "ender_pearl", "fall", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.FALL_VARIANTS, 8,
                "EXPLOSION", "explosion", "explosion", 0.1f, DamageScaling.ALWAYS, DamageEffect.HURT, DeathMessageType.DEFAULT, 9,
                "FALL", "fall", "fall", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.FALL_VARIANTS, 10,
                "FALLING_ANVIL", "falling_anvil", "anvil", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 11,
                "FALLING_BLOCK", "falling_block", "fallingBlock", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 12,
                "FALLING_STALACTITE", "falling_stalactite", "fallingStalactite", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 13,
                "FIREBALL", "fireball", "fireball", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 14,
                "FIREWORKS", "fireworks", "fireworks", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 15,
                "FLY_INTO_WALL", "fly_into_wall", "flyIntoWall", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 16,
                "FREEZE", "freeze", "freeze", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.FREEZING, DeathMessageType.DEFAULT, 17,
                "GENERIC", "generic", "generic", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 18,
                "GENERIC_KILL", "generic_kill", "genericKill", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 19,
                "HOT_FLOOR", "hot_floor", "hotFloor", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 20,
                "IN_FIRE", "in_fire", "inFire", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 21,
                "IN_WALL", "in_wall", "inWall", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 22,
                "INDIRECT_MAGIC", "indirect_magic", "indirectMagic", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 23,
                "LAVA", "lava", "lava", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 24,
                "LIGHTNING_BOLT", "lightning_bolt", "lightningBolt", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 25,
                "MACE_SMASH", "mace_smash", "mace_smash", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 26,
                "MAGIC", "magic", "magic", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 27,
                "MOB_ATTACK", "mob_attack", "mob", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 28,
                "MOB_ATTACK_NO_AGGRO", "mob_attack_no_aggro", "mob", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 29,
                "MOB_PROJECTILE", "mob_projectile", "mob", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 30,
                "ON_FIRE", "on_fire", "onFire", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 31,
                "OUT_OF_WORLD", "out_of_world", "outOfWorld", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 32,
                "OUTSIDE_BORDER", "outside_border", "outsideBorder", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 33,
                "PLAYER_ATTACK", "player_attack", "player", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 34,
                "PLAYER_EXPLOSION", "player_explosion", "explosion.player", 0.1f, DamageScaling.ALWAYS, DamageEffect.HURT, DeathMessageType.DEFAULT, 35,
                "SONIC_BOOM", "sonic_boom", "sonic_boom", 0.0f, DamageScaling.ALWAYS, DamageEffect.HURT, DeathMessageType.DEFAULT, 36,
                "SPEAR", "spear", "spear", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 37,
                "SPIT", "spit", "mob", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 38,
                "STALAGMITE", "stalagmite", "stalagmite", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 39,
                "STARVE", "starve", "starve", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 40,
                "STING", "sting", "sting", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 41,
                "SWEET_BERRY_BUSH", "sweet_berry_bush", "sweetBerryBush", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.POKING, DeathMessageType.DEFAULT, 42,
                "THORNS", "thorns", "thorns", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.THORNS, DeathMessageType.DEFAULT, 43,
                "THROWN", "thrown", "thrown", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 44,
                "TRIDENT", "trident", "trident", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 45,
                "UNATTRIBUTED_FIREBALL", "unattributed_fireball", "onFire", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.BURNING, DeathMessageType.DEFAULT, 46,
                "WIND_CHARGE", "wind_charge", "mob", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 47,
                "WITHER", "wither", "wither", 0.0f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 48,
                "WITHER_SKULL", "wither_skull", "witherSkull", 0.1f, DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER, DamageEffect.HURT, DeathMessageType.DEFAULT, 49
    };

    static final DamageType[] VALUES = new DamageType[N];

    private static final java.util.Map<String, DamageType> BY_KEY_PATH =
            new java.util.HashMap<>(N * 2);

    static {
        for (int i = 0; i < N; i++) {
            int p = i * 8;
            final DamageType type = new Impl(
                    (String) DATA[p], (String) DATA[p + 1], (String) DATA[p + 2],
                    (Float) DATA[p + 3], (DamageScaling) DATA[p + 4],
                    (DamageEffect) DATA[p + 5], (DeathMessageType) DATA[p + 6],
                    (Integer) DATA[p + 7]);
            VALUES[i] = type;
            BY_KEY_PATH.put((String) DATA[p + 1], type);
        }
    }

    private DamageTypeSupport() {
    }

    static DamageType make(final int i) { return VALUES[i]; }

    static DamageType byKeyPath(final String path) { return BY_KEY_PATH.get(path); }

    private static final class Impl implements DamageType {

        private final String name;
        private final String path;
        private final String messageId;
        private final float exhaustion;
        private final DamageScaling scaling;
        private final DamageEffect effect;
        private final DeathMessageType deathMessageType;
        private final int id;
        private final org.bukkit.NamespacedKey key;

        Impl(final String name, final String path, final String messageId, final float exhaustion,
                final DamageScaling scaling, final DamageEffect effect,
                final DeathMessageType deathMessageType, final int id) {
            this.name = name;
            this.path = path;
            this.messageId = messageId;
            this.exhaustion = exhaustion;
            this.scaling = scaling;
            this.effect = effect;
            this.deathMessageType = deathMessageType;
            this.id = id;
            this.key = org.bukkit.NamespacedKey.minecraft(path);
        }

        @Override
        public org.bukkit.NamespacedKey getKey() { return key; }

        @Override
        public net.kyori.adventure.key.Key key() { return key; }

        @Override
        public String getTranslationKey() { return messageId; }

        @Override
        public DamageScaling getDamageScaling() { return scaling; }

        @Override
        public DamageEffect getDamageEffect() { return effect; }

        @Override
        public DeathMessageType getDeathMessageType() { return deathMessageType; }

        @Override
        public float getExhaustion() { return exhaustion; }

        @Override
        public String toString() { return "DamageType:" + name; }
    }
}
