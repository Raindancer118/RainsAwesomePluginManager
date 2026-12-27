package de.raindancer.apm.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.raindancer.apm.support.FakeCatalogue;
import de.raindancer.apm.util.Checksum;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ModrinthSourceTest {

    private static final String PAPER = "?loaders=%5B%22paper%22%5D";

    private FakeCatalogue modrinth;
    private ModrinthSource source;

    @BeforeEach
    void start() throws Exception {
        modrinth = new FakeCatalogue();
        source = new ModrinthSource(FakeCatalogue.downloader(), "paper", modrinth.url("/v2"));
    }

    @AfterEach
    void stop() {
        modrinth.close();
    }

    @ParameterizedTest
    @CsvSource({"luckperms,true", "modrinth:luckperms,true",
            "https://modrinth.com/plugin/luckperms,true",
            "https://cdn.modrinth.com/data/x/versions/y/LuckPerms.jar,false",
            "https://example.com/plugin/luckperms,false", "https://modrinth.com/user/x,false"})
    @DisplayName("claims bare slugs, its prefix and links to its project pages")
    void handles(String query, boolean expected) {
        assertThat(source.handles(query)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"luckperms", "modrinth:luckperms", "https://modrinth.com/plugin/luckperms"})
    @DisplayName("takes the newest release over a newer beta, falling back to major.minor")
    void resolves(String query) throws Exception {
        modrinth.answer("/v2/project/luckperms/version" + PAPER + "&game_versions=%5B%2226.3.1%22%5D", "[]")
                .answer("/v2/project/luckperms/version" + PAPER + "&game_versions=%5B%2226.3%22%5D",
                        "[" + version("c", "5.6-beta", "beta") + "," + version("b", "5.5", "release") + "]");

        ResolvedDownload resolved = source.resolve(query, "26.3.1");

        assertThat(resolved.versionName()).contains("5.5");
        assertThat(resolved.versionId()).contains("b");
        assertThat(resolved.projectId()).contains("P");
        assertThat(resolved.fileName()).isEqualTo("LuckPerms-5.5.jar");
        assertThat(resolved.checksum()).contains(new Checksum(Checksum.Algorithm.SHA512, "cd".repeat(64)));
        assertThat(resolved.declaredGameVersions()).containsExactly("26.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"luckperms@5.4", "modrinth:luckperms@a",
            "https://modrinth.com/plugin/luckperms/version/5.4"})
    @DisplayName("a pin matches the version number or its id and ignores the game version")
    void resolvesPinned(String query) throws Exception {
        modrinth.answer("/v2/project/luckperms/version" + PAPER,
                "[" + version("b", "5.5", "release") + "," + version("a", "5.4", "release") + "]");

        assertThat(source.resolve(query, "26.3").versionName()).contains("5.4");
    }

    @Test
    @DisplayName("an unknown project points to the search, which also covers Hangar")
    void unknownProject() {
        assertThatThrownBy(() -> source.resolve("nope", "26.3"))
                .hasMessageContaining("no project 'nope'").hasMessageContaining("Hangar");
    }

    @Test
    @DisplayName("search hits carry the catalogue they came from")
    void search() throws Exception {
        modrinth.answer("/v2/search?limit=10&index=relevance&query=luck&facets="
                        + "%5B%5B%22project_type%3Aplugin%22%5D%2C%5B%22categories%3Apaper%22%5D%5D",
                "{\"hits\":[{\"slug\":\"luckperms\",\"title\":\"LuckPerms\",\"downloads\":5}]}");

        assertThat(source.search("luck", "26.3")).containsExactly(
                new PluginSource.SearchResult("modrinth", "luckperms", "LuckPerms", "", 5));
    }

    private static String version(String id, String number, String type) {
        return """
                {"id":"%s","project_id":"P","version_number":"%s","version_type":"%s",
                 "game_versions":["26.3"],"files":[
                 {"primary":false,"filename":"sources.jar","url":"https://cdn/x-sources.jar"},
                 {"primary":true,"filename":"LuckPerms-%s.jar","url":"https://cdn/x.jar",
                  "hashes":{"sha512":"%s"}}]}
                """.formatted(id, number, type, number, "cd".repeat(64));
    }
}
