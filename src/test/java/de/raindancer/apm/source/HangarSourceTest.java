package de.raindancer.apm.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.raindancer.apm.support.FakeCatalogue;
import de.raindancer.apm.util.Checksum;
import de.raindancer.apm.util.Downloader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HangarSourceTest {

    private static final String SHA256 = "ab".repeat(32);

    private FakeCatalogue hangar;
    private HangarSource source;

    @BeforeEach
    void start() throws Exception {
        hangar = new FakeCatalogue();
        source = new HangarSource(FakeCatalogue.downloader(), hangar.url("/api/v1"));
    }

    @AfterEach
    void stop() {
        hangar.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"hangar:Chunky", "HANGAR:chunky@1.5.0",
            "https://hangar.papermc.io/pop4959/Chunky",
            "https://hangar.papermc.io/pop4959/Chunky/versions/1.5.0"})
    @DisplayName("claims its prefix and links to its project pages")
    void handles(String query) {
        assertThat(source.handles(query)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunky", "modrinth:chunky", "https://example.com/pop4959/Chunky",
            "https://hangar.papermc.io/", "https://hangar.papermc.io/pop4959",
            "https://hangar.papermc.io/api/v1/projects/Chunky/versions/1.5.0/PAPER/download",
            "https://hangarcdn.papermc.io/plugins/pop4959/Chunky/versions/1.5.0/PAPER/Chunky.jar"})
    @DisplayName("leaves bare slugs, other sites and direct downloads to the other sources")
    void leavesOthersAlone(String query) {
        assertThat(source.handles(query)).isFalse();
    }

    @Test
    @DisplayName("takes the newest release for the running version, with its SHA-256")
    void resolvesNewestRelease() throws Exception {
        hangar.answer(versions("Chunky", "26.3", true),
                page(version(11, "1.5.123", "Release", ""), version(10, "1.5.120", "Release", "")));

        ResolvedDownload resolved = source.resolve("hangar:Chunky", "26.3");

        assertThat(resolved.versionName()).contains("1.5.123");
        assertThat(resolved.versionId()).contains("11");
        assertThat(resolved.projectId()).contains("4");
        assertThat(resolved.sourceId()).isEqualTo("hangar");
        assertThat(resolved.fileName()).isEqualTo("Chunky-1.5.123.jar");
        assertThat(resolved.checksum()).contains(new Checksum(Checksum.Algorithm.SHA256, SHA256));
        assertThat(resolved.uri().toString()).isEqualTo(hangar.url("/cdn/Chunky-1.5.123.jar"));
        assertThat(hangar.requests()).hasSize(1);
    }

    @Test
    @DisplayName("falls back from the patch version to major.minor")
    void fallsBackToMajorMinor() throws Exception {
        hangar.answer(versions("Chunky", "26.3.1", true), page())
                .answer(versions("Chunky", "26.3.1", false), page())
                .answer(versions("Chunky", "26.3", true), page(version(11, "1.5.123", "Release", "")));

        assertThat(source.resolve("hangar:Chunky", "26.3.1").versionName()).contains("1.5.123");
    }

    @Test
    @DisplayName("without a Release channel, a stable channel wins over a newer unstable one")
    void prefersStableChannels() throws Exception {
        hangar.answer(versions("Odd", "26.3", true), page())
                .answer(versions("Odd", "26.3", false), page(
                        version(3, "3.0-beta", "Beta", "\"UNSTABLE\""),
                        version(2, "2.0", "Stable", "")));

        assertThat(source.resolve("hangar:Odd", "26.3").versionName()).contains("2.0");
    }

    @Test
    @DisplayName("takes an unstable build when there is nothing else")
    void takesUnstableAsLastResort() throws Exception {
        hangar.answer(versions("Odd", "26.3", true), page())
                .answer(versions("Odd", "26.3", false), page(
                        version(3, "3.0-beta", "Beta", "\"UNSTABLE\"")));

        assertThat(source.resolve("hangar:Odd", "26.3").versionName()).contains("3.0-beta");
    }

    @ParameterizedTest
    @CsvSource({
            "hangar:ViaVersion@5.13.3-SNAPSHOT+1184",
            "https://hangar.papermc.io/ViaVersion/ViaVersion/versions/5.13.3-SNAPSHOT+1184",
            "https://hangar.papermc.io/ViaVersion/ViaVersion/versions/5.13.3-SNAPSHOT%2B1184"})
    @DisplayName("a pinned version is fetched by name, plus signs included")
    void resolvesPinned(String query) throws Exception {
        hangar.answer("/api/v1/projects/ViaVersion/versions/5.13.3-SNAPSHOT%2B1184",
                version(7, "5.13.3-SNAPSHOT+1184", "Snapshot", ""));

        assertThat(source.resolve(query, "26.3").versionId()).contains("7");
    }

    @Test
    @DisplayName("an externally hosted jar is used, but has no checksum")
    void externalJar() throws Exception {
        hangar.answer(versions("Ext", "26.3", true),
                page(external("https://github.com/x/y/releases/download/1/Ext.jar")));

        ResolvedDownload resolved = source.resolve("hangar:Ext", "26.3");

        assertThat(resolved.uri().toString())
                .isEqualTo("https://github.com/x/y/releases/download/1/Ext.jar");
        assertThat(resolved.fileName()).isEqualTo("Ext.jar");
        assertThat(resolved.checksum()).isEmpty();
    }

    @Test
    @DisplayName("an external web page is named instead of being downloaded as a jar")
    void externalPage() {
        hangar.answer(versions("Essentials", "26.3", true),
                page(external("https://github.com/EssentialsX/Essentials/releases/tag/2.22.1")));

        assertThatThrownBy(() -> source.resolve("hangar:Essentials", "26.3"))
                .isInstanceOf(Downloader.DownloadException.class)
                .hasMessageContaining("https://github.com/EssentialsX/Essentials/releases/tag/2.22.1")
                .hasMessageContaining("/apm install <url>");
    }

    @Test
    @DisplayName("an unknown project, an unknown version and an incompatible project read differently")
    void failuresAreDistinguishable() {
        hangar.answer(versions("Old", "26.3", true), page())
                .answer(versions("Old", "26.3", false), page());

        assertThatThrownBy(() -> source.resolve("hangar:Nope", "26.3"))
                .hasMessageContaining("no project 'Nope'");
        assertThatThrownBy(() -> source.resolve("hangar:Old@9", "26.3"))
                .hasMessageContaining("'Old' has no version '9'");
        assertThatThrownBy(() -> source.resolve("hangar:Old", "26.3"))
                .hasMessageContaining("no Paper build of 'Old' for Minecraft 26.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hangar:", "hangar:../../etc", "hangar:a/b/c", "hangar:a b", "hangar:x@"})
    @DisplayName("malformed slugs never reach the network")
    void rejectsBadSlugs(String query) {
        assertThatThrownBy(() -> source.resolve(query, "26.3"))
                .isInstanceOf(Downloader.DownloadException.class);
        assertThat(hangar.requests()).isEmpty();
    }

    @Test
    @DisplayName("search hits can be installed by their query")
    void search() throws Exception {
        hangar.answer("/api/v1/projects?platform=PAPER&limit=10&query=chunk+gen", """
                {"result":[{"name":"Chunky","namespace":{"owner":"pop4959","slug":"Chunky"},
                 "stats":{"downloads":84200},"description":"Pre-generates chunks"},
                 {"name":"broken"}]}""");

        assertThat(source.search("chunk gen", "26.3")).containsExactly(new PluginSource.SearchResult(
                "hangar", "Chunky", "Chunky", "Pre-generates chunks", 84200));
        assertThat(source.search("chunk gen", "26.3").getFirst().query()).isEqualTo("hangar:Chunky");
    }

    @Test
    @DisplayName("garbage from the server is a readable error")
    void malformedJson() {
        hangar.answer(versions("Chunky", "26.3", true), "<html>maintenance</html>");

        assertThatThrownBy(() -> source.resolve("hangar:Chunky", "26.3"))
                .isInstanceOf(Downloader.DownloadException.class)
                .hasMessageContaining("Hangar");
    }

    private static String versions(String slug, String gameVersion, boolean release) {
        return "/api/v1/projects/" + slug + "/versions?platform=PAPER&limit=25&platformVersion="
                + gameVersion + (release ? "&channel=Release" : "");
    }

    private static String page(String... versions) {
        return "{\"result\":[" + String.join(",", versions) + "]}";
    }

    private String version(int id, String name, String channel, String flags) {
        String file = "Chunky-" + name + ".jar";
        return """
                {"id":%d,"projectId":4,"name":"%s","channel":{"name":"%s","flags":[%s]},
                 "downloads":{"PAPER":{"fileInfo":{"name":"%s","sha256Hash":"%s"},
                 "externalUrl":null,"downloadUrl":"%s"}},
                 "platformDependencies":{"PAPER":["26.2","26.3"]}}
                """.formatted(id, name, channel, flags, file, SHA256,
                        hangar.url("/cdn/" + file.replace("+", "%2B")));
    }

    private static String external(String url) {
        return """
                {"id":1,"projectId":2,"name":"1","channel":{"name":"Release","flags":[]},
                 "downloads":{"PAPER":{"fileInfo":null,"externalUrl":"%s","downloadUrl":null}}}
                """.formatted(url);
    }
}
