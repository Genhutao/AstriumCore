package com.destroystokyo.paper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** Paper particle builder. The world owns delivery, visibility and option validation. */
public class ParticleBuilder implements Cloneable {
    private Particle particle;
    private List<Player> receivers;
    private Player source;
    private Location location;
    private int count = 1;
    private double offsetX, offsetY, offsetZ;
    private double extra = 1;
    private Object data;
    private boolean force = true;

    public ParticleBuilder(Particle particle) { particle(particle); }

    private World world() {
        if (location == null || location.getWorld() == null) {
            throw new IllegalStateException("Set a particle location with a world first");
        }
        return location.getWorld();
    }

    public ParticleBuilder spawn() {
        world().spawnParticle(particle, receivers, source, location.getX(), location.getY(), location.getZ(),
                count, offsetX, offsetY, offsetZ, extra, data, force);
        return this;
    }

    public Particle particle() { return particle; }
    public ParticleBuilder particle(Particle type) {
        particle = Objects.requireNonNull(type, "particle");
        return this;
    }

    public List<Player> receivers() { return receivers; }
    public boolean hasReceivers() { return receivers != null && !receivers.isEmpty(); }
    public ParticleBuilder allPlayers() { receivers = null; return this; }
    public ParticleBuilder receivers(List<Player> selected) { return receivers((Collection<Player>) selected); }
    public ParticleBuilder receivers(Collection<Player> selected) {
        receivers = selected == null ? null : List.copyOf(selected);
        return this;
    }
    public ParticleBuilder receivers(Player... selected) {
        receivers = selected == null ? null : List.of(selected);
        return this;
    }

    public ParticleBuilder receivers(int radius) { return receivers(radius, radius, radius); }
    public ParticleBuilder receivers(int radius, boolean byDistance) {
        return nearby(radius, radius, radius, byDistance, byDistance);
    }
    public ParticleBuilder receivers(int horizontal, int vertical) {
        return receivers(horizontal, vertical, horizontal);
    }
    public ParticleBuilder receivers(int horizontal, int vertical, boolean byDistance) {
        return nearby(horizontal, vertical, horizontal, byDistance, false);
    }
    public ParticleBuilder receivers(int x, int y, int z) { return nearby(x, y, z, false, false); }

    private ParticleBuilder nearby(int x, int y, int z, boolean radial, boolean sphere) {
        if (x < 0 || y < 0 || z < 0) throw new IllegalArgumentException("Negative particle radius");
        List<Player> found = new ArrayList<>();
        for (Player player : world().getPlayers()) {
            Location at = player.getLocation();
            double dx = at.getX() - location.getX(), dy = at.getY() - location.getY();
            double dz = at.getZ() - location.getZ();
            if (Math.abs(dx) > x || Math.abs(dy) > y || Math.abs(dz) > z) continue;
            if (radial && dx * dx + dz * dz + (sphere ? dy * dy : 0) > (double) x * x) continue;
            found.add(player);
        }
        return receivers(found);
    }

    public Player source() { return source; }
    public ParticleBuilder source(Player player) { source = player; return this; }
    public Location location() { return location == null ? null : location.clone(); }
    public ParticleBuilder location(Location at) { location = at == null ? null : at.clone(); return this; }
    public ParticleBuilder location(World world, double x, double y, double z) {
        location = new Location(world, x, y, z);
        return this;
    }

    public int count() { return count; }
    public ParticleBuilder count(int value) { count = value; return this; }
    public double offsetX() { return offsetX; }
    public double offsetY() { return offsetY; }
    public double offsetZ() { return offsetZ; }
    public ParticleBuilder offset(double x, double y, double z) {
        offsetX = x;
        offsetY = y;
        offsetZ = z;
        return this;
    }
    public double extra() { return extra; }
    public ParticleBuilder extra(double value) { extra = value; return this; }
    @SuppressWarnings("unchecked")
    public <T> T data() { return (T) data; }
    public <T> ParticleBuilder data(T value) { data = value; return this; }
    public boolean force() { return force; }
    public ParticleBuilder force(boolean enabled) { force = enabled; return this; }

    public ParticleBuilder color(Color color) { return color(color, 1); }
    public ParticleBuilder color(Color color, float value) {
        Objects.requireNonNull(color, "color");
        return switch (particle) {
            case DUST -> data(new Particle.DustOptions(color, value));
            case EFFECT, INSTANT_EFFECT -> data(new Particle.Spell(color, value));
            case ENTITY_EFFECT, FLASH, TINTED_LEAVES -> data(color);
            default -> throw new IllegalStateException("Color unavailable for " + particle);
        };
    }
    public ParticleBuilder color(int red, int green, int blue) { return color(Color.fromRGB(red, green, blue)); }
    public ParticleBuilder color(int rgb) { return color(Color.fromRGB(rgb)); }
    public ParticleBuilder color(int alpha, int red, int green, int blue) {
        return color(Color.fromARGB(alpha, red, green, blue));
    }
    public ParticleBuilder colorTransition(Color from, Color to) { return colorTransition(from, to, 1); }
    public ParticleBuilder colorTransition(int r1, int g1, int b1, int r2, int g2, int b2) {
        return colorTransition(Color.fromRGB(r1, g1, b1), Color.fromRGB(r2, g2, b2));
    }
    public ParticleBuilder colorTransition(int first, int second) {
        return colorTransition(Color.fromRGB(first), Color.fromRGB(second));
    }
    public ParticleBuilder colorTransition(Color from, Color to, float size) {
        if (particle != Particle.DUST_COLOR_TRANSITION) throw new IllegalArgumentException("Expected DUST_COLOR_TRANSITION");
        return data(new Particle.DustTransition(Objects.requireNonNull(from), Objects.requireNonNull(to), size));
    }

    @Override public ParticleBuilder clone() {
        try {
            ParticleBuilder copy = (ParticleBuilder) super.clone();
            copy.location = location();
            if (data instanceof org.bukkit.inventory.ItemStack item) copy.data = item.clone();
            return copy;
        } catch (CloneNotSupportedException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
