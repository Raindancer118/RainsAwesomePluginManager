package de.raindancer.apm.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

import de.raindancer.apm.core.ApmConfig;

/**
 * Downloads files over HTTP(S) with the guard rails a package manager needs: enforced HTTPS,
 * a host allow list, a hard size cap that is checked while streaming (not just against the
 * advertised {@code Content-Length}), and optional checksum verification.
 *
 * <p>All methods block and must therefore be called off the main server thread.
 */
public final class Downloader {

    /** Marker for anything the user did wrong or a remote server refused. Message is user facing. */
    public static class DownloadException extends Exception {
        public DownloadException(String message) {
            super(message);
        }

        public DownloadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The server answered, but there is nothing at that address. */
    public static class NotFoundException extends DownloadException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    /**
     * @param file        where the payload landed
     * @param sha512      hex encoded SHA-512 of the payload
     * @param bytes       payload size
     * @param sourceUri   the URI the payload actually came from after redirects
     */
    public record Result(Path file, String sha512, long bytes, URI sourceUri) {
    }

    private final HttpClient client;
    private final ApmConfig config;
    private final String userAgent;

    public Downloader(ApmConfig config, String userAgent) {
        this.config = config;
        this.userAgent = userAgent;
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(config.connectTimeoutSeconds()))
                .build();
    }

    /**
     * Validates a user supplied download URL against the configured security policy.
     *
     * @throws DownloadException if the URL is malformed or the policy rejects it
     */
    public URI validate(String rawUrl) throws DownloadException {
        URI uri;
        try {
            uri = new URI(rawUrl.trim());
        } catch (URISyntaxException e) {
            throw new DownloadException("That is not a valid URL: " + e.getMessage(), e);
        }
        if (!uri.isAbsolute() || uri.getHost() == null) {
            throw new DownloadException("The URL needs a scheme and a host, e.g. https://example.com/plugin.jar");
        }

        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (config.requireHttps() && !scheme.equals("https")) {
            throw new DownloadException("Only HTTPS downloads are allowed. "
                    + "Set security.require-https to false in APM's config.yml to override this.");
        }
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new DownloadException("Unsupported URL scheme '" + scheme + "'.");
        }
        if (!config.isHostAllowed(uri.getHost())) {
            throw new DownloadException("Downloads from '" + uri.getHost()
                    + "' are blocked by security.allowed-hosts in APM's config.yml.");
        }
        return uri;
    }

    /**
     * Fetches a text body, used for the catalogues' JSON APIs.
     *
     * @throws DownloadException on any non-2xx response or transport failure
     */
    public String getString(URI uri) throws DownloadException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(config.readTimeoutSeconds()))
                .GET()
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                throw new NotFoundException("Not found (HTTP 404): " + uri);
            }
            if (response.statusCode() / 100 != 2) {
                throw new DownloadException("Request failed with HTTP " + response.statusCode() + ": " + uri);
            }
            return response.body();
        } catch (IOException e) {
            throw new DownloadException("Could not reach " + uri.getHost() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DownloadException("Download was interrupted.", e);
        }
    }

    /**
     * Streams a URI to {@code target}, enforcing the configured size cap while reading.
     *
     * @param expected optional hash the payload must match
     */
    public Result download(URI uri, Path target, Optional<Checksum> expected)
            throws DownloadException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("User-Agent", userAgent)
                .timeout(Duration.ofSeconds(config.readTimeoutSeconds()))
                .GET()
                .build();

        Path partial = target.resolveSibling(target.getFileName() + ".part");
        try {
            Files.createDirectories(target.getParent());
            Files.deleteIfExists(partial);

            HttpResponse<InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                response.body().close();
                throw new DownloadException("Download failed with HTTP " + response.statusCode() + ".");
            }

            long advertised = response.headers().firstValueAsLong("content-length").orElse(-1L);
            if (advertised > config.maxDownloadBytes()) {
                response.body().close();
                throw new DownloadException("File is " + megabytes(advertised) + " MB, which exceeds the "
                        + megabytes(config.maxDownloadBytes()) + " MB limit from config.yml.");
            }

            MessageDigest digest = Checksum.Algorithm.SHA512.digest();
            MessageDigest published = expected.isPresent()
                    && expected.get().algorithm() != Checksum.Algorithm.SHA512
                    ? expected.get().algorithm().digest() : null;
            long total = 0;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = response.body();
                 OutputStream out = Files.newOutputStream(partial)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > config.maxDownloadBytes()) {
                        throw new DownloadException("Download exceeded the "
                                + megabytes(config.maxDownloadBytes()) + " MB limit from config.yml.");
                    }
                    digest.update(buffer, 0, read);
                    if (published != null) {
                        published.update(buffer, 0, read);
                    }
                    out.write(buffer, 0, read);
                }
            }

            if (total == 0) {
                throw new DownloadException("The server returned an empty file.");
            }

            Checksum sha512 = Checksum.of(Checksum.Algorithm.SHA512, digest);
            Checksum actual = published == null
                    ? sha512 : Checksum.of(expected.get().algorithm(), published);
            if (expected.isPresent() && !expected.get().equals(actual)) {
                throw new DownloadException("Checksum mismatch — the downloaded file does not match "
                        + "the hash published by the source. Aborting for safety.");
            }

            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
            return new Result(target, sha512.hex(), total, response.uri());
        } catch (DownloadException e) {
            deleteQuietly(partial);
            throw e;
        } catch (IOException e) {
            deleteQuietly(partial);
            throw new DownloadException("Download failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            deleteQuietly(partial);
            Thread.currentThread().interrupt();
            throw new DownloadException("Download was interrupted.", e);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Nothing sensible to do; the .part file is cleaned up on the next attempt.
        }
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }
}
