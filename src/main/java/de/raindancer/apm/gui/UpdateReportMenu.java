package de.raindancer.apm.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import de.raindancer.apm.core.ApmService;
import de.raindancer.apm.core.UpdateReport;
import de.raindancer.apm.util.Msg;
import org.bukkit.Material;

/** The result of updating everything: what changed first, what stayed as it was last. */
public final class UpdateReportMenu extends ApmMenu {

    private final ApmService service;
    private final MenuManager menus;
    private final ApmMenu parent;
    private final UpdateReport report;

    public UpdateReportMenu(ApmService service, MenuManager menus, ApmMenu parent, UpdateReport report) {
        super(6, MenuManager.title("apm", "update report"));
        this.service = service;
        this.menus = menus;
        this.parent = parent;
        this.report = report;
    }

    @Override
    public ApmMenu parent() {
        return parent;
    }

    @Override
    public void render() {
        clear();
        fillFooterBackground();

        List<UpdateReport.Entry> entries = new ArrayList<>(report.notable());
        entries.addAll(report.with(UpdateReport.Status.CURRENT));
        Set<String> known = service.registry().names();
        int room = size() - 9;
        for (int slot = 0; slot < Math.min(room, entries.size()); slot++) {
            UpdateReport.Entry entry = entries.get(slot);
            if (slot == room - 1 && entries.size() > room) {
                set(slot, Icon.of(Material.PAPER)
                        .title("<" + Msg.MUTED + "><count> more",
                                Msg.arg("count", String.valueOf(entries.size() - slot)))
                        .build());
                break;
            }
            Icon icon = Icon.of(material(entry.status()))
                    .title("<" + colour(entry.status()) + "><bold><name></bold>",
                            Msg.arg("name", entry.plugin()))
                    .lore("<status>", Msg.arg("status", entry.status().label()))
                    .lore(Msg.wrapLore(entry.detail(), 44, Msg.TEXT));
            boolean present = known.contains(entry.plugin());
            if (present) {
                icon.blank().action("Open <name>", Msg.arg("name", entry.plugin()));
            }
            set(slot, icon.build(), (player, click) -> {
                if (present) {
                    menus.open(player, new PluginDetailMenu(service, menus, this, entry.plugin()));
                }
            });
        }

        if (report.needsRestart()) {
            set(size() - 5, Icon.of(Material.REDSTONE_TORCH)
                    .title("<" + Msg.WARN + "><bold>Restart the server</bold>")
                    .lore("The updated plugins are stopped until then.")
                    .blank()
                    .action("Open the restart screen")
                    .build(), (player, click) -> menus.open(player, new RestartMenu(service, menus, this)));
        }

        drawBackOrClose(menus, size() - 1);
    }

    public static String colour(UpdateReport.Status status) {
        return switch (status) {
            case UPDATED -> Msg.OK;
            case CURRENT -> Msg.MUTED;
            case INCOMPATIBLE, SKIPPED -> Msg.WARN;
            case FAILED -> Msg.BAD;
        };
    }

    private static Material material(UpdateReport.Status status) {
        return switch (status) {
            case UPDATED -> Material.LIME_DYE;
            case CURRENT -> Material.GRAY_DYE;
            case INCOMPATIBLE, SKIPPED -> Material.YELLOW_DYE;
            case FAILED -> Material.RED_DYE;
        };
    }
}
