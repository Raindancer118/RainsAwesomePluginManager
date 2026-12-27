package de.raindancer.apm.source;

import java.util.List;

import de.raindancer.apm.core.ApmConfig;
import de.raindancer.apm.util.Downloader;

/**
 * Everything one operation needs to reach the outside world, built from the config as it is right now.
 *
 * @param all        the first one that handles a query gets it
 * @param catalogues the ones that can be searched
 */
public record Sources(Downloader downloader, List<PluginSource> all, List<PluginSource> catalogues) {

    public static Sources of(ApmConfig config, String userAgent) {
        Downloader downloader = new Downloader(config, userAgent);
        PluginSource modrinth = new ModrinthSource(downloader, config.modrinthLoaderFilter());
        PluginSource hangar = new HangarSource(downloader);
        // The plain link comes last: a link to a project page is a URL too.
        return new Sources(downloader,
                List.of(hangar, modrinth, new DirectUrlSource(downloader)),
                List.of(modrinth, hangar));
    }
}
