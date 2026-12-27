package de.raindancer.apm.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import de.raindancer.apm.source.DirectUrlSource;
import de.raindancer.apm.source.Sources;
import de.raindancer.apm.support.FakeCatalogue;
import de.raindancer.apm.util.Downloader;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

/** Runs real installs and updates against a localhost server and a real plugins folder; only Bukkit is faked. */
class UpdateServiceTest {

    @TempDir
    Path temp;

    private final Queue<Runnable> worker = new ArrayDeque<>();
    private FakeCatalogue web;
    private Path plugins;
    private PluginRegistry registry;
    private InstallDatabase database;
    private InstallService installs;
    private Sources sources;
    private UpdateService updates;

    @BeforeEach
    void start() throws Exception {
        web = new FakeCatalogue();
        plugins = Files.createDirectories(temp.resolve("plugins"));
        Server server = server();
        PendingActions pending = new PendingActions(temp.resolve("pending.yml"), NOPLogger.NOP_LOGGER);
        registry = new PluginRegistry(server, NOPLogger.NOP_LOGGER);
        database = new InstallDatabase(temp.resolve("installed.yml"), NOPLogger.NOP_LOGGER);
        installs = new InstallService(registry,
                new PluginLifecycleService(server, registry, pending, NOPLogger.NOP_LOGGER),
                database, pending, temp.resolve("cache"), NOPLogger.NOP_LOGGER);
        Downloader downloader = FakeCatalogue.downloader();
        sources = new Sources(downloader, List.of(new DirectUrlSource(downloader)), List.of());
        updates = new UpdateService(installs, database, registry::snapshot,
                () -> new ApmConfig(false, Set.of(), 10_000_000L, 5, 5, false, false, 0, false, "paper"),
                config -> sources, () -> "26.3", worker::add, Runnable::run, NOPLogger.NOP_LOGGER);
    }

    @AfterEach
    void stop() {
        web.close();
    }

    @Test
    @DisplayName("one report covers every tracked plugin, whatever happened to it")
    void reportsEverythingOnce() throws Exception {
        install("Alpha", "1.0", "26.3");
        install("Beta", "1.0", "26.3");
        install("Delta", "1.0", "26.3");
        install("Gone", "1.0", "26.3");
        install("Parked", "1.0", "26.3");
        install("Zeta", "1.0", "26.3");
        publish("Alpha", "1.1", "26.3");
        publish("Delta", "2.0", "99.1");
        publish("Parked", "2.0", "26.3");
        web.answer("/Zeta.jar", "not a jar");
        Files.delete(plugins.resolve("Gone.jar"));
        Files.move(plugins.resolve("Parked.jar"), plugins.resolve("Parked.jar.apm-disabled"));

        UpdateReport report = updateAll();

        assertThat(report.entries()).extracting(UpdateReport.Entry::plugin, UpdateReport.Entry::status)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Alpha", UpdateReport.Status.UPDATED),
                        org.assertj.core.groups.Tuple.tuple("Beta", UpdateReport.Status.CURRENT),
                        org.assertj.core.groups.Tuple.tuple("Delta", UpdateReport.Status.INCOMPATIBLE),
                        org.assertj.core.groups.Tuple.tuple("Gone", UpdateReport.Status.SKIPPED),
                        org.assertj.core.groups.Tuple.tuple("Parked", UpdateReport.Status.SKIPPED),
                        org.assertj.core.groups.Tuple.tuple("Zeta", UpdateReport.Status.FAILED));
        assertThat(report.headline()).isEqualTo(
                "1 updated, 1 already current, 1 not compatible, 2 skipped, 1 failed");
        assertThat(report.needsRestart()).isTrue();
        assertThat(report.notable()).extracting(UpdateReport.Entry::plugin)
                .containsExactly("Alpha", "Zeta", "Delta", "Gone", "Parked");
        assertThat(report.with(UpdateReport.Status.UPDATED).getFirst().detail()).isEqualTo("1.0 → 1.1");

        assertThat(versionOf("Alpha")).isEqualTo("1.1");
        assertThat(versionOf("Delta")).isEqualTo("1.0");
        assertThat(versionOf("Zeta")).isEqualTo("1.0");
        assertThat(plugins.resolve("Parked.jar")).doesNotExist();
        assertThat(temp.resolve("cache")).isEmptyDirectory();
    }

    @Test
    @DisplayName("a second run right after the first finds nothing left to do")
    void isIdempotent() throws Exception {
        install("Alpha", "1.0", "26.3");
        publish("Alpha", "1.1", "26.3");

        assertThat(updateAll().headline()).isEqualTo("1 updated");
        assertThat(updateAll().headline()).isEqualTo("1 already current");
    }

    @Test
    @DisplayName("a rebuilt jar with an unchanged version string still counts as an update")
    void noticesRebuiltSnapshots() throws Exception {
        install("Snap", "1.0-SNAPSHOT", "26.3");
        web.answer("/Snap.jar", jar("Snap", "1.0-SNAPSHOT", "26.3", "rebuilt"));

        assertThat(updateAll().entries().getFirst().detail()).isEqualTo("1.0-SNAPSHOT (new build)");
    }

    @Test
    @DisplayName("a link that now serves another plugin does not replace the old one")
    void refusesAnotherPlugin() throws Exception {
        install("Alpha", "1.0", "26.3");
        web.answer("/Alpha.jar", jar("Impostor", "9", "26.3", ""));

        UpdateReport.Entry entry = updateAll().entries().getFirst();

        assertThat(entry.status()).isEqualTo(UpdateReport.Status.FAILED);
        assertThat(entry.detail()).contains("Impostor").contains("Alpha");
        assertThat(versionOf("Alpha")).isEqualTo("1.0");
    }

    @Test
    @DisplayName("only one run at a time, and a new one is possible once the first is done")
    void refusesASecondRun() throws Exception {
        install("Alpha", "1.0", "26.3");
        List<UpdateReport> reports = new ArrayList<>();

        assertThat(updates.updateAllAsync(reports::add)).isTrue();
        assertThat(updates.updateAllAsync(reports::add)).isFalse();
        drain();

        assertThat(reports).hasSize(1);
        assertThat(updateAll().entries()).hasSize(1);
    }

    @Test
    @DisplayName("a plugin APM did not install is not looked up anywhere")
    void untracked() throws Exception {
        Files.write(plugins.resolve("Manual.jar"), jar("Manual", "1", "26.3", ""));
        List<UpdateService.Check> checks = new ArrayList<>();

        updates.checkAsync(registry.find("Manual").orElseThrow(), checks::add);

        assertThat(worker).isEmpty();
        assertThat(checks.getFirst()).isInstanceOf(UpdateService.Check.Skipped.class);
    }

    @Test
    @DisplayName("two plugins whose jars share a file name do not overwrite each other")
    void keepsPluginsWithTheSameFileName() throws Exception {
        web.answer("/a/plugin.jar", jar("Alpha", "1.0", "26.3", ""))
                .answer("/b/plugin.jar", jar("Beta", "1.0", "26.3", ""));
        install(web.url("/a/plugin.jar"));
        install(web.url("/b/plugin.jar"));

        assertThat(versionOf("Alpha")).isEqualTo("1.0");
        assertThat(versionOf("Beta")).isEqualTo("1.0");

        web.answer("/b/plugin.jar", jar("Beta", "1.1", "26.3", ""));
        assertThat(updateAll().headline()).isEqualTo("1 updated, 1 already current");
        assertThat(versionOf("Alpha")).isEqualTo("1.0");
        assertThat(versionOf("Beta")).isEqualTo("1.1");
        assertThat(registry.snapshot()).hasSize(2);
        try (var jars = Files.list(plugins)) {
            assertThat(jars).hasSize(2);
        }
    }

    @Test
    @DisplayName("purging a jar whose plugin name is a path deletes nothing outside its own data folder")
    void purgeStaysInThePluginsFolder() throws Exception {
        Path world = Files.createDirectories(temp.resolve("world")).resolve("level.dat");
        Files.writeString(world, "every build on the server");
        Path neighbour = Files.createDirectories(plugins.resolve("Vault")).resolve("config.yml");
        Files.writeString(neighbour, "kept: true");
        for (String name : List.of("../world", "..", ".", "Vault/../Vault")) {
            Files.write(plugins.resolve("evil.jar"), jar("'" + name + "'", "1.0", "26.3", ""));
            registry.snapshot().forEach(found -> installs.remove(found, true));
            assertThat(world).as("the world after purging '%s'", name).exists();
            assertThat(neighbour).as("a neighbour's settings after purging '%s'", name).exists();
        }
    }

    private void install(String name, String version, String api) throws Exception {
        publish(name, version, api);
        install(web.url("/" + name + ".jar"));
    }

    private void install(String url) throws Exception {
        assertThat(installs.commit(installs.prepare(sources, url, "26.3"), false, false).success()).isTrue();
    }

    private void publish(String name, String version, String api) throws IOException {
        web.answer("/" + name + ".jar", jar(name, version, api, ""));
    }

    private UpdateReport updateAll() {
        List<UpdateReport> reports = new ArrayList<>();
        assertThat(updates.updateAllAsync(reports::add)).isTrue();
        drain();
        assertThat(reports).hasSize(1);
        return reports.getFirst();
    }

    private void drain() {
        while (!worker.isEmpty()) {
            worker.poll().run();
        }
    }

    private String versionOf(String name) {
        return registry.find(name).orElseThrow().version();
    }

    private static byte[] jar(String name, String version, String api, String extra) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write("name: %s%nversion: '%s'%nmain: a.B%napi-version: '%s'%n# %s%n"
                    .formatted(name, version, api, extra).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private Server server() {
        PluginManager manager = fake(PluginManager.class, "getPlugins", new Plugin[0]);
        return (Server) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPluginsFolder" -> plugins.toFile();
                    case "getPluginManager" -> manager;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private <T> T fake(Class<T> type, String name, Object answer) {
        return type.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getName().equals(name)) {
                        return answer;
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
    }
}
