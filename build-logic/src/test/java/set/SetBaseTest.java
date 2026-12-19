package set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.gradle.platform.Architecture;
import org.gradle.platform.OperatingSystem;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * set.base in a real build: a sibling's JAR from the Store, verified before compiling, a changed byte refused with
 * the fix; a stand-in folder in its place, one file only; and the platform's JDK major required. Where the set is (a
 * relative -Pset.dir, a set.pin), a file the Store lacks from the mirror, a third entry's files checked, and the JDK
 * builds offered to Gradle's toolchain download.
 */
class SetBaseTest {
    @TempDir Path base;
    Path project;
    Path setDir;
    Path store;
    String digest;

    static void write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, text.getBytes(StandardCharsets.UTF_8));
    }

    @BeforeEach
    void setUp() throws IOException {
        project = base.resolve("consumer");
        setDir = base.resolve("set");
        store = base.resolve("store");
        byte[] jar = jar("lib.txt");
        digest = SetVerify.sha256(writeBytes(base.resolve("lib-1.jar"), jar).toFile());
        writeBytes(store.resolve("files").resolve(digest).resolve("lib-1.jar"), jar);
        writeSet(Runtime.version().feature());
        write(project.resolve("settings.gradle"), "plugins { id 'set.base' }\nrootProject.name = 'consumer'\n");
        write(project.resolve("build.gradle"), String.join("\n",
                "plugins { id 'java' }",
                "dependencies { compileOnly set.jar('lib') }",
                "tasks.register('where') { def f = set.jar('lib'); doLast { println 'lib=' + f.singleFile.name } }",
                "tasks.register('digest') { def d = set.platformDigest; doLast { println 'digest=' + d } }",
                "tasks.register('runtimeDigest') { def d = set.runtimePlatformDigest; doLast { println 'runtime=' + d } }",
                "tasks.register('third') { def v = set.thirdVersion('mui'); def r = set.thirdEntry('mui').files.runtime; "
                        + "def m = set.third('mui'); doLast { println 'third=' + v + ' ' + r.take(4) + ' ' + m } }",
                ""));
        write(project.resolve("src/main/java/demo/A.java"), "package demo; class A {}\n");
    }

    static byte[] jar(String entry) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            zip.putNextEntry(new java.util.zip.ZipEntry(entry));
            zip.write(entry.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    static Path writeBytes(Path path, byte[] bytes) throws IOException {
        Files.createDirectories(path.getParent());
        return Files.write(path, bytes);
    }

    void writeSet(int java) throws IOException {
        writeSet("\"java\": " + java);
    }

    /** The set with a platform section of the members given (JSON, without the braces). */
    void writeSet(String platform) throws IOException {
        write(setDir.resolve("set.json"), "{\"schema\": 1, \"projects\": {\"lib\": {\"branch\": \"main\", \"commit\": \""
                + "a".repeat(40) + "\", \"artifacts\": {\"mod\": {\"sha256\": \"" + digest + "\", \"file\": \"lib-1.jar\","
                + " \"glob\": \"build/libs/lib-*.jar\", \"check\": \"build\"}}}}, \"third\": {\"mui\": {\"module\":"
                + " \"com.example:mui:3.1.6\", \"files\": {\"runtime\": \"" + "b".repeat(64) + "\"}}}, \"holds\": {},"
                + " \"platform\": {" + platform + "}, \"doctor\": {}}\n");
    }

    GradleRunner runner(String... args) {
        String[] all = new String[args.length + 3];
        all[0] = "-Pset.dir=" + setDir;
        all[1] = "-Pset.store=" + store;
        all[2] = "--stacktrace";
        System.arraycopy(args, 0, all, 3, args.length);
        return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath().withArguments(all);
    }

    /**
     * A Gradle user home of its own, outside the test's folder: TestKit's daemon keeps files in it open, which a
     * temporary folder's clean-up would trip over on Windows.
     */
    static Path home() throws IOException {
        return Files.createTempDirectory("home");
    }

    /** A build with only the arguments given, its Gradle user home at home. */
    GradleRunner bare(Path home, String... args) {
        String[] all = new String[args.length + 1];
        all[0] = "--stacktrace";
        System.arraycopy(args, 0, all, 1, args.length);
        return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
                .withTestKitDir(home.toFile()).withArguments(all);
    }

    @Test
    void aStoreFileIsVerifiedBeforeCompilingAndAChangedByteIsRefused() throws IOException {
        BuildResult ok = runner("compileJava", "where").build();
        assertTrue(ok.getOutput().contains("lib=lib-1.jar"), ok.getOutput());
        assertTrue(ok.getOutput().contains("set (set)"), ok.getOutput());
        writeBytes(store.resolve("files").resolve(digest).resolve("lib-1.jar"), jar("changed.txt"));
        BuildResult refused = runner("compileJava", "--rerun-tasks").buildAndFail();
        assertTrue(refused.getOutput().contains("the Store was changed outside Workbench"), refused.getOutput());
    }

    @Test
    void aVersionTheArtifactGlobsCannotTellApartFailsTheBuildAndAValidOneDoesNot() throws IOException {
        write(project.resolve("build.gradle"), "plugins { id 'java' }\nversion = '0.7.0-dev'\n");
        runner("help").build();
        write(project.resolve("build.gradle"), "plugins { id 'java' }\nversion = '0.7.0-dev-s'\n");
        BuildResult refused = runner("help").buildAndFail();
        assertTrue(refused.getOutput().contains("versions must start with a digit and not end in s or p"),
                refused.getOutput());
    }

    @Test
    void aStandInFolderStandsInWithOneFileOnly() throws IOException {
        Path standIn = base.resolve("lib");
        writeBytes(standIn.resolve("build/libs/lib-2.jar"), new byte[] {1});
        BuildResult ok = runner("where", "-Pset.with.lib=" + standIn).build();
        assertTrue(ok.getOutput().contains("lib=lib-2.jar"), ok.getOutput());
        assertTrue(ok.getOutput().contains("(stand-in, built"), ok.getOutput());
        writeBytes(standIn.resolve("build/libs/lib-3.jar"), new byte[] {2});
        BuildResult two = runner("where", "-Pset.with.lib=" + standIn).buildAndFail();
        assertTrue(two.getOutput().contains("2 files in the stand-in match"), two.getOutput());
    }

    @Test
    void aHoldForThisConsumerWinsOverAHoldForAllAndTheLine() throws IOException {
        byte[] held = jar("held.txt");
        String heldDigest = SetVerify.sha256(writeBytes(base.resolve("lib-0.jar"), held).toFile());
        writeBytes(store.resolve("files").resolve(heldDigest).resolve("lib-0.jar"), held);
        byte[] other = jar("other.txt");
        String otherDigest = SetVerify.sha256(writeBytes(base.resolve("lib-9.jar"), other).toFile());
        writeBytes(store.resolve("files").resolve(otherDigest).resolve("lib-9.jar"), other);
        String text = new String(Files.readAllBytes(setDir.resolve("set.json")), StandardCharsets.UTF_8);
        String holds = "\"holds\": {\"lib:mod@consumer\": {\"commit\": \"" + "c".repeat(40) + "\", \"artifacts\": {\"mod\":"
                + " {\"sha256\": \"" + heldDigest + "\", \"file\": \"lib-0.jar\"}}}, \"lib:mod\": {\"commit\": \""
                + "d".repeat(40) + "\", \"artifacts\": {\"mod\": {\"sha256\": \"" + otherDigest + "\", \"file\": \"lib-9.jar\"}}}}";
        write(setDir.resolve("set.json"), text.replace("\"holds\": {}", holds));
        BuildResult unnamed = runner("where").build();  // no project.toml: only the hold for everyone applies
        assertTrue(unnamed.getOutput().contains("lib=lib-9.jar"), unnamed.getOutput());
        write(project.resolve("project.toml"), "schema = 1\n[project]\nname = \"consumer\"\n");
        BuildResult named = runner("where").build();
        assertTrue(named.getOutput().contains("lib=lib-0.jar"), named.getOutput());
        BuildResult someone = runner("where", "-Pset.project=someone").build();
        assertTrue(someone.getOutput().contains("lib=lib-9.jar"), someone.getOutput());
    }

    @Test
    void anotherJdkMajorIsRefused() throws IOException {
        writeSet(8);
        BuildResult refused = runner("help").buildAndFail();
        assertTrue(refused.getOutput().contains("Run Gradle on JDK 8"), refused.getOutput());
    }

    @Test
    void thePlatformDigestFollowsThePlatformAlone() throws IOException {
        String first = runner("digest").build().getOutput().replaceAll("(?s).*digest=([0-9a-f]{64}).*", "$1");
        assertEquals(64, first.length());
        assertEquals(first, runner("digest").build().getOutput().replaceAll("(?s).*digest=([0-9a-f]{64}).*", "$1"));
    }

    private String digestOf(String task, String key) {
        return runner(task).build().getOutput().replaceAll("(?s).*" + key + "=([0-9a-f]{64}).*", "$1");
    }

    private static final String RUNTIME = "\"java\": 26, \"gradle\": {\"version\": \"9.8.1\"}, "
            + "\"cleanroom\": {\"version\": \"0.7.14-alpha\"}, \"cleanroomgradle\": \"0.23.0\"";

    @Test
    void theRuntimeDigestChangesWithARuntimePlatformKey() throws IOException {
        writeSet(RUNTIME);
        String before = digestOf("runtimeDigest", "runtime");
        assertEquals(64, before.length());
        writeSet(RUNTIME.replace("0.23.0", "0.24.0"));
        assertTrue(!before.equals(digestOf("runtimeDigest", "runtime")));
        writeSet(RUNTIME.replace("9.8.1", "9.9.0"));
        assertTrue(!before.equals(digestOf("runtimeDigest", "runtime")));
        writeSet(RUNTIME + ", \"jdk\": {\"26\": {\"build\": \"26.0.2.1+1\"}}");
        assertTrue(!before.equals(digestOf("runtimeDigest", "runtime")));
    }

    @Test
    void theRuntimeDigestIgnoresTheLogicAndThePluginRepositories() throws IOException {
        writeSet(RUNTIME);
        String runtime = digestOf("runtimeDigest", "runtime");
        String full = digestOf("digest", "digest");
        writeSet(RUNTIME + ", \"logic\": \"" + "1".repeat(40) + "\"");
        assertEquals(runtime, digestOf("runtimeDigest", "runtime"));
        assertTrue(!full.equals(digestOf("digest", "digest")));
        writeSet(RUNTIME + ", \"logic\": \"" + "2".repeat(40) + "\", \"plugin_repositories\": [\"https://a.invalid\"]");
        assertEquals(runtime, digestOf("runtimeDigest", "runtime"));
        writeSet(RUNTIME + ", \"plugin_repositories\": [\"https://b.invalid\"]");
        assertEquals(runtime, digestOf("runtimeDigest", "runtime"));
    }

    @Test
    void aThirdEntryGivesItsModuleVersionAndHashes() throws IOException {
        BuildResult ok = runner("third").build();
        assertTrue(ok.getOutput().contains("third=3.1.6 bbbb com.example:mui:3.1.6"), ok.getOutput());
    }

    @Test
    void theMixinMappingsAreTheCompilesOutputThroughCleanMixsOptions() throws IOException {
        Files.write(project.resolve("build.gradle"), String.join("\n",
                "def mappings = set.mixinMappings()",
                "assert mappings.is(set.mixinMappings())",
                "tasks.register('mappings') {",
                "    def compile = tasks.named('compileJava')",
                "    doLast {",
                "        def options = compile.get().options",
                "        println 'args=' + options.compilerArgumentProviders.collectMany { it.asArguments() as List }",
                "        println 'outputs=' + compile.get().outputs.files.files.contains(mappings.get().asFile)",
                "    }",
                "}",
                "").getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.APPEND);
        BuildResult ok = runner("mappings", "compileJava").build();
        String tsrg = project.resolve("build/generated/mixin/mcp2srg.tsrg").toFile().getAbsolutePath();
        assertTrue(ok.getOutput().contains("args=[-AmergeBehaviour=merge, -AoutTsrgFile=" + tsrg + "]"), ok.getOutput());
        assertTrue(ok.getOutput().contains("outputs=true"), ok.getOutput());
        assertTrue(project.resolve("build/generated/mixin").toFile().isDirectory(), ok.getOutput());
    }

    @Test
    void aRelativeSetDirIsTheProjects() throws IOException {
        BuildResult ok = bare(home(), "-Pset.dir=../set", "-Pset.store=" + store, "where").build();
        assertTrue(ok.getOutput().contains("set (set)"), ok.getOutput());
        assertTrue(ok.getOutput().contains("lib=lib-1.jar"), ok.getOutput());
    }

    @Test
    void aPinNamesARevisionClonedIntoTheGradleUserHome() throws IOException {
        Path home = home();
        Path pinned = SetFile.pinnedDir(home.toFile(), "r1").toPath();
        Files.createDirectories(pinned);
        Files.copy(setDir.resolve("set.json"), pinned.resolve("set.json"));
        write(project.resolve("set.pin"), "{\"set\": \"r1\", \"url\": \"https://example.invalid/set.git\"}\n");
        BuildResult ok = bare(home, "-Pset.store=" + store, "where").build();
        assertTrue(ok.getOutput().contains("set r1"), ok.getOutput());
        assertTrue(ok.getOutput().contains("lib=lib-1.jar"), ok.getOutput());
        Files.delete(project.resolve("set.pin"));
        BuildResult none = bare(home, "where").buildAndFail();
        assertTrue(none.getOutput().contains("No set for this folder: commit a set.pin"), none.getOutput());
    }

    @Test
    void aFileTheStoreLacksComesFromTheMirrorCheckedByItsHash() throws IOException {
        Path mirror = base.resolve("mirror");
        writeBytes(mirror.resolve("files").resolve(digest).resolve("lib-1.jar"), jar("lib.txt"));
        BuildResult ok = bare(home(), "-Pset.dir=" + setDir, "-Pset.mirror=" + mirror.toUri(),
                "compileJava", "where").build();
        assertTrue(ok.getOutput().contains("lib=lib-1.jar"), ok.getOutput());
        assertTrue(ok.getOutput().contains("lib mod from " + mirror.toUri()), ok.getOutput());
        writeBytes(mirror.resolve("files").resolve(digest).resolve("lib-1.jar"), jar("changed.txt"));
        BuildResult refused = bare(home(), "-Pset.dir=" + setDir, "-Pset.mirror=" + mirror.toUri(),
                "where").buildAndFail();
        assertTrue(refused.getOutput().contains("not the " + digest), refused.getOutput());
        BuildResult none = bare(home(), "-Pset.dir=" + setDir, "-Pset.mirror=", "where").buildAndFail();
        assertTrue(none.getOutput().contains("no Store for lib mod"), none.getOutput());
    }

    @Test
    void aThirdEntrysRecordedFilesAreCheckedBeforeCompiling() throws IOException {
        Path repo = base.resolve("repo");
        Path folder = repo.resolve("com/example/mui/3.1.6");
        String mui = SetVerify.sha256(writeBytes(folder.resolve("mui-3.1.6.jar"), jar("mui.txt")).toFile());
        write(folder.resolve("mui-3.1.6.pom"), "<project><modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>"
                + "<artifactId>mui</artifactId><version>3.1.6</version></project>\n");
        String text = new String(Files.readAllBytes(setDir.resolve("set.json")), StandardCharsets.UTF_8);
        String entry = "\"module\": \"com.example:mui:3.1.6\", \"repository\": \"" + repo.toUri() + "\", \"files\": {\"runtime\": \"";
        write(setDir.resolve("set.json"), text.replace("\"module\": \"com.example:mui:3.1.6\", \"files\": {\"runtime\": \"", entry)
                .replace("b".repeat(64), mui));
        Files.write(project.resolve("build.gradle"), "dependencies { compileOnly set.third('mui') }\n"
                .getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.APPEND);
        BuildResult ok = runner("compileJava").build();
        assertTrue(ok.getOutput().contains("BUILD SUCCESSFUL"), ok.getOutput());
        String changed = new String(Files.readAllBytes(setDir.resolve("set.json")), StandardCharsets.UTF_8);
        write(setDir.resolve("set.json"), changed.replace(mui, "e".repeat(64)));
        BuildResult refused = runner("compileJava", "--rerun-tasks").buildAndFail();
        assertTrue(refused.getOutput().contains("resolved for third entry mui (runtime)"), refused.getOutput());
    }

    @Test
    void theJdkResolverOffersThePlatformsBuildsForX64() {
        Map<String, Object> linux = new HashMap<>();
        linux.put("url", "https://example.invalid/linux.tar.gz");
        Map<String, Object> windows = new HashMap<>();
        windows.put("url", "https://example.invalid/windows.zip");
        Map<String, Object> build = new HashMap<>();
        build.put("linux", linux);
        build.put("windows", windows);
        Map<String, Object> jdk = new HashMap<>();
        jdk.put("17", build);
        Map<String, Object> platform = new HashMap<>();
        platform.put("jdk", jdk);
        SetJdkResolver.use(platform);
        assertEquals(Optional.of("https://example.invalid/linux.tar.gz"),
                SetJdkResolver.url(17, OperatingSystem.LINUX, Architecture.X86_64));
        assertEquals(Optional.of("https://example.invalid/windows.zip"),
                SetJdkResolver.url(17, OperatingSystem.WINDOWS, Architecture.X86_64));
        assertEquals(Optional.empty(), SetJdkResolver.url(17, OperatingSystem.MAC_OS, Architecture.X86_64));
        assertEquals(Optional.empty(), SetJdkResolver.url(17, OperatingSystem.LINUX, Architecture.AARCH64));
        assertEquals(Optional.empty(), SetJdkResolver.url(9, OperatingSystem.LINUX, Architecture.X86_64));
    }

    @Test
    void versionsCompareByNumber() {
        assertEquals(-1, Integer.signum(SetExtension.compare("0.5.0-dev", "0.10.0")));
        assertEquals(0, SetExtension.compare("1.2", "1.2.0"));
    }
}
