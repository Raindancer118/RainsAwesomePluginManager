package de.raindancer.apm.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

/** A loaded plugin switched off for good and on again within one session. */
class PluginLifecycleServiceTest {

    @TempDir
    Path plugins;

    private final AtomicBoolean running = new AtomicBoolean(true);
    /** Whether the plugin survives a second onEnable; most do not. */
    private boolean startsAgain;
    private PluginRegistry registry;
    private PluginLifecycleService lifecycle;

    @BeforeEach
    void start() throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(plugins.resolve("chunky.jar")))) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write("name: Chunky\nversion: 1\nmain: a.B\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        PluginMeta meta = fake(PluginMeta.class, method -> "1");
        Plugin chunky = fake(Plugin.class, method -> switch (method) {
            case "getName" -> "Chunky";
            case "getPluginMeta" -> meta;
            case "isEnabled" -> running.get();
            default -> throw new UnsupportedOperationException(method);
        });
        PluginManager manager = fake(PluginManager.class, method -> {
            switch (method) {
                case "disablePlugin" -> running.set(false);
                case "enablePlugin" -> running.set(startsAgain);
                case "getPlugins" -> {
                    return new Plugin[]{chunky};
                }
                default -> throw new UnsupportedOperationException(method);
            }
            return null;
        });
        Server server = fake(Server.class, method -> switch (method) {
            case "getPluginsFolder" -> plugins.toFile();
            case "getPluginManager" -> manager;
            default -> throw new UnsupportedOperationException(method);
        });
        registry = new PluginRegistry(server, NOPLogger.NOP_LOGGER);
        lifecycle = new PluginLifecycleService(server, registry,
                new PendingActions(plugins.resolve("pending.yml"), NOPLogger.NOP_LOGGER), NOPLogger.NOP_LOGGER);
        assertThat(lifecycle.disable(chunky(), true).success()).isTrue();
        assertThat(plugins.resolve("chunky.jar")).doesNotExist();
    }

    @Test
    @DisplayName("a plugin that cannot start twice is un-parked all the same, so the restart really brings it back")
    void unparksWhatCannotStartAgain() {
        PluginLifecycleService.Outcome outcome = lifecycle.enable(chunky());

        assertThat(plugins.resolve("chunky.jar")).exists();
        assertThat(outcome.success()).isTrue();
        assertThat(outcome.needsRestart()).isTrue();
        assertThat(outcome.message()).contains("next server restart");
        assertThat(chunky().state()).isEqualTo(ManagedPlugin.State.DISABLED);
    }

    @Test
    @DisplayName("a plugin that can start twice runs again at once")
    void startsAgainAtOnce() {
        startsAgain = true;

        PluginLifecycleService.Outcome outcome = lifecycle.enable(chunky());

        assertThat(plugins.resolve("chunky.jar")).exists();
        assertThat(outcome.success()).isTrue();
        assertThat(outcome.needsRestart()).isFalse();
        assertThat(chunky().state()).isEqualTo(ManagedPlugin.State.ENABLED);
    }

    @Test
    @DisplayName("reloading does not quietly start a plugin that was switched off for good")
    void reloadLeavesParkedAlone() {
        startsAgain = true;

        assertThat(lifecycle.reload(chunky()).success()).isFalse();

        assertThat(running).isFalse();
    }

    private ManagedPlugin chunky() {
        return registry.find("Chunky").orElseThrow();
    }

    private static <T> T fake(Class<T> type, Function<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> answers.apply(method.getName())));
    }
}
