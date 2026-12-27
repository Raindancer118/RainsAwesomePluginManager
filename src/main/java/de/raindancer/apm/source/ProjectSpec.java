package de.raindancer.apm.source;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;

import de.raindancer.apm.util.Downloader;

/**
 * Which project, and optionally which exact version of it, a query means.
 *
 * @param version the pinned version, or null for the newest one that fits
 */
record ProjectSpec(String slug, String version) {

    /** Reads {@code slug} or {@code slug@version}. */
    static ProjectSpec parse(String spec, String catalogue) throws Downloader.DownloadException {
        String trimmed = spec.trim();
        int at = trimmed.lastIndexOf('@');
        ProjectSpec parsed = at > 0
                ? new ProjectSpec(trimmed.substring(0, at), trimmed.substring(at + 1))
                : new ProjectSpec(trimmed, null);
        return parsed.validated(catalogue);
    }

    ProjectSpec validated(String catalogue) throws Downloader.DownloadException {
        // Everything the catalogues allow in a slug; no slash, so it cannot leave its path segment.
        if (!slug.matches("[A-Za-z0-9_!@$()`.+,\"\\-']{1,64}") || slug.matches("\\.+")) {
            throw new Downloader.DownloadException(
                    "'" + slug + "' is not a valid " + catalogue + " project slug or id.");
        }
        if (version != null && version.isBlank()) {
            throw new Downloader.DownloadException("There is no version after the '@' in '" + slug + "@'.");
        }
        return this;
    }

    static boolean hasPrefix(String query, String prefix) {
        return query.toLowerCase(Locale.ROOT).startsWith(prefix);
    }

    /** @return the decoded path segments of {@code query} if it is a link to {@code host} */
    static Optional<String[]> pageSegments(String query, String host) {
        if (!hasPrefix(query, "https://") && !hasPrefix(query, "http://")) {
            return Optional.empty();
        }
        try {
            URI uri = URI.create(query.trim());
            if (!host.equalsIgnoreCase(uri.getHost()) || uri.getPath() == null) {
                return Optional.empty();
            }
            return Optional.of(uri.getPath().replaceFirst("^/+", "").split("/+"));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
