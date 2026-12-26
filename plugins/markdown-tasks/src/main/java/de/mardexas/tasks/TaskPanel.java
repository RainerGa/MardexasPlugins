package de.mardexas.tasks;

import de.richmarkdown.plugins.PluginContributions.Location;
import de.richmarkdown.plugins.UiCommand;
import de.richmarkdown.plugins.UiNode;
import de.richmarkdown.plugins.UiView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class TaskPanel {
    private static final int PAGE_SIZE = 30;
    private static final List<String> STATES = List.of("Offen", "Alle", "Erledigt");
    private static final List<String> DATES = List.of("Alle Termine", "Überfällig", "Heute", "Nächste 7 Tage", "Ohne Termin", "Wichtig");
    String state = STATES.getFirst();
    String date = DATES.getFirst();
    String query = "";
    String notice = "";
    boolean strike = true;
    boolean project;
    int page;
    final java.util.Map<String, TaskIndex.Task> actions = new java.util.HashMap<>();
    final java.util.Map<String, ProjectTasks.Match> projectActions = new java.util.HashMap<>();

    UiView view(TaskDocument document, List<ProjectTasks.Match> results, int caret) {
        var header = document.header;
        var items = document.index.items();
        long done = items.stream().filter(item -> item.task().completed()).count();
        var children = new ArrayList<UiNode>();
        actions.clear();
        projectActions.clear();
        children.add(leaf("summary", UiNode.Kind.LABEL, (items.size() - done) + " offen · " + done + " von " + items.size() + " erledigt", ""));
        children.add(leaf("progress", UiNode.Kind.PROGRESS, "Erledigte Aufgaben", items.isEmpty() ? "0" : Double.toString((double) done / items.size())));
        children.add(box("tools", UiNode.Kind.HBOX, List.of(button("new", "Als Aufgabe", !header.readOnly()),
                button("project", project ? "Dokument" : "Projektordner", true))));
        children.add(leaf("search", UiNode.Kind.TEXT_FIELD, "Aufgaben durchsuchen", query));
        children.add(options("state", "Aufgabenstatus", state, STATES));
        children.add(options("date", "Termin oder Priorität", date, DATES));
        if (!notice.isBlank()) children.add(leaf("notice", UiNode.Kind.LABEL, notice, ""));
        if (document.oversized() && !project) {
            children.add(leaf("limit", UiNode.Kind.LABEL, "Das Dokument überschreitet die Indexgrenze von 16 Mi UTF-16-Codeeinheiten.", ""));
        } else if (project) {
            projectRows(children, results);
        } else {
            if (document.partial) children.add(leaf("partial", UiNode.Kind.LABEL, "Indexgrenze erreicht. Angezeigt wird der erfasste Dokumentanfang.", ""));
            documentRows(children, items, caret, header.readOnly());
        }
        children.add(leaf("strike", UiNode.Kind.CHECK_BOX, "Erledigte Aufgaben durchstreichen", Boolean.toString(strike)));

        return new UiView(header.documentId(), "tasks", "Aufgaben", UiView.Dock.RIGHT, true,
                box("panel", UiNode.Kind.VBOX, children),
                List.of(command("new", "Absatz als Aufgabe", "Shortcut+Shift+J", !header.readOnly()),
                        command("toggle", "Aufgabe abhaken oder wieder öffnen", "Shortcut+Shift+X", !header.readOnly())),
                List.of());
    }

    private void documentRows(List<UiNode> children, List<TaskIndex.Item> source, int caret, boolean readOnly) {
        var criteria = new Criteria(state, date, query.toLowerCase(Locale.ROOT), LocalDate.now());
        var filtered = source.stream().filter(item -> criteria.matches(item.task(), item.section())).toList();
        var rows = new ArrayList<UiNode>();
        int start = start(filtered.size());
        String previous = null;
        for (var item : filtered.subList(start, Math.min(start + PAGE_SIZE, filtered.size()))) {
            var task = item.task();
            String key = Integer.toString(task.start());
            if (!item.section().equals(previous) && !item.section().isBlank()) {
                rows.add(leaf("section" + key, UiNode.Kind.BADGE, TaskIndex.label(item.section()), ""));
            } else if (!rows.isEmpty()) {
                rows.add(leaf("divider" + key, UiNode.Kind.SEPARATOR, "", ""));
            }
            previous = item.section();
            actions.put(key, task);
            String title = item.title();
            if (task.deadline() != null) {
                title = title.replaceFirst("(?<!\\S)@" + task.deadline() + "(?=\\s|$) ?", "").strip();
                if (title.isBlank()) title = "Leere Aufgabe";
            }
            String label = (caret >= task.start() && caret < task.end() ? "› " : "")
                    + (task.important() ? "★ " : "") + title + suffix(task);
            rows.add(box("line" + key, UiNode.Kind.HBOX, List.of(
                    new UiNode("check" + key, UiNode.Kind.CHECK_BOX,
                            label, Boolean.toString(task.completed()),
                            !readOnly, true, false, 0, 0, List.of(), List.of(), List.of(), List.of()),
                    button("jump" + key, "Zur Stelle", true))));
            var timing = new ArrayList<UiNode>();
            boolean editable = !readOnly && task.end() - task.start() <= TaskDocument.MAX_LINE;
            timing.add(new UiNode("due" + key, UiNode.Kind.DATE_PICKER, "Termin setzen",
                    task.deadline() == null ? "" : task.deadline().toString(), editable, true, false,
                    0, 0, List.of(), List.of(), List.of(), List.of()));
            if (task.deadline() != null) timing.add(button("clear" + key, "Entfernen", editable));
            rows.add(box("timing" + key, UiNode.Kind.HBOX, timing));
        }
        appendRows(children, rows, filtered.size(), start);
    }

    private void projectRows(List<UiNode> children, List<ProjectTasks.Match> results) {
        children.add(button("scan", "Ordner neu durchsuchen", true));
        var criteria = new Criteria(state, date, query.toLowerCase(Locale.ROOT), LocalDate.now());
        var filtered = results.stream().filter(match -> criteria.matches(match.task(), match.path())).toList();
        var rows = new ArrayList<UiNode>();
        int start = start(filtered.size());
        String previous = null;
        for (int i = start; i < Math.min(start + PAGE_SIZE, filtered.size()); i++) {
            var match = filtered.get(i);
            String key = Integer.toString(i);
            if (!match.path().equals(previous)) rows.add(leaf("file" + key, UiNode.Kind.BADGE, TaskIndex.label(match.path()), ""));
            previous = match.path();
            projectActions.put(key, match);
            rows.add(button("open" + key, (match.task().completed() ? "☑ " : "☐ ") + match.task().label() + suffix(match.task()), true));
        }
        appendRows(children, rows, filtered.size(), start);
    }

    private static String suffix(TaskIndex.Task task) {
        if (task.deadline() == null) return "";
        return !task.completed() && task.deadline().isBefore(LocalDate.now()) ? " · überfällig" : "";
    }

    private int start(int count) {
        page = Math.clamp(page, 0, Math.max(0, (count - 1) / PAGE_SIZE));
        return page * PAGE_SIZE;
    }

    private static void appendRows(List<UiNode> children, List<UiNode> rows, int count, int start) {
        if (rows.isEmpty()) children.add(leaf("empty", UiNode.Kind.LABEL, "Keine passenden Aufgaben.", ""));
        else children.add(box("results", UiNode.Kind.SCROLL, List.of(box("rows", UiNode.Kind.VBOX, rows))));
        if (count > PAGE_SIZE) {
            children.add(box("paging", UiNode.Kind.HBOX, List.of(button("previous", "‹", start > 0),
                    leaf("range", UiNode.Kind.LABEL, (start + 1) + "–" + Math.min(start + PAGE_SIZE, count) + " von " + count, ""),
                    button("next", "›", start + PAGE_SIZE < count))));
        }
    }

    private record Criteria(String state, String date, String query, LocalDate today) {
        boolean matches(TaskIndex.Task task, String context) {
            if (!state.equals("Alle") && task.completed() != state.equals("Erledigt")) return false;
            if (!query.isEmpty() && !task.label().toLowerCase(Locale.ROOT).contains(query)
                    && !context.toLowerCase(Locale.ROOT).contains(query)) return false;
            LocalDate due = task.deadline();
            return switch (date) {
                case "Überfällig" -> due != null && due.isBefore(today) && !task.completed();
                case "Heute" -> today.equals(due);
                case "Nächste 7 Tage" -> due != null && !due.isBefore(today) && due.isBefore(today.plusDays(7));
                case "Ohne Termin" -> due == null;
                case "Wichtig" -> task.important();
                default -> true;
            };
        }
    }

    private static UiCommand command(String id, String label, String shortcut, boolean enabled) {
        return new UiCommand(id, UiCommand.Kind.ACTION, "", "check", shortcut, UiCommand.MenuAnchor.PLUGINS,
                Set.of(Location.MENU, Location.PALETTE, Location.CONTEXT_MENU), new UiCommand.State(enabled, true, false, label, ""));
    }

    private static UiNode leaf(String id, UiNode.Kind kind, String label, String value) {
        return UiNode.leaf(id, kind, label, value);
    }

    private static UiNode options(String id, String label, String value, List<String> values) {
        return new UiNode(id, UiNode.Kind.COMBO_BOX, label, value, true, true, false,
                0, 0, values, List.of(), List.of(), List.of());
    }

    private static UiNode button(String id, String label, boolean enabled) {
        return new UiNode(id, UiNode.Kind.BUTTON, label, "", enabled, true, false,
                0, 0, List.of(), List.of(), List.of(), List.of());
    }

    private static UiNode box(String id, UiNode.Kind kind, List<UiNode> content) {
        return new UiNode(id, kind, "", "", true, true, false, 0, 0, List.of(), List.of(), List.of(), content);
    }
}
