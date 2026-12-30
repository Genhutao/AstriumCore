import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPOutputStream;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.PackOutput;
import net.minecraft.data.info.BlockListReport;
import net.minecraft.data.info.PacketReport;
import net.minecraft.data.info.RegistryDumpReport;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;

// Use the stock data providers directly. Consume their bytes in memory,
// so the local harness only needs three reports and no data-generator cache.
final class Protocol778Reports {
    private static final PrintStream OUTPUT = System.out;

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        int protocol = args.length == 0 ? 778 : Integer.parseInt(args[0]);
        if (protocol < 775 || protocol > 778 || SharedConstants.getProtocolVersion() != protocol ||
            Runtime.version().feature() != 25) {
            throw new IllegalStateException("requires the matching 26.x server and JDK 25");
        }
        Bootstrap.bootStrap();
        var output = new PackOutput(Path.of("reports"));
        CachedOutput sink = (path, bytes, hash) -> {
            var encoded = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(encoded)) {
                gzip.write(bytes);
            }
            OUTPUT.println("REPORT " + path.getFileName() + " " +
                    Base64.getEncoder().encodeToString(encoded.toByteArray()));
        };
        new PacketReport(output).run(sink).join();
        new RegistryDumpReport(output).run(sink).join();
        var lookup = (HolderLookup.Provider) VanillaRegistries.class
                .getMethod(protocol >= 777 ? "createWorldLookup" : "createLookup").invoke(null);
        new BlockListReport(output, CompletableFuture.completedFuture(lookup))
                .run(sink).join();
    }
}
