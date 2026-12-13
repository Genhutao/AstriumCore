package fixture.echo;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class EchoBytes {
    static final String CHANNEL = "astrium:echo_fixture";
    static final String REGISTER = "minecraft:register";
    static final String PLAYER = "AstriumEcho";
    static final HexFormat HEX = HexFormat.of();

    static byte[] challenge() {
        return HEX.parseHex("004153545249554dff0001027f80feff000a0d00ff");
    }

    static String describe(byte[] bytes) {
        try {
            return "len=" + bytes.length + " hex=" + HEX.formatHex(bytes)
                    + " sha256=" + HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private EchoBytes() {}
}
