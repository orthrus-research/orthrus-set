package set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.gradle.api.GradleException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** The version guard: versions the shared artifact globs name-[0-9]*[!sp].jar match pass, the rest fail by the rule. */
class SetVersionGuardTest {
    @ParameterizedTest
    @ValueSource(strings = {"0.7.0-dev", "1.0", "0.1.0-dev", "3.0.0-reloaded.1-alpha.1", "1.12.2-0.2.1.0", "2.0-DEV"})
    void validVersionsPass(String version) {
        assertDoesNotThrow(() -> SetBasePlugin.checkVersion(":", version));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.7.0-dev-s", "1.0p", "1.0s", "dev", "v1.0", "-1.0", "SNAPSHOT", "1", ""})
    void invalidVersionsFail(String version) {
        assertThrows(GradleException.class, () -> SetBasePlugin.checkVersion(":", version));
    }

    @Test
    void anUnsetVersionIsPassed() {
        assertDoesNotThrow(() -> SetBasePlugin.checkVersion(":sub", "unspecified"));
    }

    @Test
    void theMessageNamesTheProjectTheVersionAndTheRule() {
        GradleException e = assertThrows(GradleException.class, () -> SetBasePlugin.checkVersion(":app", "1.0p"));
        String m = e.getMessage();
        assertTrue(m.contains(":app") && m.contains("'1.0p'"), m);
        assertTrue(m.contains("versions must start with a digit and not end in s or p"), m);
        assertTrue(m.contains("name-[0-9]*[!sp].jar"), m);
        assertTrue(m.contains("-sources.jar") && m.contains("-mcp.jar"), m);
    }
}
