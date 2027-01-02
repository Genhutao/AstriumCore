package com.mcchajian.rt.entity;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.UUID;

/** Independent byte-order fixtures matching native Add Entity UUIDs. */
public final class WireEntityUuidSelfTest {
    private static final WireEntityUuid[] FAMILIES = WireEntityUuid.values();

    private static void require(boolean condition, UUID id) {
        if (!condition) throw new AssertionError(id);
    }

    private static UUID expected(WireEntityUuid family, int id) {
        ByteBuffer b = ByteBuffer.allocate(16);
        if (family == WireEntityUuid.MOB || family == WireEntityUuid.END_CRYSTAL || family == WireEntityUuid.FIREBALL
                || family == WireEntityUuid.FIREWORK_ROCKET || family == WireEntityUuid.ITEM_FRAME
                || family == WireEntityUuid.FISHING_BOBBER) {
            String prefix = family == WireEntityUuid.MOB ? "MCMOBS" :
                    family == WireEntityUuid.END_CRYSTAL ? "MCCRYS" :
                    family == WireEntityUuid.ITEM_FRAME ? "MCFRAM" :
                    family == WireEntityUuid.FIREWORK_ROCKET ? "MCROCK" :
                    family == WireEntityUuid.FISHING_BOBBER ? "MCFISH" : "MCFIRE";
            b.put(prefix.getBytes(StandardCharsets.US_ASCII));
            b.put((byte) (0x40 | (id >>> 24 & 15))).put((byte) (id >>> 16));
            b.put((byte) (0x80 | (id >>> 8 & 63))).put((byte) id);
            b.put("mobs".getBytes(StandardCharsets.US_ASCII));
            b.put((byte) ((id >>> 24 & 240) | (id >>> 14 & 3))).put((byte) 1);
        } else {
            b.put((family == WireEntityUuid.ITEM ? "MCIT" : "MCXP").getBytes(StandardCharsets.US_ASCII));
            b.putInt(id);
            b.put(6, (byte) ((b.get(6) & 15) | 0x30));
            b.put((byte) 0x80).putInt(id).put((byte) 'I').put((byte) 'T').put((byte) 'E');
        }
        return new UUID(b.getLong(0), b.getLong(8));
    }

    private static void verify(int id) {
        for (WireEntityUuid family : FAMILIES) {
            UUID uid = family.encode(id);
            long hi = uid.getMostSignificantBits(), lo = uid.getLeastSignificantBits();
            require(uid.equals(expected(family, id)), uid);
            for (var decoder : FAMILIES) {
                require(decoder.decode(uid) == (decoder == family ? id : 0), uid);
                require(decoder.decode(new UUID(hi ^ 0x1000, lo)) == 0, uid);
                require(decoder.decode(new UUID(hi, lo ^ 0x4000000000000000L)) == 0, uid);
                require(decoder.decode(new UUID(hi, lo ^ 1)) == 0, uid);
            }
        }
    }

    public static void main(String[] args) {
        for (var family : FAMILIES) {
            require(family.decode(null) == 0, null);
            require(family.decode(family.encode(0)) == 0, family.encode(0));
            require(family.decode(family.encode(-1)) == 0, family.encode(-1));
        }
        for (int id : new int[]{1, 127, 128, 0xfff, 0x1000, 0x3fff, 0x4000, 0x7fff, 0x8000, 0xffff,
                0x10000, 0x01000000, 0x0fffffff, 0x10000000, 0x1fff0001, 0x40000000, 0x7ffffffe,
                Integer.MAX_VALUE}) verify(id);
        Random random = new Random(774);
        for (int i = 0; i < 100_000; i++) verify(1 + random.nextInt(Integer.MAX_VALUE));
        System.out.println("PASS crystal, item, mob and orb wire UUIDs, high bits, cross-family and malformed inputs");
    }
}
