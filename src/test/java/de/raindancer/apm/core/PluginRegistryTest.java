package de.raindancer.apm.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

class PluginRegistryTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("loaded plugins and jars in the folder become one list, matched by declared name")
    void mergesLoadedAndOnDisk() throws Exception {
        jar("some-build-7.jar", "Loaded", "2.0");
        jar("waiting.jar", "Waiting", "1.0");
        jar("parked.jar" + PluginRegistry.PARKED_SUFFIX, "Parked", "1.0");
        jar("stopping.jar" + PluginRegistry.PARKED_SUFFIX, "Stopping", "1.0");
        Files.writeString(temp.resolve("broken.jar"), "not a zip");

        PluginRegistry registry = registry(plugin("loaded", "1.0", true), plugin("Stopping", "1.0", false));

        assertThat(registry.snapshot()).extracting(ManagedPlugin::name, ManagedPlugin::state)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("loaded", ManagedPlugin.State.ENABLED),
                        org.assertj.core.groups.Tuple.tuple("Parked", ManagedPlugin.State.PARKED),
                        org.assertj.core.groups.Tuple.tuple("Stopping", ManagedPlugin.State.PARKED),
                        org.assertj.core.groups.Tuple.tuple("Waiting", ManagedPlugin.State.NOT_LOADED));

        ManagedPlugin updated = registry.find("LOADED").orElseThrow();
        assertThat(updated.version()).as("what is running").isEqualTo("1.0");
        assertThat(updated.versionOnDisk()).as("what the next start loads").isEqualTo("2.0");
        assertThat(updated.jar()).hasFileName("some-build-7.jar");
        assertThat(registry.find("Stopping").orElseThrow().jar())
                .as("parked in this session, and still there to bring back or remove")
                .hasFileName("stopping.jar" + PluginRegistry.PARKED_SUFFIX);
        assertThat(registry.names()).contains("LOADED", "waiting").doesNotContain("broken");
    }

    private void jar(String file, String name, String version) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp.resolve(file)))) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write("name: %s%nversion: '%s'%nmain: a.B%n".formatted(name, version)
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private PluginRegistry registry(Plugin... loaded) {
        PluginManager manager = fake(PluginManager.class, method -> loaded);
        return new PluginRegistry(fake(Server.class, method -> switch (method) {
            case "getPluginsFolder" -> temp.toFile();
            case "getPluginManager" -> manager;
            default -> throw new UnsupportedOperationException(method);
        }), NOPLogger.NOP_LOGGER);
    }

    private static Plugin plugin(String name, String version, boolean enabled) {
        PluginMeta meta = fake(PluginMeta.class, method -> version);
        return fake(Plugin.class, method -> switch (method) {
            case "getName" -> name;
            case "getPluginMeta" -> meta;
            case "isEnabled" -> enabled;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static <T> T fake(Class<T> type, Function<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> answers.apply(method.getName())));
    }
}
