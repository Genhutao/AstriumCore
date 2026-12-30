import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;

/** The first digest is computed independently on paper-api as well as the runtime. */
@SuppressWarnings({"removal", "deprecation"})
public final class EntityParity {
    private static MessageDigest digest;
    private static void add(String line) {
        digest.update(line.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 10);
    }

    private static void check(boolean ok, Object name) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) throws Exception {
        digest = MessageDigest.getInstance("SHA-256");
        int living = 0, registered = 0;
        for (EntityType t : EntityType.values()) {
            Class<?> type = t.getEntityClass();
            check(t.isAlive() == (type != null && LivingEntity.class.isAssignableFrom(type)), t);
            if (t.isAlive()) living++;
            add(t.name() + " " + t.ordinal() + " " + t.getName() + " " + type + " "
                    + t.getTypeId() + " " + t.isAlive() + " " + t.isSpawnable());
            if (t == EntityType.UNKNOWN) continue;
            check(EntityType.fromName(t.getName().toUpperCase(Locale.ROOT)) == t, t);
            check(t.getKey().toString().equals("minecraft:" + t.getName()), t);
            if (t.getTypeId() > 0) check(EntityType.fromId(t.getTypeId()) == t, t);
            registered++;
        }
        for (int i = -2; i < 500; i++) add(i + " " + EntityType.fromId(i));
        check(registered == 157 && living == 92, registered);
        System.out.println("types " + registered + " living " + living + " "
                + HexFormat.of().formatHex(digest.digest()));
        if (args.length == 0) return;
        int defaults = 0, cells = 0;
        for (EntityType type : EntityType.values()) {
            if (type != EntityType.UNKNOWN) check(type.translationKey().equals("entity.minecraft." + type.getName()), type);
            if (!type.hasDefaultAttributes()) {
                try { type.getDefaultAttributes(); throw new AssertionError(type); }
                catch (IllegalArgumentException expected) { continue; }
            }
            defaults++;
            var attrs = type.getDefaultAttributes();
            for (Attribute key : Attribute.values()) {
                var value = attrs.getAttribute(key);
                if (value == null) continue;
                check(value.getAttribute() == key, key);
                check(Double.isFinite(value.getValue()) && value.getBaseValue() == value.getValue(), type);
                check(value.getModifiers().isEmpty(), type);
                try { value.setBaseValue(1); throw new AssertionError(type); }
                catch (UnsupportedOperationException expected) { /* supplier must stay immutable */ }
                cells++;
            }
        }
        check(defaults == 92 && cells == 2040, cells);
        var zombie = EntityType.ZOMBIE.getDefaultAttributes();
        check(zombie.getAttribute(Attribute.ATTACK_DAMAGE).getBaseValue() == 3, "zombie attack");
        check(zombie.getAttribute(Attribute.ATTACK_DAMAGE).getDefaultValue() == 2, "fallback");
        check(EntityType.COW.getDefaultAttributes().getAttribute(Attribute.MAX_HEALTH).getValue() == 10, "cow");
        check(Attribute.MAX_HEALTH.getSentiment() == Attribute.Sentiment.POSITIVE, "health");
        check(Attribute.FALL_DAMAGE_MULTIPLIER.getSentiment() == Attribute.Sentiment.NEGATIVE, "fall damage");
        System.out.println("PASS defaults=" + defaults + " values=" + cells);
    }
}
