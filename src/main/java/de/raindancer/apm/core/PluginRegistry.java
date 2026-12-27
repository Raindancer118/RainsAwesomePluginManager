package de.raindancer.apm.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;

/**
 * The union of "what the server has loaded" and "what is lying in the plugins folder".
 *
 * <p>Every view is rebuilt on demand rather than cached, because the folder can change underneath
 * us at any time and a stale package list is worse than a slightly slower one. A full scan is a
 * handful of zip header reads over a directory that rarely holds more than a few dozen files.
 *
 * <p>Note that {@link Plugin} instances are never retained beyond the lifetime of a single
 * snapshot — holding on to them across a disable would leak the plugin's entire class loader.
 */
public final class PluginRegistry {

    /** Suffix APM parks jars under so that Paper's loader ignores them. */
    public static final String PARKED_SUFFIX = ".apm-disabled";

    private final Server server;
    private final Path pluginsFolder;
    private final Logger logger;

    public PluginRegistry(Server server, Logger logger) {
        this.server = server;
        this.pluginsFolder = server.getPluginsFolder().toPath().toAbsolutePath().normalize();
        this.logger = logger;
    }

    public Path pluginsFolder() {
        return pluginsFolder;
    }

    /** @return every plugin APM knows about, sorted by name */
    public List<ManagedPlugin> snapshot() {
        Map<String, ManagedPlugin> byKey = new LinkedHashMap<>();

        // Paper has no public API for "which jar is this plugin from", so every descriptor is read,
        // once, and matched on the declared name — the name the server registered the plugin under.
        Map<Path, JarPluginMeta> onDisk = new LinkedHashMap<>();
        Map<String, Path> activeJars = new HashMap<>();
        Map<String, Path> parkedJars = new HashMap<>();
        for (Path jar : listCandidateJars()) {
            PluginJarInspector.inspectQuietly(jar).ifPresent(meta -> {
                onDisk.put(jar, meta);
                (isParked(jar) ? parkedJars : activeJars)
                        .putIfAbsent(meta.name().toLowerCase(Locale.ROOT), jar);
            });
        }

        // 1. Everything the server loaded. These are authoritative for name, version and state.
        for (Plugin plugin : server.getPluginManager().getPlugins()) {
            String name = plugin.getName();
            String key = name.toLowerCase(Locale.ROOT);
            // Parked in this session: its classes are still there, but the next start will not load it.
            boolean parked = !activeJars.containsKey(key) && parkedJars.containsKey(key);
            Path jar = parked ? parkedJars.get(key) : activeJars.get(key);
            byKey.put(key, new ManagedPlugin(
                    name,
                    plugin.getPluginMeta().getVersion(),
                    jar,
                    plugin.isEnabled() ? ManagedPlugin.State.ENABLED
                            : parked ? ManagedPlugin.State.PARKED : ManagedPlugin.State.DISABLED,
                    Optional.of(plugin),
                    Optional.ofNullable(jar).map(onDisk::get)));
        }

        // 2. Jars on disk the server did not load, plus parked jars.
        onDisk.forEach((jar, descriptor) -> {
            String key = descriptor.name().toLowerCase(Locale.ROOT);
            if (byKey.containsKey(key)) {
                return;
            }
            byKey.put(key, new ManagedPlugin(
                    descriptor.name(),
                    descriptor.version(),
                    jar,
                    isParked(jar) ? ManagedPlugin.State.PARKED : ManagedPlugin.State.NOT_LOADED,
                    Optional.empty(),
                    Optional.of(descriptor)));
        });

        List<ManagedPlugin> result = new ArrayList<>(byKey.values());
        result.sort(Comparator.comparing(ManagedPlugin::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(result);
    }

    /** Case-insensitive lookup by plugin name. */
    public Optional<ManagedPlugin> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return snapshot().stream()
                .filter(plugin -> plugin.name().equalsIgnoreCase(name.trim()))
                .findFirst();
    }

    /** @return every known plugin name, comparable in any case */
    public Set<String> names() {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        snapshot().forEach(plugin -> names.add(plugin.name()));
        return names;
    }

    /** @return every plugin that hard-depends on {@code name} and is currently loaded */
    public List<ManagedPlugin> dependentsOf(String name) {
        return snapshot().stream()
                .filter(candidate -> !candidate.name().equalsIgnoreCase(name))
                .filter(candidate -> candidate.meta()
                        .map(meta -> meta.dependencies().stream().anyMatch(name::equalsIgnoreCase))
                        .orElse(false))
                .toList();
    }

    private static boolean isParked(Path jar) {
        return jar.getFileName().toString().endsWith(PARKED_SUFFIX);
    }

    private List<Path> listCandidateJars() {
        if (!Files.isDirectory(pluginsFolder)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(pluginsFolder)) {
            return entries
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String fileName = path.getFileName().toString().toLowerCase(Locale.ROOT);
                        return fileName.endsWith(".jar")
                                || fileName.endsWith(".jar" + PARKED_SUFFIX);
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            logger.error("Could not list the plugins folder {}: {}", pluginsFolder, e.getMessage());
            return List.of();
        }
    }

    /** @return the parked counterpart of an active jar path */
    public static Path parkedPathFor(Path jar) {
        return jar.resolveSibling(jar.getFileName() + PARKED_SUFFIX);
    }

    /** @return the active counterpart of a parked jar path */
    public static Path activePathFor(Path parked) {
        String fileName = parked.getFileName().toString();
        return parked.resolveSibling(
                fileName.substring(0, fileName.length() - PARKED_SUFFIX.length()));
    }
}
