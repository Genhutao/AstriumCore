// ============================================================================
//  org.bukkit.damage.DamageEffect —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//
//  数据真源：client jar net.minecraft.world.damagesource.DamageEffects（6 常量）（1.21.11 客户端 jar 的 data/minecraft/**，由
//  build/tmp/bukkit-uoe4/tools/export_mcdata4.py 导出，可复跑）。
//  方法语义：与 paper-api 字节码 + Paper 服务端 CraftDamageEffect 逐指令对照。
//  生成器：build/tmp/bukkit-uoe4/tools/gen_java_data_classes.py（勿手改生成段）
// ============================================================================
package org.bukkit.damage;

public interface DamageEffect {

    /** {@code #HURT}（vanilla DamageEffects 序列化名 {@code hurt}）。 */
    DamageEffect HURT = DamageEffectSupport.make(0);

    /** {@code #THORNS}（vanilla DamageEffects 序列化名 {@code thorns}）。 */
    DamageEffect THORNS = DamageEffectSupport.make(1);

    /** {@code #DROWNING}（vanilla DamageEffects 序列化名 {@code drowning}）。 */
    DamageEffect DROWNING = DamageEffectSupport.make(2);

    /** {@code #BURNING}（vanilla DamageEffects 序列化名 {@code burning}）。 */
    DamageEffect BURNING = DamageEffectSupport.make(3);

    /** {@code #POKING}（vanilla DamageEffects 序列化名 {@code poking}）。 */
    DamageEffect POKING = DamageEffectSupport.make(4);

    /** {@code #FREEZING}（vanilla DamageEffects 序列化名 {@code freezing}）。 */
    DamageEffect FREEZING = DamageEffectSupport.make(5);


    private static DamageEffect getDamageEffect(final String name) {
        for (final DamageEffect effect : DamageEffectSupport.VALUES) {
            if (effect.name().equalsIgnoreCase(name)) {
                return effect;
            }
        }
        return null;
    }

    String name();

    /**
     * 真实语义：返回该伤害效果对应的 {@link org.bukkit.Sound}（vanilla
     * {@code DamageEffects.sound()}）。本运行时未装载声音注册表（sound key 在数据里），
     * 属 B 类缺口，诚实 UOE。
     */
    org.bukkit.Sound getSound();
}

/** DamageEffect 真实数据表。 */
final class DamageEffectSupport {

    static final DamageEffect[] VALUES = new DamageEffect[6];

    private DamageEffectSupport() {
    }

    static {
        for (int i = 0; i < 6; i++) {
            VALUES[i] = new Impl(i);
        }
    }

    static DamageEffect make(final int i) { return VALUES[i]; }

    private static final class Impl implements DamageEffect {

        private final int ordinal;

        Impl(final int ordinal) { this.ordinal = ordinal; }

        @Override
        public String name() {
            switch (ordinal) {
                case 0: return "HURT";
                case 1: return "THORNS";
                case 2: return "DROWNING";
                case 3: return "BURNING";
                case 4: return "POKING";
                default: return "FREEZING";
            }
        }

        @Override
        public org.bukkit.Sound getSound() {
            throw new UnsupportedOperationException(
                    "not implemented: DamageEffect.getSound（缺 org.bukkit.Sound 注册表实现；"
                            + "本运行时未装载声音注册表）");
        }

        @Override
        public String toString() { return "DamageEffect:" + name(); }
    }
}
