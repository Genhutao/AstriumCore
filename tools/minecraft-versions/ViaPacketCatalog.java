// Invoked in Java source-file mode against the checked, local ViaProxy artifact.
// Query the enums rather than preserving a handwritten packet-id matrix.
import com.viaversion.viaversion.api.protocol.packet.PacketType;
import java.util.Collections;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

final class ViaPacketCatalog {
    public static void main(String[] args) throws Exception {
        var packets = Pattern.compile("com/viaversion/viaversion/protocols/[^/]+/packet/"
                + "(Clientbound|Serverbound)(Configuration)?Packets([0-9_]+)\\.class");
        try (var jar = new JarFile(args[0])) {
            for (var entry : Collections.list(jar.entries())) {
                var match = packets.matcher(entry.getName());
                if (!match.matches()) continue;
                Class<?> type = Class.forName(entry.getName().replace('/', '.').replace(".class", ""));
                var names = new StringBuilder();
                for (Object value : type.getEnumConstants()) {
                    PacketType packet = (PacketType) value;
                    names.append('\t').append(packet.getName()).append('=').append(packet.getId());
                }
                System.out.println(match.group(1) + "\t"
                        + (match.group(2) == null ? "play" : "config") + "\t"
                        + match.group(3).replace('_', '.') + names);
            }
        }
    }
}
