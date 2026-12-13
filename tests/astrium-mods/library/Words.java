package fixtures.library;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public final class Words {
    public static String read() {
        try (InputStream input = Words.class.getClassLoader().getResourceAsStream("astrium-fixture.txt")) {
            if (input == null) {
                throw new AssertionError("nested library resource missing");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
