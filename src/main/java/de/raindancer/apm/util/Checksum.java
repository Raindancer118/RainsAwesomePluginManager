package de.raindancer.apm.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * A publisher's file hash. Modrinth publishes SHA-512, Hangar SHA-256.
 *
 * @param hex lower-case hex digest
 */
public record Checksum(Algorithm algorithm, String hex) {

    public enum Algorithm {
        SHA256("SHA-256"),
        SHA512("SHA-512");

        private final String jcaName;

        Algorithm(String jcaName) {
            this.jcaName = jcaName;
        }

        public MessageDigest digest() {
            try {
                return MessageDigest.getInstance(jcaName);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("This JVM has no " + jcaName + " implementation.", e);
            }
        }
    }

    public Checksum {
        hex = hex.toLowerCase(Locale.ROOT);
    }

    public static Checksum of(Algorithm algorithm, MessageDigest finished) {
        return new Checksum(algorithm, HexFormat.of().formatHex(finished.digest()));
    }

    public static Checksum of(Algorithm algorithm, Path file) throws IOException {
        MessageDigest digest = algorithm.digest();
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return of(algorithm, digest);
    }

    /** @return whether {@code file} has exactly the content this hash was published for */
    public boolean matches(Path file) throws IOException {
        return equals(of(algorithm, file));
    }
}
