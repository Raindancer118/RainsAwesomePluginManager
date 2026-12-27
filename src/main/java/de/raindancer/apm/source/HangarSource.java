package de.raindancer.apm.source;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonObject;

import de.raindancer.apm.util.Checksum;
import de.raindancer.apm.util.Downloader;
import de.raindancer.apm.util.SafeFileName;
import de.raindancer.apm.version.McVersion;

/**
 * Resolves plugins from <a href="https://hangar.papermc.io">Hangar</a>, PaperMC's own catalogue.
 *
 * <p>Queries look like {@code hangar:Chunky}, {@code hangar:Chunky@1.5.123} or a link to the project's
 * page. A bare word stays a Modrinth slug: the same name can belong to a different author on each
 * catalogue, so Hangar is only ever used when it was asked for.
 */
public final class HangarSource implements PluginSource {

    private static final String NAME = "Hangar";
    private static final String PREFIX = "hangar:";
    private static final String HOST = "hangar.papermc.io";
    private static final String PLATFORM = "PAPER";

    private final Downloader downloader;
    private final String api;

    public HangarSource(Downloader downloader) {
        this(downloader, "https://" + HOST + "/api/v1");
    }

    HangarSource(Downloader downloader, String api) {
        this.downloader = downloader;
        this.api = api;
    }

    @Override
    public String id() {
        return "hangar";
    }

    @Override
    public String displayName() {
        return NAME;
    }

    @Override
    public boolean handles(String query) {
        return ProjectSpec.hasPrefix(query, PREFIX) || fromPage(query).isPresent();
    }

    /** Reads {@code /<owner>/<slug>} and {@code /<owner>/<slug>/versions/<version>}. */
    private static Optional<ProjectSpec> fromPage(String query) {
        return ProjectSpec.pageSegments(query, HOST)
                .filter(path -> path.length >= 2 && !path[0].equals("api"))
                .map(path -> new ProjectSpec(path[1],
                        path.length >= 4 && path[2].equals("versions") ? path[3] : null));
    }

    @Override
    public ResolvedDownload resolve(String query, String serverVersion)
            throws Downloader.DownloadException {
        Optional<ProjectSpec> page = fromPage(query);
        ProjectSpec spec = page.isPresent()
                ? page.get().validated(NAME)
                : ProjectSpec.parse(query.substring(PREFIX.length()), NAME);

        JsonObject version = spec.version() == null
                ? newest(spec.slug(), serverVersion)
                : pinned(spec);
        return toDownload(spec.slug(), version);
    }

    private JsonObject pinned(ProjectSpec spec) throws Downloader.DownloadException {
        String url = api + "/projects/" + Json.pathEncode(spec.slug())
                + "/versions/" + Json.pathEncode(spec.version());
        try {
            return Json.object(downloader.getString(URI.create(url)), NAME, "version " + spec.version());
        } catch (Downloader.NotFoundException e) {
            throw new Downloader.DownloadException(
                    "On Hangar, '" + spec.slug() + "' has no version '" + spec.version() + "'.", e);
        }
    }

    private JsonObject newest(String slug, String serverVersion) throws Downloader.DownloadException {
        Set<String> gameVersions = new LinkedHashSet<>();
        gameVersions.add(serverVersion);
        McVersion.parse(serverVersion).map(McVersion::majorMinor).ifPresent(gameVersions::add);

        for (String gameVersion : gameVersions) {
            // Asked for separately: projects with a snapshot per commit fill whole pages before
            // the first release shows up.
            List<JsonObject> releases = versions(slug, gameVersion, "&channel=Release");
            if (!releases.isEmpty()) {
                return releases.getFirst();
            }
            // Channel names are up to the author, so a project may have no "Release" at all.
            List<JsonObject> any = versions(slug, gameVersion, "");
            if (!any.isEmpty()) {
                return any.stream()
                        .filter(version -> !Json.strings(Json.child(version, "channel"), "flags")
                                .contains("UNSTABLE"))
                        .findFirst()
                        .orElse(any.getFirst());
            }
        }
        throw new Downloader.DownloadException("Hangar has no Paper build of '" + slug
                + "' for Minecraft " + serverVersion + ".");
    }

    /** Hangar lists versions newest first. */
    private List<JsonObject> versions(String slug, String gameVersion, String filter)
            throws Downloader.DownloadException {
        String url = api + "/projects/" + Json.pathEncode(slug) + "/versions?platform=" + PLATFORM
                + "&limit=25&platformVersion=" + Json.queryEncode(gameVersion) + filter;
        try {
            return Json.objects(Json.object(downloader.getString(URI.create(url)), NAME,
                    "version list for " + slug), "result");
        } catch (Downloader.NotFoundException e) {
            throw new Downloader.DownloadException("Hangar has no project '" + slug
                    + "'. /apm search " + slug + " shows what exists.", e);
        }
    }

    private ResolvedDownload toDownload(String slug, JsonObject version)
            throws Downloader.DownloadException {
        String versionName = Json.string(version, "name");
        JsonObject download = Json.child(Json.child(version, "downloads"), PLATFORM);
        if (download == null) {
            throw new Downloader.DownloadException(
                    "'" + slug + "' " + versionName + " on Hangar has no Paper download.");
        }

        JsonObject file = Json.child(download, "fileInfo");
        String hosted = Json.string(download, "downloadUrl");
        String external = Json.string(download, "externalUrl");
        URI uri;
        if (hosted != null) {
            uri = downloader.validate(hosted);
        } else if (external != null) {
            if (!external.split("[?#]")[0].toLowerCase(Locale.ROOT).endsWith(".jar")) {
                throw new Downloader.DownloadException("Hangar does not host '" + slug + "' "
                        + versionName + " itself, it only links to " + external
                        + " — open that page and pass the jar's own link to /apm install <url>.");
            }
            uri = downloader.validate(external);
        } else {
            throw new Downloader.DownloadException(
                    "Hangar returned '" + slug + "' " + versionName + " without a download URL.");
        }

        String name = Json.string(file, "name");
        String sha256 = hosted == null ? null : Json.string(file, "sha256Hash");
        return new ResolvedDownload(
                uri,
                name == null ? SafeFileName.fromUri(uri, slug) : SafeFileName.fromName(name, slug),
                Optional.ofNullable(sha256).map(hex -> new Checksum(Checksum.Algorithm.SHA256, hex)),
                id(),
                Optional.ofNullable(Json.string(version, "projectId")),
                Optional.ofNullable(Json.string(version, "id")),
                Optional.ofNullable(versionName),
                Json.strings(Json.child(version, "platformDependencies"), PLATFORM));
    }

    @Override
    public List<SearchResult> search(String query, String serverVersion)
            throws Downloader.DownloadException {
        String url = api + "/projects?platform=" + PLATFORM + "&limit=10&query=" + Json.queryEncode(query);
        JsonObject root = Json.object(downloader.getString(URI.create(url)), NAME, "search results");
        return Json.objects(root, "result").stream()
                .filter(project -> Json.string(Json.child(project, "namespace"), "slug") != null)
                .map(project -> {
                    String slug = Json.string(Json.child(project, "namespace"), "slug");
                    String title = Json.string(project, "name");
                    String description = Json.string(project, "description");
                    return new SearchResult(id(), slug,
                            title == null ? slug : title,
                            description == null ? "" : description,
                            Json.number(Json.child(project, "stats"), "downloads", -1L));
                })
                .toList();
    }
}
