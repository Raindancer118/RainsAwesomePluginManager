package de.raindancer.apm.source;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import de.raindancer.apm.util.Checksum;
import de.raindancer.apm.util.Downloader;
import de.raindancer.apm.util.SafeFileName;
import de.raindancer.apm.version.McVersion;

/**
 * Resolves plugins from <a href="https://modrinth.com">Modrinth</a>, which is what turns APM
 * from "download this link for me" into something that actually feels like {@code apt}.
 *
 * <p>Queries look like {@code modrinth:luckperms}, {@code modrinth:luckperms@v5.5.53-bukkit} or a
 * link to the project's page. A bare word that is not a URL is also treated as a Modrinth slug, so
 * {@code /apm install luckperms} does the obvious thing.
 *
 * <p>Version selection asks Modrinth for builds matching the configured loader and the running
 * server version, falling back from the exact patch version to {@code major.minor} — publishers
 * frequently tag only the latter.
 */
public final class ModrinthSource implements PluginSource {

    private static final String NAME = "Modrinth";
    private static final String PREFIX = "modrinth:";
    private static final String HOST = "modrinth.com";

    private final Downloader downloader;
    private final String loader;
    private final String api;

    public ModrinthSource(Downloader downloader, String loader) {
        this(downloader, loader, "https://api.modrinth.com/v2");
    }

    ModrinthSource(Downloader downloader, String loader, String api) {
        this.downloader = downloader;
        this.loader = loader == null || loader.isBlank() ? "paper" : loader.toLowerCase(Locale.ROOT);
        this.api = api;
    }

    @Override
    public String id() {
        return "modrinth";
    }

    @Override
    public String displayName() {
        return NAME;
    }

    @Override
    public boolean handles(String query) {
        if (ProjectSpec.hasPrefix(query, PREFIX) || fromPage(query).isPresent()) {
            return true;
        }
        // Anything that is not a URL is treated as a slug.
        return !ProjectSpec.hasPrefix(query, "http://") && !ProjectSpec.hasPrefix(query, "https://");
    }

    /** Reads {@code /plugin/<slug>} and {@code /plugin/<slug>/version/<version>}. */
    private static Optional<ProjectSpec> fromPage(String query) {
        return ProjectSpec.pageSegments(query, HOST)
                .filter(path -> path.length >= 2 && List.of("plugin", "mod", "project").contains(path[0]))
                .map(path -> new ProjectSpec(path[1],
                        path.length >= 4 && path[2].equals("version") ? path[3] : null));
    }

    @Override
    public ResolvedDownload resolve(String query, String serverVersion)
            throws Downloader.DownloadException {
        Optional<ProjectSpec> page = fromPage(query);
        ProjectSpec spec = page.isPresent()
                ? page.get().validated(NAME)
                : ProjectSpec.parse(ProjectSpec.hasPrefix(query, PREFIX)
                        ? query.substring(PREFIX.length()) : query, NAME);
        String slug = spec.slug();

        List<JsonObject> versions = fetchVersions(slug, serverVersion, spec.version() != null);
        if (versions.isEmpty()) {
            throw new Downloader.DownloadException("Modrinth has no '" + loader
                    + "' build of '" + slug + "' for Minecraft " + serverVersion
                    + ". Use /apm search " + slug + " to check what exists, or install a direct "
                    + "jar URL with /apm install <url> if you know what you are doing.");
        }

        JsonObject version = spec.version() == null
                ? newest(versions)
                : pinned(versions, spec.version(), slug);

        JsonObject file = primaryFile(version, slug);
        String rawUrl = Json.string(file, "url");
        if (rawUrl == null) {
            throw new Downloader.DownloadException(
                    "Modrinth returned a version of '" + slug + "' without a download URL.");
        }

        return new ResolvedDownload(
                downloader.validate(rawUrl),
                SafeFileName.fromName(Json.string(file, "filename"), slug),
                Optional.ofNullable(Json.string(Json.child(file, "hashes"), "sha512"))
                        .map(hex -> new Checksum(Checksum.Algorithm.SHA512, hex)),
                id(),
                Optional.ofNullable(Json.string(version, "project_id")),
                Optional.ofNullable(Json.string(version, "id")),
                Optional.ofNullable(Json.string(version, "version_number")),
                Json.strings(version, "game_versions"));
    }

    @Override
    public List<SearchResult> search(String query, String serverVersion)
            throws Downloader.DownloadException {
        String facets = "[[\"project_type:plugin\"],[\"categories:" + loader + "\"]]";
        String url = api + "/search?limit=10&index=relevance"
                + "&query=" + Json.queryEncode(query)
                + "&facets=" + Json.queryEncode(facets);

        JsonObject root = Json.object(downloader.getString(URI.create(url)), NAME, "search results");
        return Json.objects(root, "hits").stream()
                .filter(hit -> Json.string(hit, "slug") != null)
                .map(hit -> {
                    String slug = Json.string(hit, "slug");
                    String title = Json.string(hit, "title");
                    String description = Json.string(hit, "description");
                    return new SearchResult(id(), slug,
                            title == null ? slug : title,
                            description == null ? "" : description,
                            Json.number(hit, "downloads", -1L));
                })
                .toList();
    }

    /**
     * Asks Modrinth for versions, narrowing by game version unless the caller pinned an explicit
     * version (in which case the pin wins over compatibility filtering).
     */
    private List<JsonObject> fetchVersions(String slug, String serverVersion, boolean pinned)
            throws Downloader.DownloadException {
        List<String> gameVersionCandidates = new ArrayList<>();
        if (pinned) {
            // An explicit pin means the operator has already made the compatibility call;
            // the jar's own api-version is still checked before anything is installed.
            gameVersionCandidates.add(null);
        } else {
            gameVersionCandidates.add(serverVersion);
            McVersion.parse(serverVersion)
                    .map(McVersion::majorMinor)
                    .filter(majorMinor -> !majorMinor.equals(serverVersion))
                    .ifPresent(gameVersionCandidates::add);
        }

        for (String gameVersion : gameVersionCandidates) {
            StringBuilder url = new StringBuilder(api + "/project/" + Json.pathEncode(slug) + "/version");
            url.append("?loaders=").append(Json.queryEncode("[\"" + loader + "\"]"));
            if (gameVersion != null) {
                url.append("&game_versions=").append(Json.queryEncode("[\"" + gameVersion + "\"]"));
            }
            List<JsonObject> versions;
            try {
                JsonArray answer = Json.array(downloader.getString(URI.create(url.toString())), NAME,
                        "version list for " + slug);
                versions = Json.objects(answer);
            } catch (Downloader.NotFoundException e) {
                throw new Downloader.DownloadException("Modrinth has no project '" + slug
                        + "'. /apm search " + slug + " also looks on Hangar.", e);
            }
            if (!versions.isEmpty()) {
                return versions;
            }
        }
        return List.of();
    }

    /** Modrinth returns versions newest first, but prefer a stable release over a beta/alpha. */
    private static JsonObject newest(List<JsonObject> versions) {
        return versions.stream()
                .filter(version -> "release".equals(Json.string(version, "version_type")))
                .findFirst()
                .orElse(versions.getFirst());
    }

    private static JsonObject pinned(List<JsonObject> versions, String wanted, String slug)
            throws Downloader.DownloadException {
        return versions.stream()
                .filter(version -> wanted.equalsIgnoreCase(Json.string(version, "version_number"))
                        || wanted.equalsIgnoreCase(Json.string(version, "id")))
                .findFirst()
                .orElseThrow(() -> new Downloader.DownloadException(
                        "'" + slug + "' has no version '" + wanted + "'."));
    }

    private static JsonObject primaryFile(JsonObject version, String slug)
            throws Downloader.DownloadException {
        List<JsonObject> files = Json.objects(version, "files");
        if (files.isEmpty()) {
            throw new Downloader.DownloadException(
                    "Modrinth returned a version of '" + slug + "' with no files attached.");
        }
        return files.stream()
                .filter(file -> "true".equals(Json.string(file, "primary")))
                .findFirst()
                .orElse(files.getFirst());
    }
}
