package io.signoz.springboot.properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SigNozMaskingFileEnvironmentPostProcessorTest {

    @TempDir
    Path dir;

    /** A resource loader whose classpath is {@code dir}, so signoz-masking.yml can be placed on it. */
    private DefaultResourceLoader classpathOf(Path root) throws IOException {
        return new DefaultResourceLoader(new URLClassLoader(new URL[]{root.toUri().toURL()}, null));
    }

    private StandardEnvironment environment(Map<String, Object> application) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addLast(new MapPropertySource("application", application));
        return env;
    }

    private Path write(String name, String yaml) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, yaml.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static SigNozLoggingProperties bind(StandardEnvironment env) {
        return Binder.get(env).bind("signoz.logging", SigNozLoggingProperties.class).orElseGet(SigNozLoggingProperties::new);
    }

    private static final String MASKING = "signoz:\n"
            + "  logging:\n"
            + "    profiles: [pci, pii]\n"
            + "    field-strategies:\n"
            + "      uhidName: full\n"
            + "      craccount: \"partial:0:4\"\n"
            + "    field-endings:\n"
            + "      email: full\n";

    @Test
    void signozMaskingYmlOnTheClasspathIsLoaded() throws IOException {
        write("signoz-masking.yml", MASKING);
        StandardEnvironment env = environment(Collections.<String, Object>emptyMap());

        new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir)).postProcessEnvironment(env, null);

        SigNozLoggingProperties props = bind(env);
        assertThat(props.getProfiles()).containsExactly("pci", "pii");
        assertThat(props.getFieldStrategies()).containsEntry("uhidName", "full").containsEntry("craccount", "partial:0:4");
        assertThat(props.getFieldEndings()).containsEntry("email", "full");
    }

    @Test
    void withoutAMaskingFileNothingChanges() throws IOException {
        StandardEnvironment env = environment(Collections.<String, Object>emptyMap());

        new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir)).postProcessEnvironment(env, null);

        assertThat(env.getPropertySources().contains(SigNozMaskingFileEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
    }

    @Test
    void applicationSettingsWinAndFieldStrategiesMerge() throws IOException {
        write("signoz-masking.yml", MASKING);
        Map<String, Object> app = new LinkedHashMap<String, Object>();
        app.put("signoz.logging.field-strategies.craccount", "full");
        app.put("signoz.logging.field-strategies.narration", "full");
        StandardEnvironment env = environment(app);

        new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir)).postProcessEnvironment(env, null);

        assertThat(bind(env).getFieldStrategies())
                .containsEntry("craccount", "full")      // application.yml wins for the same name
                .containsEntry("narration", "full")      // and adds its own
                .containsEntry("uhidName", "full");      // the file's other entries stay
    }

    @Test
    void aConfiguredLocationIsRead() throws IOException {
        Path file = write("custom-masking.yml", MASKING);
        Map<String, Object> app = new LinkedHashMap<String, Object>();
        app.put("signoz.logging.masking-file", file.toUri().toString());
        StandardEnvironment env = environment(app);

        new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir)).postProcessEnvironment(env, null);

        assertThat(bind(env).getFieldEndings()).containsEntry("email", "full");
    }

    @Test
    void aConfiguredLocationThatDoesNotExistStopsStartup() throws IOException {
        Map<String, Object> app = new LinkedHashMap<String, Object>();
        app.put("signoz.logging.masking-file", "file:/nonexistent/signoz-masking.yml");
        StandardEnvironment env = environment(app);

        assertThatThrownBy(() -> new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir))
                .postProcessEnvironment(env, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("does not exist");
    }

    @Test
    void onlySignozSettingsAreAllowed() throws IOException {
        write("signoz-masking.yml", MASKING + "spring:\n  datasource:\n    url: jdbc:mysql://elsewhere\n");
        StandardEnvironment env = environment(Collections.<String, Object>emptyMap());

        assertThatThrownBy(() -> new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir))
                .postProcessEnvironment(env, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("spring.datasource.url");
    }

    @Test
    void theFileCannotTurnMaskingOff() throws IOException {
        for (String off : Arrays.asList("signoz:\n  enabled: false\n", "signoz:\n  logging:\n    mask-enabled: false\n",
                // relaxed-binding spellings Spring would bind just the same
                "signoz:\n  logging:\n    maskEnabled: false\n", "signoz:\n  logging:\n    mask_enabled: FALSE\n",
                "signoz:\n  ENABLED: \"false\"\n")) {
            write("signoz-masking.yml", off);
            StandardEnvironment env = environment(Collections.<String, Object>emptyMap());
            assertThatThrownBy(() -> new SigNozMaskingFileEnvironmentPostProcessor(classpathOf(dir))
                    .postProcessEnvironment(env, null))
                    .as(off).isInstanceOf(IllegalStateException.class).hasMessageContaining("cannot turn");
        }
    }
}
