package de.raindancer.apm.core;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** What {@code /apm update --all} did, one entry per tracked plugin. */
public record UpdateReport(List<Entry> entries) {

    public enum Status {
        UPDATED("updated"),
        CURRENT("already current"),
        INCOMPATIBLE("not compatible"),
        SKIPPED("skipped"),
        FAILED("failed");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * @param detail what an operator should read next to the plugin's name: the version change, or why
     *               nothing was changed
     */
    public record Entry(String plugin, Status status, String detail) {
    }

    public UpdateReport {
        entries = List.copyOf(entries);
    }

    public List<Entry> with(Status status) {
        return entries.stream().filter(entry -> entry.status() == status).toList();
    }

    /** @return the entries that say more than "nothing to do", updates first */
    public List<Entry> notable() {
        return Stream.of(Status.UPDATED, Status.FAILED, Status.INCOMPATIBLE, Status.SKIPPED)
                .flatMap(status -> with(status).stream())
                .toList();
    }

    /** @return e.g. {@code 2 updated, 5 already current, 1 failed} */
    public String headline() {
        List<String> parts = new ArrayList<>();
        for (Status status : Status.values()) {
            int count = with(status).size();
            if (count > 0) {
                parts.add(count + " " + status.label());
            }
        }
        return parts.isEmpty() ? "nothing to update" : String.join(", ", parts);
    }

    public boolean needsRestart() {
        return !with(Status.UPDATED).isEmpty();
    }

    static String change(String from, String to) {
        String before = from == null ? "unknown" : from;
        String after = to == null ? "unknown" : to;
        return before.equals(after) ? after + " (new build)" : before + " → " + after;
    }
}
