package set;

import java.net.URI;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.jvm.toolchain.JavaToolchainDownload;
import org.gradle.jvm.toolchain.JavaToolchainRequest;
import org.gradle.jvm.toolchain.JavaToolchainResolver;
import org.gradle.platform.Architecture;
import org.gradle.platform.OperatingSystem;

/**
 * Gives Gradle the JDK build the set's platform names for a toolchain the machine lacks (platform.jdk.&lt;major&gt;.linux
 * or .windows, x86-64 only). Gradle downloads and unpacks it; nothing else is offered, so a request the platform does
 * not cover is left to the other resolvers.
 */
public abstract class SetJdkResolver implements JavaToolchainResolver {
    private static final Map<String, String> URLS = new ConcurrentHashMap<>();  // "<major> <os>" -> URL

    /** Takes the JDK builds of the platform this build resolves. */
    @SuppressWarnings("unchecked")
    static void use(Map<String, Object> platform) {
        Object jdks = platform.get("jdk");
        if (!(jdks instanceof Map)) {
            return;
        }
        ((Map<String, Object>) jdks).forEach((major, entry) -> {
            if (entry instanceof Map) {
                for (String os : new String[] {"linux", "windows"}) {
                    Object build = ((Map<String, Object>) entry).get(os);
                    Object url = build instanceof Map ? ((Map<String, Object>) build).get("url") : null;
                    if (url != null) {
                        URLS.put(major + " " + os, String.valueOf(url));
                    }
                }
            }
        });
    }

    static Optional<String> url(int major, OperatingSystem os, Architecture architecture) {
        if (architecture != Architecture.X86_64) {
            return Optional.empty();
        }
        String name = os == OperatingSystem.LINUX ? "linux" : os == OperatingSystem.WINDOWS ? "windows" : null;
        return name == null ? Optional.empty() : Optional.ofNullable(URLS.get(major + " " + name));
    }

    static Map<String, String> urls() {
        return Collections.unmodifiableMap(URLS);
    }

    @Override
    public Optional<JavaToolchainDownload> resolve(JavaToolchainRequest request) {
        if (!request.getJavaToolchainSpec().getLanguageVersion().isPresent()) {
            return Optional.empty();
        }
        int major = request.getJavaToolchainSpec().getLanguageVersion().get().asInt();
        return url(major, request.getBuildPlatform().getOperatingSystem(), request.getBuildPlatform().getArchitecture())
                .map(url -> JavaToolchainDownload.fromUri(URI.create(url)));
    }
}
