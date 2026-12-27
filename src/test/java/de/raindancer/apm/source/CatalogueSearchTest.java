package de.raindancer.apm.source;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;

import de.raindancer.apm.util.Downloader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CatalogueSearchTest {

    @Test
    @DisplayName("each catalogue's best match comes before anyone's second best")
    void mixesByRank() {
        var result = CatalogueSearch.search(
                List.of(catalogue("modrinth", "a", "b", "c"), catalogue("hangar", "x")), "t", "26.3");

        assertThat(result.hits()).extracting(PluginSource.SearchResult::query)
                .containsExactly("modrinth:a", "hangar:x", "modrinth:b", "modrinth:c");
        assertThat(result.problems()).isEmpty();
    }

    @Test
    @DisplayName("a catalogue that is down is named, the other one still answers")
    void survivesOneBeingDown() {
        var result = CatalogueSearch.search(
                List.of(catalogue("modrinth"), catalogue("hangar", "x")), "t", "26.3");

        assertThat(result.hits()).extracting(PluginSource.SearchResult::query).containsExactly("hangar:x");
        assertThat(result.problems()).containsExactly("MODRINTH: down");
    }

    /** Without any slugs the catalogue fails. */
    private static PluginSource catalogue(String id, String... slugs) {
        return new PluginSource() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String displayName() {
                return id.toUpperCase(java.util.Locale.ROOT);
            }

            @Override
            public boolean handles(String query) {
                return false;
            }

            @Override
            public ResolvedDownload resolve(String query, String serverVersion) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<SearchResult> search(String query, String serverVersion)
                    throws Downloader.DownloadException {
                if (slugs.length == 0) {
                    throw new Downloader.DownloadException("down");
                }
                return Stream.of(slugs).map(slug -> new SearchResult(id, slug, slug, "", -1)).toList();
            }
        };
    }
}
