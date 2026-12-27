package de.raindancer.apm.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import de.raindancer.apm.source.Sources;
import de.raindancer.apm.util.Downloader;
import org.slf4j.Logger;

/**
 * Finds newer builds of the plugins APM installed, one at a time or all of them in one go.
 *
 * <p>Same threading contract as {@link ApmService}: call it from the main thread, callbacks arrive
 * on the main thread, everything slow happens on the worker in between.
 */
public final class UpdateService {

    /** What the source has to offer for one plugin. */
    public sealed interface Check {

        /** The source's build is the one already in the plugins folder. */
        record Current(String version) implements Check {
        }

        /** A different build, downloaded and verified. The caller commits or discards it. */
        record Available(InstallService.StagedInstall staged, String from) implements Check {

            /** @return e.g. {@code 5.4 → 5.5} */
            public String change() {
                return UpdateReport.change(from, staged.versionName());
            }
        }

        /** As {@link Available}, but not made for this server. */
        record Incompatible(InstallService.StagedInstall staged, String warning) implements Check {
        }

        /** Not even looked for. */
        record Skipped(String reason) implements Check {
        }

        record Failed(String message) implements Check {
        }
    }

    private final InstallService installs;
    private final InstallDatabase database;
    private final Supplier<List<ManagedPlugin>> plugins;
    private final Supplier<ApmConfig> config;
    private final Function<ApmConfig, Sources> sources;
    private final Supplier<String> serverVersion;
    private final Executor worker;
    private final Executor main;
    private final Logger logger;

    private boolean updatingAll;

    public UpdateService(InstallService installs,
                         InstallDatabase database,
                         Supplier<List<ManagedPlugin>> plugins,
                         Supplier<ApmConfig> config,
                         Function<ApmConfig, Sources> sources,
                         Supplier<String> serverVersion,
                         Executor worker,
                         Executor main,
                         Logger logger) {
        this.installs = installs;
        this.database = database;
        this.plugins = plugins;
        this.config = config;
        this.sources = sources;
        this.serverVersion = serverVersion;
        this.worker = worker;
        this.main = main;
        this.logger = logger;
    }

    /** Looks for a newer build of one plugin. Nothing in the plugins folder has changed afterwards. */
    public void checkAsync(ManagedPlugin managed, Consumer<Check> callback) {
        ApmConfig snapshot = config.get();
        checkAsync(managed, snapshot, sources.apply(snapshot), callback);
    }

    private void checkAsync(ManagedPlugin managed, ApmConfig snapshot, Sources from,
                            Consumer<Check> callback) {
        Optional<InstallDatabase.Record> record = database.get(managed.name());
        if (record.isEmpty()) {
            callback.accept(new Check.Skipped(managed.name() + " was not installed through APM, so APM "
                    + "does not know where to update it from. Install it once with "
                    + "/apm install <url-or-slug> to start tracking it."));
            return;
        }
        if (managed.state() == ManagedPlugin.State.PARKED) {
            // Replacing a parked jar would put an active one in its place and switch it back on.
            callback.accept(new Check.Skipped(managed.name() + " is disabled permanently. "
                    + "Enable it first to update it."));
            return;
        }

        String query = record.get().query();
        String version = serverVersion.get();
        worker.execute(() -> {
            Check check = check(managed, query, version, snapshot, from);
            main.execute(() -> callback.accept(check));
        });
    }

    private Check check(ManagedPlugin managed, String query, String version,
                        ApmConfig snapshot, Sources from) {
        try {
            Optional<InstallService.StagedInstall> newer =
                    installs.prepareUpdate(from, managed, query, version);
            if (newer.isEmpty()) {
                return new Check.Current(managed.versionOnDisk());
            }
            InstallService.StagedInstall staged = newer.get();
            return staged.compatibility().isCompatible() || snapshot.allowIncompatible()
                    ? new Check.Available(staged, managed.versionOnDisk())
                    : new Check.Incompatible(staged, staged.compatibility().detail());
        } catch (Downloader.DownloadException e) {
            return new Check.Failed(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Unexpected failure while looking for an update of {}", managed.name(), e);
            return new Check.Failed("Unexpected failure: " + e);
        }
    }

    /**
     * Updates every tracked plugin, one after the other, and reports once at the end.
     *
     * @return {@code false} when such a run is already going on; the callback is not used then
     */
    public boolean updateAllAsync(Consumer<UpdateReport> callback) {
        if (updatingAll) {
            return false;
        }
        updatingAll = true;

        Map<String, ManagedPlugin> present = plugins.get().stream().collect(Collectors.toMap(
                managed -> managed.name().toLowerCase(Locale.ROOT), managed -> managed, (a, b) -> a));
        Deque<InstallDatabase.Record> queue = new ArrayDeque<>(database.all().values().stream()
                .sorted((a, b) -> a.pluginName().compareToIgnoreCase(b.pluginName()))
                .toList());
        ApmConfig snapshot = config.get();
        updateNext(queue, present, snapshot, sources.apply(snapshot), new ArrayList<>(), callback);
        return true;
    }

    private void updateNext(Deque<InstallDatabase.Record> queue, Map<String, ManagedPlugin> present,
                            ApmConfig snapshot, Sources from, List<UpdateReport.Entry> done,
                            Consumer<UpdateReport> callback) {
        // A loop, not recursion, for the ones that are decided without the worker.
        while (!queue.isEmpty()) {
            String name = queue.poll().pluginName();
            ManagedPlugin managed = present.get(name.toLowerCase(Locale.ROOT));
            if (managed == null) {
                done.add(new UpdateReport.Entry(name, UpdateReport.Status.SKIPPED,
                        "its jar is no longer in the plugins folder"));
                continue;
            }
            if (managed.state() == ManagedPlugin.State.PARKED) {
                done.add(new UpdateReport.Entry(name, UpdateReport.Status.SKIPPED,
                        "disabled permanently"));
                continue;
            }
            checkAsync(managed, snapshot, from, check -> {
                done.add(settle(managed.name(), check, snapshot));
                updateNext(queue, present, snapshot, from, done, callback);
            });
            return;
        }
        updatingAll = false;
        callback.accept(new UpdateReport(done));
    }

    private UpdateReport.Entry settle(String name, Check check, ApmConfig snapshot) {
        return switch (check) {
            case Check.Current current ->
                    new UpdateReport.Entry(name, UpdateReport.Status.CURRENT, current.version());
            case Check.Skipped skipped ->
                    new UpdateReport.Entry(name, UpdateReport.Status.SKIPPED, skipped.reason());
            case Check.Failed failed ->
                    new UpdateReport.Entry(name, UpdateReport.Status.FAILED, failed.message());
            case Check.Incompatible incompatible -> {
                installs.discard(incompatible.staged());
                yield new UpdateReport.Entry(name, UpdateReport.Status.INCOMPATIBLE,
                        incompatible.staged().versionName() + ": " + incompatible.warning());
            }
            case Check.Available available -> {
                InstallService.InstallReport report;
                try {
                    report = installs.commit(available.staged(), snapshot.attemptHotLoad(),
                            snapshot.keepDownloadCache());
                } catch (RuntimeException e) {
                    logger.error("Unexpected failure while updating {}", name, e);
                    report = new InstallService.InstallReport(false, "Unexpected failure: " + e, false);
                }
                yield report.success()
                        ? new UpdateReport.Entry(name, UpdateReport.Status.UPDATED, available.change())
                        : new UpdateReport.Entry(name, UpdateReport.Status.FAILED, report.message());
            }
        };
    }
}
