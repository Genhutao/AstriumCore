package io.papermc.paper.datacomponent.item;

public interface Weapon {
    static io.papermc.paper.datacomponent.item.Weapon.Builder weapon() { throw new UnsupportedOperationException("stub"); }
    int itemDamagePerAttack();
    float disableBlockingForSeconds();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.Weapon> {
        io.papermc.paper.datacomponent.item.Weapon.Builder itemDamagePerAttack(int p0);
        io.papermc.paper.datacomponent.item.Weapon.Builder disableBlockingForSeconds(float p0);
    }
}
