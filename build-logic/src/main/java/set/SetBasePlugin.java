package set;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import javax.inject.Inject;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.initialization.Settings;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.jvm.toolchain.JavaToolchainResolverRegistry;
import org.gradle.jvm.toolchain.JvmToolchainManagement;

/**
 * set.base: the settings plugin every project's settings.gradle applies. It reads the set the build resolves, checks
 * the JDK against the set's platform, and gives every project an extension named {@code set} (set.jar, set.third,
 * set.since, set.platform) and a task setVerify, which every compile depends on and which re-hashes each Store file
 * the build was handed against set.json. It also lets Gradle download a toolchain the machine lacks from the JDK builds
 * the platform names ({@link SetJdkResolver}).
 */
public abstract class SetBasePlugin implements Plugin<Settings> {
    private static final Logger LOG = Logging.getLogger(SetBasePlugin.class);

    @Inject
    protected abstract JavaToolchainResolverRegistry getToolchainResolverRegistry();

    @Override
    public void apply(Settings settings) {
        Map<String, String> properties = new LinkedHashMap<>();
        settings.getProviders().gradlePropertiesPrefixedBy("set.").get().forEach(properties::put);
        SetFile set;
        try {
            set = SetFile.locate(settings.getSettingsDir(), properties, settings.getGradle().getGradleUserHomeDir());
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new GradleException(e.getMessage(), e);
        }
        checkJdk(set, "true".equals(properties.get("set.exact")));
        StringBuilder said = new StringBuilder("set " + set.shortRevision());
        set.standIns.forEach((name, file) -> said.append("; ").append(name).append(" from ").append(file)
                .append(" (stand-in)"));
        LOG.lifecycle(said.toString());
        settings.getExtensions().add("set", new SetSettings(set));
        SetJdkResolver.use(set.platform());
        settings.getPlugins().apply("jvm-toolchain-management");
        getToolchainResolverRegistry().register(SetJdkResolver.class);
        settings.getToolchainManagement().getExtensions().configure(JvmToolchainManagement.class, jvm ->
                jvm.getJavaRepositories().repository("set", repository ->
                        repository.getResolverClass().set(SetJdkResolver.class)));
        settings.getGradle().beforeProject(project -> {
            SetExtension extension = project.getExtensions().create("set", SetExtension.class, project, set);
            var verify = project.getTasks().register("setVerify", SetVerify.class, task -> {
                task.setDescription("Re-hashes each file this project took from the Store against set.json.");
                task.getFiles().set(project.provider(extension::verified));
                task.getThird().set(project.provider(extension::thirdFiles));
            });
            project.getTasks().withType(JavaCompile.class).configureEach(compile -> compile.dependsOn(verify));
            project.afterEvaluate(evaluated -> checkVersion(evaluated.getPath(), evaluated.getVersion()));
        });
    }

    /** A version the shared public artifact globs can tell from the sources and mcp JARs: a digit first, not s or p last. */
    private static final Pattern VERSION = Pattern.compile("\\d.*[^sp]");

    /**
     * Fails the build when a project's version cannot be matched by the shared artifact globs
     * ({@code name-[0-9]*[!sp].jar}). A project that sets no version (Gradle's "unspecified") builds no versioned
     * artifact and is passed.
     */
    static void checkVersion(String path, Object version) {
        String text = String.valueOf(version);
        if ("unspecified".equals(text) || VERSION.matcher(text).matches()) {
            return;
        }
        throw new GradleException("Project " + path + " has version '" + text + "': versions must start with a digit"
                + " and not end in s or p, because the shared public artifact globs are name-[0-9]*[!sp].jar beside"
                + " -sources.jar and -mcp.jar.");
    }

    @SuppressWarnings("unchecked")
    private static void checkJdk(SetFile set, boolean exact) {
        Object java = set.platform().get("java");
        if (java == null) {
            return;
        }
        int major = Runtime.version().feature();
        if (major != ((Number) java).intValue()) {
            throw new GradleException("Run Gradle on JDK " + java + ", as set " + set.shortRevision()
                    + "'s platform says; this is JDK " + major + ".");
        }
        Object jdks = set.platform().get("jdk");
        Object entry = jdks instanceof Map ? ((Map<String, Object>) jdks).get(String.valueOf(java)) : null;
        String build = entry instanceof Map ? String.valueOf(((Map<String, Object>) entry).get("build")) : null;
        String running = System.getProperty("java.runtime.version", "");
        if (build != null && !running.equals(build) && !running.startsWith(build + "-")) {
            String text = "set " + set.shortRevision() + " builds on JDK " + build + "; this is " + running;
            if (exact) {
                throw new GradleException(text + " (-Pset.exact=true asks for that build exactly).");
            }
            LOG.lifecycle(text);
        }
    }

    /** What settings.gradle sees as {@code set}: the revision and the platform, for the plugin versions. */
    public static class SetSettings {
        private final SetFile set;

        SetSettings(SetFile set) {
            this.set = set;
        }

        public String getRevision() {
            return set.revision;
        }

        public Map<String, Object> getPlatform() {
            return set.platform();
        }
    }
}
