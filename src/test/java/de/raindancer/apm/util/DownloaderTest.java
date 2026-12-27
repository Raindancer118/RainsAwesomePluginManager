package de.raindancer.apm.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import de.raindancer.apm.support.FakeCatalogue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DownloaderTest {

    @TempDir
    Path temp;

    @ParameterizedTest
    @EnumSource(Checksum.Algorithm.class)
    @DisplayName("a payload is only kept when it matches the published hash, whichever kind that is")
    void verifiesChecksum(Checksum.Algorithm algorithm) throws Exception {
        try (FakeCatalogue server = new FakeCatalogue().answer("/a.jar", "payload")) {
            Path expected = Files.writeString(temp.resolve("expected"), "payload");
            Path target = temp.resolve("a.jar");
            URI uri = URI.create(server.url("/a.jar"));

            Downloader.Result result = FakeCatalogue.downloader()
                    .download(uri, target, Optional.of(Checksum.of(algorithm, expected)));
            assertThat(result.sha512())
                    .isEqualTo(Checksum.of(Checksum.Algorithm.SHA512, expected).hex());
            assertThat(target).hasContent("payload");

            Files.delete(target);
            Checksum wrong = new Checksum(algorithm, "00");
            assertThatThrownBy(() -> FakeCatalogue.downloader().download(uri, target, Optional.of(wrong)))
                    .isInstanceOf(Downloader.DownloadException.class)
                    .hasMessageContaining("Checksum mismatch");
            assertThat(temp).isDirectoryNotContaining("glob:**.{jar,part}");
        }
    }
}
