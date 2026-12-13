package io.papermc.paper.datacomponent.item;

public interface KineticWeapon {
    static io.papermc.paper.datacomponent.item.KineticWeapon.Builder kineticWeapon() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.KineticWeapon.Condition condition(int p0, float p1, float p2) { throw new UnsupportedOperationException("stub"); }
    int contactCooldownTicks();
    int delayTicks();
    io.papermc.paper.datacomponent.item.KineticWeapon.Condition dismountConditions();
    io.papermc.paper.datacomponent.item.KineticWeapon.Condition knockbackConditions();
    io.papermc.paper.datacomponent.item.KineticWeapon.Condition damageConditions();
    float forwardMovement();
    float damageMultiplier();
    net.kyori.adventure.key.Key sound();
    net.kyori.adventure.key.Key hitSound();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.KineticWeapon> {
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder contactCooldownTicks(int p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder delayTicks(int p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder dismountConditions(io.papermc.paper.datacomponent.item.KineticWeapon.Condition p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder knockbackConditions(io.papermc.paper.datacomponent.item.KineticWeapon.Condition p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder damageConditions(io.papermc.paper.datacomponent.item.KineticWeapon.Condition p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder forwardMovement(float p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder damageMultiplier(float p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder sound(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.KineticWeapon.Builder hitSound(net.kyori.adventure.key.Key p0);
    }
    public interface Condition {
        int maxDurationTicks();
        float minSpeed();
        float minRelativeSpeed();
    }
}
