package set;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import javax.inject.Inject;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;

/**
 * The {@code set} extension of every project: a sibling's file as the set names it, a third-party file, a floor,
 * the platform, and for a Mixin build the merged member mappings. A sibling comes from the Store by its SHA-256, or from a stand-in folder or JAR the person gave;
 * every Store file handed out is re-hashed by setVerify before any compile.
 */
public class SetExtension {
    private final Project project;
    private final SetFile set;
    private final Map<File, String> verified = new LinkedHashMap<>();
    private final Map<String, String[]> thirdFiles = new LinkedHashMap<>();  // notation -> {sha256, what}
    private final Set<String> thirdRepositories = new HashSet<>();
    private Provider<RegularFile> mixinMappings;

    @Inject
    public SetExtension(Project project, SetFile set) {
        this.project = project;
        this.set = set;
    }

    /** The project's main artifact (mod). */
    public FileCollection jar(String name) {
        return jar(name, "mod");
    }

    /** One artifact of a sibling: from its stand-in when there is one, else from the Store at its SHA-256. */
    public FileCollection jar(String name, String artifact) {
        Map<String, Object> item = set.artifact(name, artifact);
        File standIn = set.standIns.get(name);
        if (standIn != null) {
            return project.files(fromStandIn(name, artifact, standIn, String.valueOf(item.get("glob"))));
        }
        return project.files(fromStore(name + " " + artifact, String.valueOf(item.get("sha256")),
                String.valueOf(item.get("file"))));
    }

    /**
     * A third-party entry: module notation for a coordinate (published metadata keeps it), a Store file for a URL. A
     * coordinate's repository is declared for that module alone, and setVerify checks each of its recorded files (kind
     * runtime: the module's JAR; any other kind: the JAR of that classifier) against its SHA-256 before any compile.
     */
    @SuppressWarnings("unchecked")
    public Object third(String name) {
        Map<String, Object> third = thirdEntry(name);
        if (third.get("module") != null) {
            String module = String.valueOf(third.get("module"));
            declareRepository(name, module, third.get("repository"));
            if (third.get("files") instanceof Map) {
                ((Map<String, Object>) third.get("files")).forEach((kind, sha256) -> thirdFiles.put(
                        "runtime".equals(kind) ? module + "@jar" : module + ":" + kind + "@jar",
                        new String[] {String.valueOf(sha256), "third entry " + name + " (" + kind + ")"}));
            }
            return module;
        }
        return project.files(fromStore(name, String.valueOf(third.get("sha256")), String.valueOf(third.get("file"))));
    }

    /** A third-party entry as the set records it: module, repository, files (kind to SHA-256), licence, mod_id. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> thirdEntry(String name) {
        Object entry = set.table("third").get(name);
        if (!(entry instanceof Map)) {
            throw new GradleException("set " + set.shortRevision() + " has no third entry " + name
                    + " (it has: " + set.table("third").keySet() + ")");
        }
        return java.util.Collections.unmodifiableMap((Map<String, Object>) entry);
    }

    /** The version of a third-party entry's module (group:artifact:version). */
    public String thirdVersion(String name) {
        String[] parts = String.valueOf(thirdEntry(name).get("module")).split(":");
        if (parts.length != 3) {
            throw new GradleException("third entry " + name + " names no module version");
        }
        return parts[2];
    }

    /** The consumer's own floor for a sibling: fails when the set's line is older than the version given. */
    public void since(String name, String version) {
        Object have = set.line(name).get("version");
        if (have != null && compare(String.valueOf(have), version) < 0) {
            throw new GradleException(project.getPath() + " needs " + name + " " + version + " or newer; set "
                    + set.shortRevision() + " names " + have);
        }
    }

    public Map<String, Object> platform() {
        return set.platform();
    }

    /**
     * For a Mixin build with CleanMix: has compileJava merge the shadow and overwrite member mappings into
     * build/generated/mixin/mcp2srg.tsrg, and returns that file for the reobf task's map
     * ({@code reobfJar { map.setFrom(set.mixinMappings()) }}). The first call configures the compile.
     */
    public Provider<RegularFile> mixinMappings() {
        if (mixinMappings == null) {
            mixinMappings = MixinMappings.configure(project);
        }
        return mixinMappings;
    }

    /** Platform keys that are build inputs, not the runtime platform: the logic id and the plugin repositories. */
    private static final java.util.Set<String> BUILD_ONLY_PLATFORM_KEYS = java.util.Set.of("logic", "plugin_repositories");

    /**
     * The SHA-256 of the whole platform section, with its keys sorted: one value that changes when any platform value
     * does, including the logic id and the plugin repositories. A jar manifest wants getRuntimePlatformDigest instead.
     */
    public String getPlatformDigest() {
        return digest(set.platform());
    }

    /**
     * The SHA-256 of the runtime platform: the platform section without the build-only keys ({@code logic} and
     * {@code plugin_repositories}), so it keeps java, jdk, gradle, cleanroom, cleanroomgradle and any other runtime
     * key. It does not change when the set moves only its logic or plugin repositories, which makes it the value to
     * embed in a manifest ({@code set.runtimePlatformDigest}).
     */
    public String getRuntimePlatformDigest() {
        Map<String, Object> runtime = new java.util.TreeMap<>(set.platform());
        runtime.keySet().removeAll(BUILD_ONLY_PLATFORM_KEYS);
        return digest(runtime);
    }

    private static String digest(Map<String, Object> platform) {
        StringBuilder canonical = new StringBuilder();
        canonical(platform, canonical);
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void canonical(Object value, StringBuilder out) {
        if (value instanceof Map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : new java.util.TreeMap<>((Map<String, Object>) value).entrySet()) {
                out.append(first ? "" : ",").append(SetCleanroomPlugin.quote(e.getKey())).append(':');
                canonical(e.getValue(), out);
                first = false;
            }
            out.append('}');
        } else if (value instanceof List) {
            out.append('[');
            for (int i = 0; i < ((List<Object>) value).size(); i++) {
                out.append(i == 0 ? "" : ",");
                canonical(((List<Object>) value).get(i), out);
            }
            out.append(']');
        } else if (value instanceof String) {
            out.append(SetCleanroomPlugin.quote((String) value));
        } else {
            out.append(value);
        }
    }

    public String getRevision() {
        return set.revision;
    }

    Map<File, String> verified() {
        return verified;
    }

    /** Each recorded file of the third entries this project took, resolved, with "sha256 what" (setVerify reads it). */
    Map<File, String> thirdFiles() {
        Map<File, String> files = new LinkedHashMap<>();
        thirdFiles.forEach((notation, expected) -> {
            Configuration one = project.getConfigurations().detachedConfiguration(
                    project.getDependencies().create(notation));
            one.setTransitive(false);
            files.put(one.getSingleFile(), expected[0] + " " + expected[1]);
        });
        return files;
    }

    private void declareRepository(String name, String module, Object repository) {
        if (repository == null || !thirdRepositories.add(name)) {
            return;
        }
        String[] parts = module.split(":");
        project.getRepositories().maven(maven -> {
            maven.setName("set third " + name);
            maven.setUrl(String.valueOf(repository));
            maven.content(content -> content.includeModule(parts[0], parts[1]));
        });
    }

    private File fromStore(String what, String sha256, String file) {
        File kept = set.store == null ? null : new File(new File(new File(set.store, "files"), sha256), file);
        if (kept == null || !kept.isFile()) {
            kept = fromMirror(what, sha256, file, kept == null ? "no Store" : "the Store has no " + file);
        }
        verified.put(kept, sha256);
        return kept;
    }

    /** The file from the mirror's {@code files/<sha256>/<file>}, downloaded once into the Gradle user home and checked. */
    private File fromMirror(String what, String sha256, String file, String why) {
        File kept = new File(new File(set.files, sha256), file);
        if (kept.isFile() && SetVerify.sha256(kept).equals(sha256)) {
            return kept;
        }
        String short12 = sha256.substring(0, 12);
        if (set.mirror == null) {
            throw new GradleException(why + " for " + what + " (" + short12 + ") and there is no mirror: run wb "
                    + "work sync, or pass -Pset.with.<project>=<its build>");
        }
        String url = set.mirror + (set.mirror.endsWith("/") ? "" : "/") + "files/" + sha256 + "/" + file;
        try {
            Files.createDirectories(kept.getParentFile().toPath());
            Path part = Files.createTempFile(kept.getParentFile().toPath(), file, ".part");
            try (InputStream in = URI.create(url).toURL().openStream()) {
                Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            String actual = SetVerify.sha256(part.toFile());
            if (!actual.equals(sha256)) {
                Files.deleteIfExists(part);
                throw new GradleException(url + " is " + actual + ", not the " + sha256 + " the set names for " + what);
            }
            Files.move(part, kept.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new GradleException(why + " for " + what + " (" + short12 + "), and " + url + " cannot be read ("
                    + e + "): run wb work sync, or pass -Pset.with.<project>=<its build>", e);
        }
        project.getLogger().lifecycle(what + " from " + url);
        return kept;
    }

    private File fromStandIn(String name, String artifact, File standIn, String glob) {
        if (standIn.isFile()) {
            project.getLogger().lifecycle(name + " " + artifact + " from " + standIn + " (stand-in)");
            return standIn;
        }
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
        Path root = standIn.toPath();
        List<Path> matched = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> matcher.matches(root.relativize(p)) || matcher.matches(
                            Path.of(root.relativize(p).toString().replace('\\', '/'))))
                    .forEach(matched::add);
        } catch (java.io.IOException e) {
            throw new GradleException("cannot search " + standIn + ": " + e.getMessage(), e);
        }
        if (matched.isEmpty()) {
            throw new GradleException(name + " " + artifact + ": nothing in the stand-in " + standIn + " matches "
                    + glob + ": run ./gradlew build in " + standIn);
        }
        if (matched.size() > 1) {
            throw new GradleException(name + " " + artifact + ": " + matched.size() + " files in the stand-in match "
                    + glob + ": " + matched.stream().map(Path::toString).collect(Collectors.joining(", ")));
        }
        File file = matched.get(0).toFile();
        long minutes = Math.max(0, (System.currentTimeMillis() - file.lastModified()) / 60000);
        project.getLogger().lifecycle(name + " " + artifact + " from " + file + " (stand-in, built " + minutes
                + " min ago)");
        return file;
    }

    static int compare(String a, String b) {
        String[] x = a.split("[.-]");
        String[] y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0";
            String q = i < y.length ? y[i] : "0";
            int c = p.matches("\\d+") && q.matches("\\d+") ? Long.compare(Long.parseLong(p), Long.parseLong(q))
                    : p.compareTo(q);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }
}
