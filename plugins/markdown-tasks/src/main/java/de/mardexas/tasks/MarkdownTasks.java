package de.mardexas.tasks;

import de.richmarkdown.plugins.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

public final class MarkdownTasks implements PluginV2 {
    private final Map<String, Session> documents = new HashMap<>();
    private PluginContextV2 host;

    @Override public CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities capabilities) {
        host = context;
        return done();
    }

    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of(new PluginContributions.Command("tasks", "Aufgaben anzeigen",
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.PALETTE))));
    }

    @Override public CompletionStage<Void> onShowView(String documentId) {
        return execute(new PluginCommand("tasks", documentId));
    }

    @Override public CompletionStage<Void> execute(PluginCommand command) {
        var session = session(command.documentId());
        return tolerate(session.document.update(command.documentId(), null).thenCompose(ignored -> session.render(true)));
    }

    @Override public CompletionStage<Void> onDocumentEventV2(DocumentEventV2 event) {
        if (event.kind() == DocumentEventV2.Kind.CLOSED) {
            documents.remove(event.documentId());
            return done();
        }
        var session = session(event.documentId());
        session.caret = event.caret();
        session.selectionStart = event.selectionStart();
        session.selectionEnd = event.selectionEnd();
        if (event.kind() == DocumentEventV2.Kind.CARET_MOVED || event.kind() == DocumentEventV2.Kind.SELECTION_CHANGED) {
            return session.scrollWidgets();
        }
        return tolerate(session.document.update(event.documentId(), event)
                .thenCompose(changed -> changed ? session.render(true) : done()));
    }

    @Override public CompletionStage<Void> onWidgetAction(WidgetActionEvent event) {
        var session = session(event.documentId());
        var header = session.document.header;
        if (header == null || header.revision() != event.revision()) return done();
        if (!event.widgetId().startsWith("t")) return done();
        return tolerate(session.toggle(session.task(event.widgetId().substring(1)), event.selected()));
    }

    @Override public CompletionStage<Void> onUiEvent(UiEvent event) {
        return tolerate(session(event.documentId()).action(event));
    }

    @Override public CompletionStage<EditorHooks.Result> onEditorHook(EditorHooks.Request request) {
        var session = session(request.documentId());
        return session.key(request).handle((executed, failure) ->
                failure == null && executed ? new EditorHooks.Result(true, true, "", "") : EditorHooks.Result.declined());
    }

    @Override public void close() {
        documents.clear();
        host = null;
    }

    private Session session(String id) { return documents.computeIfAbsent(id, Session::new); }

    private static CompletionStage<Void> done() { return CompletableFuture.completedFuture(null); }

    private static CompletionStage<Void> tolerate(CompletionStage<Void> operation) {
        return operation.exceptionally(error -> {
            Throwable cause = error;
            while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof ConcurrentModificationException || cause instanceof SecurityException) return null;
            throw new java.util.concurrent.CompletionException(cause);
        });
    }

    private final class Session {
        final String id;
        final TaskDocument document = new TaskDocument(host);
        final TaskPanel panel = new TaskPanel();
        final ProjectTasks project = new ProjectTasks(host);
        List<ProjectTasks.Match> results = List.of();
        int caret;
        int selectionStart;
        int selectionEnd;
        int widgetAnchor;
        long panelRevision = -1;
        boolean hooks;

        Session(String id) { this.id = id; }

        CompletionStage<Void> render(boolean redrawDocument) {
            var header = document.header;
            CompletionStage<Void> registration = done();
            if (!hooks && host.capabilities().supports("editor.keyhooks")) {
                var contexts = List.of(new EditorHooks.Pattern("[ ]", false, false),
                        new EditorHooks.Pattern("[x]", false, false), new EditorHooks.Pattern("[X]", false, false));
                registration = host.registerHooks(new EditorHooks.Registration(id, List.of(), contexts,
                        Set.of(EditorHooks.Key.ENTER, EditorHooks.Key.TAB, EditorHooks.Key.SHIFT_TAB),
                        false, Set.of(), 750, EditorHooks.TimeoutPolicy.ALLOW)).thenRun(() -> hooks = true);
            }
            return registration.thenCompose(ignored -> {
                if (!host.capabilities().supports("ui.panels")) return done();
                var view = panel.view(document, results, caret);
                panelRevision = header.revision();
                return host.publishUiView(view);
            }).thenCompose(ignored -> redrawDocument ? widgets() : done());
        }

        CompletionStage<Void> scrollWidgets() {
            if (document.header == null || Math.abs((long) caret - widgetAnchor) < 4096) return done();
            return tolerate(host.readDocumentRange(id, 0, 0).thenCompose(header ->
                    header.revision() == document.header.revision() ? widgets() : done()));
        }

        CompletionStage<Void> widgets() {
            var header = document.header;
            widgetAnchor = caret;
            var visible = document.index.around(caret);
            CompletionStage<Void> installed = done();
            if (host.capabilities().supports("editor.widgets")) {
                var widgets = visible.stream().map(task -> new EditorWidgetContribution.Widget(
                        "t" + task.start(), task.start(), EditorWidgetContribution.Kind.CHECKBOX, "",
                        task.completed(), !header.readOnly(), task.completed() ? "Aufgabe wieder öffnen" : "Aufgabe erledigen")).toList();
                installed = host.replaceWidgets(new EditorWidgetContribution(id, header.revision(), widgets));
            }
            if (!host.capabilities().supports("editor.overlays")) return installed;
            var ranges = new ArrayList<EditorOverlays.Range>();
            for (var task : visible) {
                if (host.capabilities().supports("editor.widgets")) {
                    ranges.add(new EditorOverlays.Range(task.marker() - 1, task.marker() + 2, 0, "", "",
                            EditorOverlays.UnderlineStyle.NONE, false, 0, ""));
                }
                if (panel.strike && task.completed() && task.prefixEnd() < task.end()) {
                    ranges.add(new EditorOverlays.Range(task.prefixEnd(), task.end(), 0, "", "",
                            EditorOverlays.UnderlineStyle.NONE, true, 0.8, ""));
                }
            }
            return installed.thenCompose(ignored -> host.replaceOverlays(new EditorOverlays(id, header.revision(), "completed", false, ranges)));
        }

        TaskIndex.Task task(String key) {
            try {
                return document.index.lookup(Integer.parseInt(key), true);
            } catch (NumberFormatException invalid) {
                return null;
            }
        }

        TaskIndex.Task taskAt(int position) {
            var task = document.index.lookup(position, false);
            if (task == null) return null;
            return position < task.end() || position == document.header.totalLength() && position == task.end() ? task : null;
        }

        CompletionStage<Void> action(UiEvent event) {
            if (!event.viewId().equals("tasks") || document.header == null) return done();
            String control = event.controlId();
            if (control.startsWith("check")) {
                var task = panel.actions.get(control.substring(5));
                return currentPanel(() -> toggle(task, Boolean.parseBoolean(event.values().get(control))));
            }
            if (control.startsWith("due") || control.startsWith("clear")) {
                boolean clear = control.startsWith("clear");
                var task = panel.actions.get(control.substring(clear ? 5 : 3));
                LocalDate date;
                try {
                    String value = event.values().get(control);
                    if (!clear && (value == null || value.length() != 10)) return done();
                    date = clear ? null : LocalDate.parse(value);
                } catch (java.time.format.DateTimeParseException invalid) { return done(); }
                return currentPanel(() -> setDeadline(task, date));
            }
            if (control.startsWith("jump")) {
                var task = panel.actions.get(control.substring(4));
                return currentPanel(() -> task == null ? done() : reveal(task.start()));
            }
            if (control.startsWith("open")) {
                var match = panel.projectActions.get(control.substring(4));
                return match == null ? done() : feedback(project.open(id, match), "Die Datei konnte nicht geöffnet werden.");
            }
            switch (control) {
                case "new" -> { return withCaret(position -> create(position)); }
                case "toggle" -> { return withCaret(position -> {
                    var task = taskAt(position);
                    return toggle(task, task != null && !task.completed());
                }); }
                case "state" -> { panel.state = event.values().getOrDefault(control, panel.state); panel.page = 0; }
                case "date" -> { panel.date = event.values().getOrDefault(control, panel.date); panel.page = 0; }
                case "search" -> { panel.query = TaskIndex.label(event.values().getOrDefault(control, panel.query)); panel.page = 0; }
                case "previous" -> panel.page--;
                case "next" -> panel.page++;
                case "strike" -> { panel.strike = Boolean.parseBoolean(event.values().get(control)); return render(true); }
                case "project" -> {
                    panel.project = !panel.project;
                    panel.page = 0;
                    panel.notice = "";
                    if (panel.project) return scanProject();
                    results = List.of();
                }
                case "scan" -> { return scanProject(); }
                default -> { return done(); }
            }
            return render(false);
        }

        CompletionStage<Void> scanProject() {
            results = List.of();
            panel.notice = "Projektordner wird durchsucht …";
            return render(false).thenCompose(ignored -> project.scan(id)).handle((scan, error) -> {
                if (error != null) panel.notice = "Wähle unter „Plugins verwalten“ einen freigegebenen Projektordner.";
                else {
                    results = scan.matches();
                    panel.notice = results.size() + " Aufgaben im Projekt"
                            + (scan.skipped() == 0 ? "" : " · " + scan.skipped() + " Dateien übersprungen")
                            + (scan.complete() ? "" : " · Suchgrenze erreicht");
                }
                return null;
            }).thenCompose(ignored -> render(false));
        }

        CompletionStage<Void> feedback(CompletionStage<Void> operation, String message) {
            return operation.exceptionallyCompose(error -> {
                panel.notice = message;
                return render(false);
            });
        }

        CompletionStage<Void> currentPanel(java.util.function.Supplier<CompletionStage<Void>> action) {
            return host.readDocumentRange(id, 0, 0).thenCompose(header ->
                    header.revision() == panelRevision ? action.get() : done());
        }

        CompletionStage<Void> withCaret(java.util.function.IntFunction<CompletionStage<Void>> action) {
            return document.update(id, null).thenCompose(ignored -> host.readDocumentCaret(id)).thenCompose(position ->
                    position.revision() == document.header.revision() ? action.apply(position.position()) : done());
        }

        CompletionStage<Void> reveal(int position) {
            return host.executeDocumentCommand(new DocumentCommand(id, document.header.revision(),
                    DocumentCommand.Kind.SELECT_RANGE, position, position)).thenCompose(result ->
                    host.executeDocumentCommand(new DocumentCommand(id, result.revision(),
                            DocumentCommand.Kind.REVEAL_POSITION, position, position))).thenApply(ignored -> null);
        }

        CompletionStage<Void> toggle(TaskIndex.Task task, boolean checked) {
            if (task == null || document.header.readOnly() || checked == task.completed()) return done();
            return change(new TextEdit(task.marker(), task.marker() + 1, checked ? "x" : " "));
        }

        CompletionStage<Void> setDeadline(TaskIndex.Task task, LocalDate date) {
            if (task == null || document.header.readOnly() || java.util.Objects.equals(date, task.deadline())
                    || task.end() - task.start() > TaskDocument.MAX_LINE) return done();
            return document.read(document.header, task.start(), task.end()).thenCompose(slice -> {
                if (slice.start() != task.start() || slice.text().length() != task.end() - task.start()) return done();
                var edit = TaskIndex.deadlineEdit(task, slice.text(), date);
                if (task.end() - task.start() + edit.text().length() - (edit.end() - edit.start()) > TaskDocument.MAX_LINE) {
                    panel.notice = "Zum Setzen eines Termins bitte die Aufgabenzeile kürzen.";
                    return render(false);
                }
                return change(edit);
            });
        }

        CompletionStage<Void> change(TextEdit edit) {
            long previous = document.header.revision();
            var delta = new DocumentEventV2.TextDelta(edit.start(), edit.end() - edit.start(), edit.text().length());
            return edit(List.of(edit))
                    .thenCompose(revision -> document.update(id, new DocumentEventV2(id, revision,
                            DocumentEventV2.Kind.CHANGED, List.of(delta),
                            caret, selectionStart, selectionEnd, previous)))
                    .thenCompose(changed -> changed ? render(true) : done());
        }

        CompletionStage<Void> create(int position) {
            var header = document.header;
            if (header.readOnly() || document.oversized()) return done();
            int first = selectionEnd > selectionStart ? selectionStart : position;
            int last = selectionEnd > first ? selectionEnd : first + 1;
            return document.read(header, Math.max(0, first - 4096), first).thenCompose(prefix -> {
                int newline = prefix.text().lastIndexOf('\n');
                if (newline < 0 && prefix.start() > 0) return done();
                int start = prefix.start() + newline + 1;
                return collectInsertions(start, last, new ArrayList<>()).thenCompose(edits ->
                        edits.isEmpty() ? done() : edit(edits).thenApply(ignored -> null));
            });
        }

        CompletionStage<List<TextEdit>> collectInsertions(int start, int end, List<TextEdit> edits) {
            var header = document.header;
            return host.readStructure(new DocumentStructure.Query(id, header.revision(), start, 128)).thenCompose(page -> {
                for (var paragraph : page.paragraphs()) {
                    if (paragraph.start() >= end || edits.size() >= 1000) break;
                    if (paragraph.codeBlock() || paragraph.tableRows() != 0 || paragraph.headingLevel() != 0
                            || task(Integer.toString(paragraph.start())) != null) continue;
                    edits.add(new TextEdit(paragraph.start(), paragraph.start(), "[ ] "));
                }
                if (page.hasMore() && page.nextStart() < end && edits.size() < 1000) {
                    return collectInsertions(page.nextStart(), end, edits);
                }
                return CompletableFuture.completedFuture(edits);
            });
        }

        CompletionStage<Boolean> key(EditorHooks.Request request) {
            return host.readDocumentRange(id, 0, 0).thenCompose(header -> {
                if (header.revision() != request.revision() || header.readOnly() || selectionEnd > selectionStart) {
                    return CompletableFuture.completedFuture(false);
                }
                int position = request.position();
                return document.read(header, Math.max(0, position - 4096), Math.min(header.totalLength(), position + 4096))
                        .thenCompose(slice -> {
                            int left = slice.text().lastIndexOf('\n', position - slice.start() - 1);
                            if (left < 0 && slice.start() != 0) return CompletableFuture.completedFuture(false);
                            int start = slice.start() + left + 1;
                            return host.readStructure(new DocumentStructure.Query(id, header.revision(), start, 1))
                                    .thenCompose(structure -> {
                                        var paragraph = structure.paragraphs().getFirst();
                                        int end = Math.min(slice.text().length(), paragraph.end() - slice.start());
                                        var entry = TaskIndex.entry(paragraph, slice.text().substring(start - slice.start(), end).stripTrailing());
                                        if (entry == null || entry.task() == null) return CompletableFuture.completedFuture(false);
                                        var task = entry.task();
                                        if (!task.empty() && position < task.prefixEnd()) return CompletableFuture.completedFuture(false);
                                        return editKey(task, paragraph, slice, header, request);
                                    });
                        });
            });
        }

        CompletionStage<Boolean> editKey(TaskIndex.Task task, DocumentStructure.Paragraph paragraph,
                DocumentSlice slice, DocumentSlice header, EditorHooks.Request request) {
            int position = request.position();
            String prefix = slice.text().substring(task.start() - slice.start(), task.marker() - 1 - slice.start());
            TextEdit change;
            int destination;
            switch (request.kind()) {
                case "ENTER" -> {
                    if (task.empty()) {
                        int end = paragraph.end() == header.totalLength() && !slice.text().endsWith("\n")
                                ? paragraph.end() : paragraph.end() - 1;
                        change = new TextEdit(task.start(), end, "");
                        destination = task.start();
                    } else {
                        String continuation = "\n" + prefix + "[ ] ";
                        change = new TextEdit(position, position, continuation);
                        destination = position + continuation.length();
                    }
                }
                case "TAB", "SHIFT_TAB" -> {
                    boolean indent = request.kind().equals("TAB");
                    if (paragraph.listStyle() != DocumentParagraphFormatting.ListStyle.NONE) {
                        int level = paragraph.indentation() + (indent ? 1 : -1);
                        if (level < 1 || level > 16) return CompletableFuture.completedFuture(false);
                        var style = new DocumentParagraphFormatting.Style(null, null, null, level,
                                null, null, null, null, null);
                        return host.applyParagraphFormatting(new DocumentParagraphFormatting(id, header.revision(),
                                List.of(new DocumentParagraphFormatting.Span(task.start(), task.end(), style))))
                                .thenApply(ignored -> true);
                    }
                    if (indent) {
                        // A bare task needs a Markdown list marker before it can have a sublevel.
                        change = new TextEdit(task.start(), task.start(), prefix.isBlank() ? "  - " : "  ");
                    } else {
                        int spaces = 0;
                        while (spaces < Math.min(2, prefix.length()) && prefix.charAt(spaces) == ' ') spaces++;
                        if (spaces == 0) return CompletableFuture.completedFuture(false);
                        change = new TextEdit(task.start(), task.start() + spaces, "");
                    }
                    destination = position + change.text().length() - (change.end() - change.start());
                }
                default -> { return CompletableFuture.completedFuture(false); }
            }
            return host.applyEdit(new DocumentEdit(id, header.revision(), List.of(change))).thenCompose(revision ->
                    host.executeDocumentCommand(new DocumentCommand(id, revision,
                            DocumentCommand.Kind.SELECT_RANGE, destination, destination)).handle((ignored, failure) -> true));
        }

        CompletionStage<Long> edit(List<TextEdit> changes) {
            return host.applyEdit(new DocumentEdit(id, document.header.revision(), changes));
        }
    }
}
