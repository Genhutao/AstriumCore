package astrium;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.StringJoiner;

/** Minecraft client mappings and game features available to a loaded addon. */
public enum ClientVersion {
    UNKNOWN("unknown", 0, "", null, null, null, null, new Feature[0]),
    // Mojang client archive pins and lifecycle sites verified by the release audit.
    V1_12_2("1.12.2", 10180113, "0f275bc1547d01fa5f56ba34bdc87d981ee12daf", "bib", "aq", "t", StartAt.RETURN),
    V1_13("1.13", 16033625, "c0b970952cdd279912da384cdbfc0c26e6c6090b", "cfi", "am", "m", StartAt.RETURN),
    V1_13_1("1.13.1", 16088559, "8de235e5ec3a7fce168056ea395d21cbdec18d7c", "cfs", "am", "m", StartAt.RETURN),
    V1_13_2("1.13.2", 16089640, "30bfe37a8db404db11c7edf02cb5165817afb4d9", "cft", "am", "m", StartAt.RETURN),
    V1_14("1.14", 18796546, "7a762a59345c13af7d87111207a93f5a8607f6c0", "cvi", "av", "n", StartAt.RETURN),
    V1_14_1("1.14.1", 18814947, "55ba86ddcbc3579397f41910463ffd4056e1e523", "cvk", "au", "m", StartAt.RETURN),
    V1_14_2("1.14.2", 18794327, "ca6c5a139045967229975c0c0b7f93e78b4314c2", "cvk", "au", "m", StartAt.RETURN),
    V1_14_3("1.14.3", 18813147, "af100b34ec7ef2b8b9cf7775b544d21d690dddec", "cvo", "au", "m", StartAt.RETURN),
    V1_14_4("1.14.4", 25191691, "8c325a0c5bd674dd747d6ebaa4c791fd363ad8a9", "cyc", "au", "m", StartAt.RETURN),
    V1_15("1.15", 15517346, "7b07fd09d1e3aae1bc7a1304fedc73bfe5d81800", "dbl", "b", "n", StartAt.ENTRY),
    V1_15_1("1.15.1", 15518397, "8b11614bea9293592a947ea8f4fd72981ea66677", "dbl", "b", "n", StartAt.ENTRY),
    V1_15_2("1.15.2", 15531492, "e3f78cd16f9eb9a52307ed96ebec64241cc5b32d", "dbn", "d", "p", StartAt.ENTRY),
    V1_16("1.16", 17492200, "228fdf45541c4c2fe8aec4f20e880cb8fcd46621", "dlx", "e", "q", StartAt.ENTRY),
    V1_16_1("1.16.1", 17492432, "c9abbe8ee4fa490751ca70635340b7cf00db83ff", "dlx", "e", "q", StartAt.ENTRY),
    V1_16_2("1.16.2", 17505439, "653e97a2d1d76f87653f02242d243cdee48a5144", "djw", "e", "q", StartAt.ENTRY),
    V1_16_3("1.16.3", 17505781, "1321521b2caf934f7fc9665aab7e059a7b2bfcdf", "djw", "e", "q", StartAt.ENTRY),
    V1_16_4("1.16.4", 17546582, "1952d94a0784e7abda230aae6a1e8fc0522dba99", "djz", "e", "q", StartAt.ENTRY),
    V1_16_5("1.16.5", 17547153, "37fd3c903861eeff3bc24b71eed48f828b5269c8", "djz", "e", "q", StartAt.ENTRY),
    V1_17("1.17", 19536133, "1cf89c77ed5e72401b869f66410934804f3d6f52", "dvo", "e", "q", StartAt.ENTRY),
    V1_17_1("1.17.1", 19546842, "8d9b65467c7913fcf6f5b2e729d44a1e00fde150", "dvp", "e", "q", StartAt.ENTRY),
    V1_18("1.18", 20038427, "d49eb6caed53d23927648c97451503442f9e26fd", "dxo", "e", "q", StartAt.ENTRY),
    V1_18_1("1.18.1", 20042090, "7e46fb47609401970e2818989fa584fd467cd036", "dxo", "e", "q", StartAt.ENTRY),
    V1_18_2("1.18.2", 20259661, "2e9a3e3107cca00d6bc9c97bf7d149cae163ef21", "dyr", "e", "q", StartAt.ENTRY),
    V1_19("1.19", 21462385, "c0898ec7c6a5a2eaa317770203a1554260699994", "eev", "e", "q", StartAt.ENTRY),
    V1_19_1("1.19.1", 21643604, "90d438c3e432add8848a9f9f368ce5a52f6bc4a7", "efu", "e", "q", StartAt.ENTRY),
    V1_19_2("1.19.2", 21644740, "055b30d860ead928cba3849ba920c88b6950b654", "efu", "e", "q", StartAt.ENTRY),
    V1_19_3("1.19.3", 22704188, "977727ec9ab8b4631e5c12839f064092f17663f8", "ejf", "e", "s", StartAt.ENTRY),
    V1_19_4("1.19.4", 23476620, "958928a560c9167687bea0cefeb7375da1e552a8", "emh", "e", "s", StartAt.ENTRY),
    V1_20("1.20", 23028278, "e575a48efda46cf88111ba05b624ef90c520eef1", "enn", "e", "s", StartAt.ENTRY),
    V1_20_1("1.20.1", 23028853, "0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838", "enn", "e", "s", StartAt.ENTRY),
    V1_20_2("1.20.2", 23186213, "82d1974e75fc984c5ed4b038e764e50958ac61a0", "eqv", "f", "t", StartAt.ENTRY),
    V1_20_3("1.20.3", 24445920, "b178a327a96f2cf1c9f98a45e5588d654a3e4369", "evi", "f", "s", StartAt.ENTRY),
    V1_20_4("1.20.4", 24445539, "fd19469fed4a4b4c15b2d5133985f0e3e7816a8a", "evi", "f", "s", StartAt.ENTRY),
    V1_20_5("1.20.5", 26565623, "c6b92b2374a629f20802bb284f98a4ee790e950a", "ffg", "f", "t", StartAt.ENTRY),
    V1_20_6("1.20.6", 26565641, "05b6f1c6b46a29d6ea82b4e0d42190e42402030f", "ffh", "f", "t", StartAt.ENTRY),
    V1_21("1.21", 26836080, "0e9a07b9bb3390602f977073aa12884a4ce12431", "fgo", "f", "t", StartAt.ENTRY),
    V1_21_1("1.21.1", 26836906, "30c73b1c5da787909b2f73340419fdf13b9def88", "fgo", "f", "t", StartAt.ENTRY),
    V1_21_2("1.21.2", 27842947, "c7ac2d0d86f4ca416cab9064ff8a281852ad0c7b", "fmf", "f", "t", StartAt.ENTRY),
    V1_21_3("1.21.3", 27844259, "6f67d19b4467240639cb2c368ffd4b94ba889705", "fmg", "f", "t", StartAt.ENTRY),
    V1_21_4("1.21.4", 28335587, "a7e5a6024bfd3cd614625aa05629adf760020304", "flk", "f", "t", StartAt.ENTRY),
    V1_21_5("1.21.5", 28984409, "b88808bbb3da8d9f453694b5d8f74a3396f1a533", "fqq", "f", "t", StartAt.ENTRY),
    V1_21_6("1.21.6", 29516555, "740a125b83dd3447feaa3c5e891ead7fbb21ae28", "fud", "f", "t", StartAt.ENTRY),
    V1_21_7("1.21.7", 29522178, "a2db1ea98c37b2d00c83f6867fb8bb581a593e07", "fud", "f", "t", StartAt.ENTRY),
    V1_21_8("1.21.8", 29525242, "a19d9badbea944a4369fd0059e53bf7286597576", "fue", "f", "t", StartAt.ENTRY),
    V1_21_9("1.21.9", 30591861, "ce92fd8d1b2460c41ceda07ae7b3fe863a80d045", "fzz", "j", "x", StartAt.ENTRY),
    V1_21_10("1.21.10", 30592168, "d3bdf582a7fa723ce199f3665588dcfe6bf9aca8", "fzz", "j", "x", StartAt.ENTRY),
    V1_21_11("1.21.11", 31152600, "ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd", "gfj", "j", "x", StartAt.ENTRY,
            Feature.CLIENT_START, Feature.CLIENT_TICK, Feature.CONNECTION_EVENTS, Feature.CUSTOM_PAYLOAD,
            Feature.KEY_INPUT, Feature.HUD),
    V26_1("26.1", 38113398, "191771837687b766537a8c4607cb6fad79c533a1"),
    V26_1_1("26.1.1", 38113231, "377031a9e733ba8ab4d355959a8f6fb8eb707556"),
    V26_1_2("26.1.2", 38113927, "4e618f09a0c649dde3fdf829df443ce0b8831e65"),
    V26_2("26.2", 39193383, "2dc72797acbc1b63fc16a11c4ac393605f453754"),
    V26_3("26.3", 41483720, "e877b6a07acd633fb3bb475002175cec036e7b87"),
    V26_4("26.4", 42626456, "4c2bf9e253762186ec9d85a4583ace96caa2a82e");

    enum StartAt { ENTRY, RETURN }

    public enum Feature {
        CLIENT_START, CLIENT_TICK, CONNECTION_EVENTS, CUSTOM_PAYLOAD, KEY_INPUT, HUD
    }

    private static final String PROPERTY = "astrium.minecraft.version";
    private static final String MAIN = "net/minecraft/client/main/Main.class";
    private static final Set<Feature> REPORTED = EnumSet.noneOf(Feature.class);
    private static volatile ClientVersion active = UNKNOWN;

    private final String id;
    private final long jarSize;
    private final String jarSha1;
    private final Set<Feature> features;
    final String gameClass;
    final String startMethod;
    final String tickMethod;
    final StartAt startAt;

    ClientVersion(String id, long jarSize, String jarSha1) {
        this(id, jarSize, jarSha1, "net/minecraft/client/Minecraft", "run", "tick", StartAt.ENTRY);
    }

    ClientVersion(String id, long jarSize, String jarSha1,
                  String gameClass, String startMethod, String tickMethod, StartAt startAt) {
        this(id, jarSize, jarSha1, gameClass, startMethod, tickMethod, startAt,
                Feature.CLIENT_START, Feature.CLIENT_TICK);
    }

    ClientVersion(String id, long jarSize, String jarSha1, String gameClass, String startMethod,
                  String tickMethod, StartAt startAt, Feature... features) {
        this.id = id;
        this.jarSize = jarSize;
        this.jarSha1 = jarSha1;
        this.gameClass = gameClass;
        this.startMethod = startMethod;
        this.tickMethod = tickMethod;
        this.startAt = startAt;
        EnumSet<Feature> available = EnumSet.noneOf(Feature.class);
        available.addAll(Arrays.asList(features));
        this.features = Collections.unmodifiableSet(available);
    }

    public String id() {
        return id;
    }

    /** Version set by premain, or {@link #UNKNOWN} when no mappings have been selected. */
    public static ClientVersion current() {
        return active;
    }

    public Set<Feature> features() {
        return features;
    }

    public boolean supports(Feature feature) {
        return features.contains(feature);
    }

    static boolean require(Feature feature) {
        ClientVersion version = current();
        if (version.supports(feature)) {
            return true;
        }
        synchronized (REPORTED) {
            if (REPORTED.add(feature)) {
                System.err.println("[astrium-api] " + feature + " is unavailable on Minecraft " + version.id);
            }
        }
        return false;
    }

    static ClientVersion select(ClassLoader loader) {
        String configured = System.getProperty(PROPERTY);
        ClientVersion requested = UNKNOWN;
        if (configured != null) {
            for (ClientVersion version : values()) {
                if (version != UNKNOWN && version.id.equals(configured.trim())) {
                    requested = version;
                    break;
                }
            }
            if (requested == UNKNOWN) {
                throw new IllegalArgumentException("Unsupported Minecraft client version '" + configured
                        + "'. Supported versions: " + supportedIds());
            }
        }

        ClientVersion detected = detect(loader);
        if (requested != UNKNOWN && detected != UNKNOWN && requested != detected) {
            throw new IllegalArgumentException("Minecraft client JAR is " + detected.id + ", but -D" + PROPERTY
                    + "=" + requested.id + " was requested");
        }
        if (requested == UNKNOWN && detected == UNKNOWN) {
            throw new IllegalArgumentException("Could not identify a supported Minecraft client JAR. "
                    + "For a known custom launch, set -D" + PROPERTY + " to one of: " + supportedIds());
        }
        active = requested == UNKNOWN ? detected : requested;
        return active;
    }

    private static String supportedIds() {
        StringJoiner ids = new StringJoiner(", ");
        for (ClientVersion version : values()) {
            if (version != UNKNOWN) {
                ids.add(version.id);
            }
        }
        return ids.toString();
    }

    private static ClientVersion detect(ClassLoader loader) {
        URL resource = loader.getResource(MAIN);
        if (resource == null || !"jar".equals(resource.getProtocol())) {
            return UNKNOWN;
        }
        try {
            JarURLConnection archive = (JarURLConnection) resource.openConnection();
            URL jar = archive.getJarFileURL();
            if (!"file".equals(jar.getProtocol())) {
                return UNKNOWN;
            }
            Path file = Paths.get(jar.toURI());
            long size = Files.size(file);
            for (ClientVersion version : values()) {
                if (version != UNKNOWN && version.jarSize == size && version.jarSha1.equals(sha1(file))) {
                    return version;
                }
            }
        } catch (IOException | URISyntaxException | IllegalArgumentException e) {
            System.err.println("[astrium-agent] Cannot identify client JAR: " + e);
        }
        return UNKNOWN;
    }

    private static String sha1(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            for (int bytes; (bytes = in.read(buffer)) != -1;) {
                digest.update(buffer, 0, bytes);
            }
        }
        StringBuilder hex = new StringBuilder(40);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value & 0xf0) >>> 4, 16));
            hex.append(Character.forDigit(value & 0x0f, 16));
        }
        return hex.toString();
    }
}
