package de.mardexas.tasks;

import de.richmarkdown.plugins.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MarkdownTasksTest {
    @Test void documentIndexKeepsUtf16OffsetsAndSkipsCodeAndTables() {
        var host = new Host("😀 Einführung\n[ ] Offen\n[ ] Beispiel\n[ ] Tabellendaten\n[X] Erledigt");
        host.codeStarts = Set.of(host.text.indexOf("[ ] Beispiel"));
        host.tableStarts = Set.of(host.text.indexOf("[ ] Tabellendaten"));
        var document = index(host);
        var tasks = document.index.items();
        assertEquals(2, tasks.size());
        assertEquals(host.text.indexOf("[ ] Offen") + 1, tasks.getFirst().task().marker());
        assertTrue(tasks.getLast().task().completed());
    }

    @Test void deltaOnlyReadsNearbyTextAndKeepsFarTasks() {
        var host = new Host("[ ] Anfang\n" + "Absatz mit normalem Text\n".repeat(9000) + "[ ] Ende");
        var document = index(host);
        host.bytes = 0;
        int marker = host.text.indexOf("[ ] Ende") + 1;
        host.text = host.text.substring(0, marker) + "x" + host.text.substring(marker + 1);
        host.revision++;
        var event = new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                List.of(new DocumentEventV2.TextDelta(marker, 1, 1)), 0, 0, 0, host.revision - 1);
        await(document.update("doc", event));
        assertTrue(host.bytes < 5000, "incremental read: " + host.bytes);
        assertEquals(2, document.index.items().size());
        assertTrue(document.index.items().getLast().task().completed());
    }

    @Test void mergesSequentialChangesInTheirOwnCoordinateSystems() {
        var deltas = List.of(new DocumentEventV2.TextDelta(10, 0, 3), new DocumentEventV2.TextDelta(21, 2, 0),
                new DocumentEventV2.TextDelta(2, 1, 2));
        assertEquals(new TaskIndex.Change(2, 20, 22), TaskIndex.Change.merge(24, deltas, 26));
        assertNull(TaskIndex.Change.merge(24, deltas, 40));
    }

    @Test void countsNestedProgressAndParsesPortableMetadata() {
        var host = new Host("Plan\n[ ] Eltern\n  - [x] Kind @2026-12-17 #wichtig\n    - [ ] Enkel\n[ ] Neu");
        host.headingStarts = Set.of(0);
        var items = index(host).index.items();
        assertEquals("Plan", items.getFirst().section());
        assertEquals("Eltern (1/2)", items.getFirst().title());
        assertEquals("Kind @2026-12-17 #wichtig (0/1)", items.get(1).title());
        assertTrue(items.get(1).task().important());
        assertEquals(java.time.LocalDate.of(2026, 12, 17), items.get(1).task().deadline());
        assertNull(TaskIndex.task("[ ] Termin @2026-02-31", 0, 24, 0).deadline());
    }

    @Test void projectScannerSkipsFencedAndCommentedExamples() {
        var matches = new ArrayList<ProjectTasks.Match>();
        ProjectTasks.collect("team/plan.md", "- [ ] Erste\n```md\n- [ ] Beispiel\n<!--\n```\n<!--\n- [x] Kommentar\n-->\n1. [x] Letzte\n", matches);
        assertEquals(List.of(1, 9), matches.stream().map(ProjectTasks.Match::line).toList());
        assertEquals("team/plan.md", matches.getLast().path());
        assertTrue(matches.getLast().task().completed());
    }

    @Test void checkboxEditsOneMarkerAndReadOnlyViewDisablesEditing() {
        var host = new Host("😀\n[ ] Aufgabe");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), 0, 0, 0)));
            int start = host.text.indexOf('[');
            assertNotNull(host.view);
            assertEquals(1, host.widgets.widgets().size());
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "t" + start, true)));
            assertEquals(List.of(new TextEdit(start + 1, start + 2, "x")), host.edit.changes());
            assertEquals("😀\n[x] Aufgabe", host.text);
            host.readOnly = true;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                    List.of(), 0, 0, 0)));
            assertFalse(host.widgets.widgets().getFirst().enabled());
        }
    }

    @Test void selectionCreatesTasksInOneUndoableTransactionAndIgnoresHeadings() {
        var host = new Host("Kopf\nEins\nZwei");
        host.headingStarts = Set.of(0);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), host.text.length(), 0, host.text.length())));
            await(plugin.onUiEvent(new UiEvent("doc", "tasks", "new", "action", java.util.Map.of())));
            assertEquals("Kopf\n[ ] Eins\n[ ] Zwei", host.text);
            assertEquals(2, host.edit.changes().size());
        }
    }

    @Test void enterContinuesAnUnindexedTaskAndStopsOnAnEmptyMarker() {
        var host = new Host("[ ] Arbeit");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            var continued = await(plugin.onEditorHook(new EditorHooks.Request("doc", host.revision, "key", "ENTER",
                    host.text.length(), "")));
            assertTrue(continued.handled());
            assertEquals("[ ] Arbeit\n[ ] ", host.text);
            var finished = await(plugin.onEditorHook(new EditorHooks.Request("doc", host.revision, "key", "ENTER",
                    host.text.length(), "")));
            assertTrue(finished.handled());
            assertEquals("[ ] Arbeit\n", host.text);
        }
    }

    private static TaskDocument index(Host host) {
        var document = new TaskDocument(host);
        await(document.update("doc", null));
        return document;
    }

    private static <T> T await(CompletionStage<T> operation) { return operation.toCompletableFuture().join(); }

    private static final class Host implements PluginContextV2 {
        String text;
        long revision = 7;
        int bytes;
        boolean readOnly;
        Set<Integer> codeStarts = Set.of(), tableStarts = Set.of(), headingStarts = Set.of();
        UiView view;
        EditorWidgetContribution widgets;
        DocumentEdit edit;

        Host(String text) { this.text = text; }

        @Override public HostCapabilities capabilities() {
            return new HostCapabilities(2, PluginApi.V2_REVISION, Set.of("ui.panels", "editor.widgets"), 1048576);
        }

        @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Full snapshot requested"); }

        @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
            bytes += end - start;
            try { return CompletableFuture.completedFuture(DocumentSlice.from(snapshot(id), start, end)); }
            catch (IllegalArgumentException invalid) { return CompletableFuture.failedFuture(invalid); }
        }

        @Override public CompletionStage<DocumentCaret> readDocumentCaret(String id) {
            return CompletableFuture.completedFuture(new DocumentCaret(id, revision, text.length()));
        }

        @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
            return CompletableFuture.completedFuture(new DocumentCommand.Result(command.documentId(), revision, true));
        }

        @Override public CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query query) {
            query.validateAgainst(snapshot(query.documentId()));
            int start = query.start();
            var paragraphs = new ArrayList<DocumentStructure.Paragraph>();
            boolean more;
            do {
                int newline = text.indexOf('\n', start);
                int end = newline < 0 ? text.length() : newline + 1;
                int table = tableStarts.contains(start) ? 2 : 0;
                paragraphs.add(new DocumentStructure.Paragraph(start, end, headingStarts.contains(start) ? 1 : 0,
                        DocumentParagraphFormatting.Alignment.LEFT, DocumentParagraphFormatting.ListStyle.NONE,
                        0, 1, false, false, table, table, codeStarts.contains(start)));
                start = end;
                more = newline >= 0;
            } while (more && paragraphs.size() < query.limit());
            return CompletableFuture.completedFuture(new DocumentStructure(query.documentId(), revision, text.length(),
                    query.start(), start, more, readOnly, paragraphs));
        }

        @Override public CompletionStage<Void> publishUiView(UiView next) {
            view = next;
            return CompletableFuture.completedFuture(null);
        }

        @Override public CompletionStage<Void> replaceWidgets(EditorWidgetContribution next) {
            widgets = next;
            return CompletableFuture.completedFuture(null);
        }

        @Override public CompletionStage<Long> applyEdit(DocumentEdit next) {
            edit = next;
            text = next.applyTo(snapshot(next.documentId()));
            return CompletableFuture.completedFuture(++revision);
        }

        private DocumentSnapshot snapshot(String id) { return new DocumentSnapshot(id, revision, text, readOnly); }
    }
}
