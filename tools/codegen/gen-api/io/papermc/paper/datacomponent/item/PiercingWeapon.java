package io.papermc.paper.datacomponent.item;

public interface PiercingWeapon {
    static io.papermc.paper.datacomponent.item.PiercingWeapon.Builder piercingWeapon() { throw new UnsupportedOperationException("stub"); }
    boolean dealsKnockback();
    boolean dismounts();
    net.kyori.adventure.key.Key sound();
    net.kyori.adventure.key.Key hitSound();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.PiercingWeapon> {
        io.papermc.paper.datacomponent.item.PiercingWeapon.Builder dealsKnockback(boolean p0);
        io.papermc.paper.datacomponent.item.PiercingWeapon.Builder dismounts(boolean p0);
        io.papermc.paper.datacomponent.item.PiercingWeapon.Builder sound(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.PiercingWeapon.Builder hitSound(net.kyori.adventure.key.Key p0);
    }
}
