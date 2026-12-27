package de.raindancer.apm.source;

import java.util.ArrayList;
import java.util.List;

import de.raindancer.apm.util.Downloader;

/** Asks every catalogue and mixes the answers. One being down does not hide the others. */
public final class CatalogueSearch {

    /**
     * @param hits     each catalogue's best match first, then each one's second best, and so on
     * @param problems one readable line per catalogue that did not answer
     */
    public record Result(List<PluginSource.SearchResult> hits, List<String> problems) {
        public Result {
            hits = List.copyOf(hits);
            problems = List.copyOf(problems);
        }
    }

    private CatalogueSearch() {
    }

    public static Result search(List<PluginSource> catalogues, String term, String serverVersion) {
        List<List<PluginSource.SearchResult>> answers = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (PluginSource catalogue : catalogues) {
            try {
                answers.add(catalogue.search(term, serverVersion));
            } catch (Downloader.DownloadException e) {
                problems.add(catalogue.displayName() + ": " + e.getMessage());
            }
        }

        List<PluginSource.SearchResult> mixed = new ArrayList<>();
        int longest = answers.stream().mapToInt(List::size).max().orElse(0);
        for (int rank = 0; rank < longest; rank++) {
            for (List<PluginSource.SearchResult> answer : answers) {
                if (rank < answer.size()) {
                    mixed.add(answer.get(rank));
                }
            }
        }
        return new Result(mixed, problems);
    }
}
