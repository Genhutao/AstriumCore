import java.nio.file.Path;
import net.minecraftforge.srgutils.IMappingFile;

// Local-input equivalent of the official DownloadMojmaps --sanitize processor's final two calls.
final class PrepareCachedMappings {
    public static void main(String[] args) throws Exception {
        IMappingFile.load(Path.of(args[0]).toFile())
            .write(Path.of(args[1]), IMappingFile.Format.TSRG, false);
    }
}
