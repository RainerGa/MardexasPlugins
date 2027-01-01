package de.mardexas.tasks;

import de.richmarkdown.plugins.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    @Test void editsInsideAnOverlongLineRebuildTheIndexWithoutLosingAdjacentTasks() {
        var host = new Host("[ ] Anfang\n" + "a".repeat(12000) + "\n[x] Ende");
        var document = index(host);
        int offset = 6000;
        host.text = host.text.substring(0, offset) + "b" + host.text.substring(offset + 1);
        host.revision++;
        var event = new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                List.of(new DocumentEventV2.TextDelta(offset, 1, 1)), 0, 0, 0, host.revision - 1);
        assertTrue(await(document.update("doc", event)));
        var tasks = document.index.items();
        assertEquals(2, tasks.size());
        assertFalse(tasks.getFirst().task().completed());
        assertEquals(host.text.indexOf("[x]") + 1, tasks.getLast().task().marker());
        assertTrue(tasks.getLast().task().completed());
    }

    @Test void rangeReadsRetryBothBoundariesWhenTheySplitSurrogatePairs() {
        var host = new Host("😀A😀");
        var document = index(host);
        var slice = await(document.read(document.header, 1, 4));
        assertEquals(0, slice.start());
        assertEquals("😀A", slice.text());
        host.revision++;
        var error = assertThrows(java.util.concurrent.CompletionException.class,
                () -> await(document.read(document.header, 0, 3)));
        assertInstanceOf(java.util.ConcurrentModificationException.class, error.getCause());
    }

    @Test void mergesSequentialChangesInTheirOwnCoordinateSystems() {
        assertNull(TaskIndex.Change.merge(24, List.of(), 24));
        assertNull(TaskIndex.Change.merge(24, List.of(new DocumentEventV2.TextDelta(25, 0, 1)), 25));
        assertNull(TaskIndex.Change.merge(24, List.of(new DocumentEventV2.TextDelta(23, 2, 0)), 22));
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

    @Test void projectScannerRespectsFenceWidthAndIgnoresOrdinaryListItems() {
        var matches = new ArrayList<ProjectTasks.Match>();
        ProjectTasks.collect("plan.md", """
                - ordinary
                * [link](url)
                <span>
                ~~~~
                ~~~
                ~~~~ trailing
                [ ] hidden
                ~~~~
                + [ ] visible #tag
                """, matches);
        assertEquals(1, matches.size());
        assertEquals(9, matches.getFirst().line());
        assertFalse(matches.getFirst().task().important());
        assertNull(TaskIndex.task("- [link](url)", 0, 13, 0));
    }

    @Test void projectScannerSkipsFencedAndCommentedExamples() {
        var matches = new ArrayList<ProjectTasks.Match>();
        ProjectTasks.collect("team/plan.md", "- [ ] Erste\n```md\n- [ ] Beispiel\n<!--\n```\n<!--\n- [x] Kommentar\n-->\n1. [x] Letzte\n", matches);
        assertEquals(List.of(1, 9), matches.stream().map(ProjectTasks.Match::line).toList());
        assertEquals("team/plan.md", matches.getLast().path());
        assertTrue(matches.getLast().task().completed());
    }

    @Test void mixedLineEndingsAndInvalidDatePreserveTaskLocations() {
        var matches = new ArrayList<ProjectTasks.Match>();
        ProjectTasks.collect("file.md", "Intro\r\n\r\n \t1) [X] Done @1900-02-29 @2000-02-29\r~~~\n[ ] code\n~~~ \n"
                + "<!-- [x] hidden -->\r[ ] Last @0000-01-01", matches);
        assertEquals(List.of(3, 8), matches.stream().map(ProjectTasks.Match::line).toList());
        assertEquals(7, matches.getFirst().task().start());
        assertEquals(5, matches.getFirst().task().indent());
        assertEquals(java.time.LocalDate.of(2000, 2, 29), matches.getFirst().task().deadline());
        assertEquals(java.time.LocalDate.of(0, 1, 1), matches.getLast().task().deadline());
        assertEquals("a b c", TaskIndex.label("a\u0001b\u200ec"));
        assertEquals("🌍".repeat(160), TaskIndex.label("🌍".repeat(161)));
    }

    @Test void projectScanReassemblesUtf8AndSkipsUnreadableMalformedAndOversizedFiles() {
        var host = new Host("");
        host.files.put("missing.md", null);
        host.files.put("invalid.md", new byte[] {(byte) 0xff});
        host.files.put("large.md", new byte[262145]);
        byte[] accepted = new byte[262144];
        byte[] task = "[ ] Grenze\n".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(task, 0, accepted, 0, task.length);
        host.files.put("boundary.md", accepted);
        var scan = await(new ProjectTasks(host).scan("doc"));
        assertTrue(scan.complete());
        assertEquals(3, scan.skipped());
        assertEquals("Grenze", scan.matches().getFirst().task().label());
        assertEquals(1, scan.matches().size());
        assertEquals(List.of(0, 65536, 131072, 196608), host.requests.stream()
                .filter(request -> "boundary.md".equals(request.path())).map(PluginWorkspace.Request::offset).toList());
    }

    @Test void projectScanDecodesMultibyteCharactersSplitAcrossReads() {
        var host = new Host("");
        host.files.put("team/plan.md", "Intro\n[ ] 😀".getBytes(StandardCharsets.UTF_8));
        host.chunkSize = 12;
        var match = await(new ProjectTasks(host).scan("doc")).matches().getFirst();
        assertEquals("😀", match.task().label());
        assertEquals(2, match.line());
        assertEquals(List.of(0, 12), host.requests.stream().filter(request -> !request.path().isEmpty())
                .map(PluginWorkspace.Request::offset).toList());
    }

    @Test void projectScanReportsIncompleteResultsAtTaskLimitAndStopsReading() {
        var host = new Host("");
        host.files.put("first.md", "[ ] Aufgabe\n".repeat(10001).getBytes(StandardCharsets.UTF_8));
        host.files.put("second.md", "[ ] Später".getBytes(StandardCharsets.UTF_8));
        var scan = await(new ProjectTasks(host).scan("doc"));
        assertFalse(scan.complete());
        assertEquals(10000, scan.matches().size());
        assertEquals(10000, scan.matches().getLast().line());
        assertTrue(host.requests.stream().noneMatch(request -> request.path().equals("second.md")));
    }

    @Test void projectViewFiltersPagesOpensMatchesAndRescansWithoutStaleActions() {
        var host = new Host("[ ] Lokal");
        host.incompleteListing = true;
        host.files.put("team/plan.md", ("[ ] Offen\n".repeat(30) + "[ ] Termin #wichtig @"
                + LocalDate.now().plusDays(1) + "\n[x] Fertig").getBytes(StandardCharsets.UTF_8));
        host.files.put("missing.md", null);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            action(plugin, "project", "");
            String notice = find(host.view.root(), "notice").label();
            assertTrue(notice.contains("32 Aufgaben im Projekt"));
            assertTrue(notice.contains("1 Dateien übersprungen"));
            assertTrue(notice.contains("Suchgrenze erreicht"));
            assertEquals("1–30 von 31", find(host.view.root(), "range").label());
            assertFalse(find(host.view.root(), "previous").enabled());
            action(plugin, "next", "");
            assertEquals("31–31 von 31", find(host.view.root(), "range").label());
            assertFalse(find(host.view.root(), "next").enabled());
            action(plugin, "open30", "");
            assertEquals(new PluginWorkspace.Request("doc", PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN,
                    "workspace", "team/plan.md", "", 31), host.requests.getLast());
            action(plugin, "previous", "");
            assertNull(find(host.view.root(), "open30"));
            action(plugin, "search", "TEAM");
            action(plugin, "date", "Nächste 7 Tage");
            assertTrue(find(host.view.root(), "open0").label().contains("Termin"));
            assertNull(find(host.view.root(), "open1"));
            action(plugin, "date", "Wichtig");
            assertNotNull(find(host.view.root(), "open0"));
            action(plugin, "state", "Erledigt");
            assertNotNull(find(host.view.root(), "empty"));
            action(plugin, "date", "Ohne Termin");
            assertEquals("☑ Fertig", find(host.view.root(), "open0").label());
            host.denyWorkspace = true;
            action(plugin, "open0", "");
            assertTrue(find(host.view.root(), "notice").label().contains("nicht geöffnet"));
            action(plugin, "scan", "");
            assertTrue(find(host.view.root(), "notice").label().contains("freigegebenen Projektordner"));
            int calls = host.requests.size();
            action(plugin, "open0", "");
            assertEquals(calls, host.requests.size());
            host.denyWorkspace = false;
            host.incompleteListing = false;
            host.files.clear();
            host.files.put("team/neu.md", "[x] Neu".getBytes(StandardCharsets.UTF_8));
            action(plugin, "scan", "");
            assertEquals("☑ Neu", find(host.view.root(), "open0").label());
            action(plugin, "project", "");
            assertNull(find(host.view.root(), "notice"));
            assertNull(find(host.view.root(), "open0"));
        }
    }

    @Test void deadlineFiltersDistinguishOverdueOpenTasksAndSevenDayBoundary() {
        LocalDate today = LocalDate.now();
        var host = new Host("[ ] Überfällig @" + today.minusDays(1) + "\n[x] Fertig @" + today.minusDays(1)
                + "\n[ ] Heute @" + today + "\n[ ] Bald @" + today.plusDays(6)
                + "\n[ ] Später @" + today.plusDays(7) + "\n[ ] Ohne");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            action(plugin, "state", "Alle");
            action(plugin, "date", "Überfällig");
            assertTrue(find(host.view.root(), "check0").label().endsWith("· überfällig"));
            assertNull(find(host.view.root(), "check" + host.text.indexOf("[x]")));
            assertNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Heute")));
            action(plugin, "date", "Nächste 7 Tage");
            assertNull(find(host.view.root(), "check0"));
            assertNotNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Heute")));
            assertNotNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Bald")));
            assertNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Später")));
            action(plugin, "date", "Ohne Termin");
            assertNotNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Ohne")));
            assertNull(find(host.view.root(), "check0"));
        }
    }

    @Test void deadlineOnlyTasksHaveAReadableLabelAndOverlongTasksCannotChangeDates() {
        var host = new Host("[ ] @2026-03-16\n[ ] " + "x".repeat(TaskDocument.MAX_LINE));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), 0, 0, 0)));
            assertTrue(find(host.view.root(), "check0").label().contains("Leere Aufgabe"));
            int start = host.text.indexOf('\n') + 1;
            assertFalse(find(host.view.root(), "due" + start).enabled());
            action(plugin, "due" + start, "2026-03-16");
            assertNull(host.edit);
        }
    }

    @Test void partialIndexDisplaysTheLimitAndRebuildsOnTheNextEdit() {
        var host = new Host("[ ] task\n".repeat(20_500));
        host.features = Set.of("ui.panels");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            assertNotNull(find(host.view.root(), "partial"));
            host.text = "[x] final";
            host.revision++;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                    List.of(new DocumentEventV2.TextDelta(0, 20_500 * 9, host.text.length())),
                    0, 0, 0, host.revision - 1)));
            assertNull(find(host.view.root(), "partial"));
            assertEquals("0 offen · 1 von 1 erledigt", find(host.view.root(), "summary").label());
            assertNull(find(host.view.root(), "check0"));
            action(plugin, "state", "Alle");
            assertEquals("true", find(host.view.root(), "check0").value());
        }
    }

    @Test void deadlineCannotGrowATaskBeyondTheLineLimit() {
        var host = new Host("[ ] " + "x".repeat(TaskDocument.MAX_LINE - 4));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            assertTrue(find(host.view.root(), "due0").enabled());
            action(plugin, "due0", "2026-03-16");
            assertNull(host.edit);
            assertTrue(find(host.view.root(), "notice").label().contains("Aufgabenzeile kürzen"));
            assertEquals(TaskDocument.MAX_LINE, host.text.length());
        }
    }

    @Test void oversizedDocumentDisplaysLimitWithoutReadingOrChangingContent() {
        var host = new Host("");
        host.reportedLength = 16 * 1024 * 1024 + 1;
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            assertNotNull(find(host.view.root(), "limit"));
            assertTrue(host.widgets.widgets().isEmpty());
            action(plugin, "new", "");
            assertNull(host.edit);
            assertEquals(0, host.bytes);
        }
    }

    @Test void multicellSelectionAcrossStructurePagesSkipsTablesAndExistingTasks() {
        String table = "[ ] Zelle\u200b[x] Daten\u200b";
        var host = new Host("Zeile\n".repeat(128) + table + "\n[x] Bestehend\nNachher");
        host.tableStarts = Set.of(host.text.indexOf(table));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), host.text.length(), 0, host.text.length())));
            action(plugin, "new", "");
            assertEquals(129, host.edit.changes().size());
            assertEquals("[ ] Zeile\n".repeat(128) + table + "\n[x] Bestehend\n[ ] Nachher", host.text);
        }
    }

    @Test void optionalHostFeaturesAreIndependentAndEmptyTasksHaveNoStrikeRange() {
        for (var features : List.of(Set.<String>of(), Set.of("editor.widgets"),
                Set.of("editor.overlays"), Set.of("ui.panels", "editor.keyhooks"))) {
            var host = new Host("[x] Done\n[x]");
            host.features = features;
            try (var plugin = new MarkdownTasks()) {
                await(plugin.activate(host, host.capabilities()));
                await(plugin.onShowView("doc"));
                assertEquals(features.contains("ui.panels"), host.view != null);
                assertEquals(features.contains("editor.keyhooks"), !host.hooks.isEmpty());
                assertEquals(features.contains("editor.widgets"), host.widgets != null);
                assertEquals(features.contains("editor.overlays"), host.overlays != null);
                if (host.overlays != null) {
                    assertEquals(1, host.overlays.ranges().size());
                    assertTrue(host.overlays.ranges().getFirst().strikethrough());
                }
            }
        }
    }

    @Test void invalidControlsAndReadOnlyDocumentsCannotChangeTasks() {
        var host = new Host("[x] Done @2026-02-28");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "t0", false)));
            await(plugin.onShowView("doc"));
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision - 1, "t0", false)));
            await(plugin.onUiEvent(new UiEvent("doc", "other", "toggle", "action", Map.of())));
            await(plugin.onUiEvent(new UiEvent("doc", "tasks", "due0", "action", Map.of())));
            action(plugin, "due0", "2026-02-30");
            action(plugin, "due0", "2026-02-28");
            action(plugin, "due999", "2026-03-01");
            assertNull(host.edit);
            host.readOnly = true;
            host.revision++;
            await(plugin.onShowView("doc"));
            action(plugin, "clear0", "");
            action(plugin, "toggle", "");
            action(plugin, "new", "");
            assertNull(host.edit);
            host.readOnly = false;
            host.revision++;
            await(plugin.onShowView("doc"));
            action(plugin, "toggle", "");
            assertEquals("[ ] Done @2026-02-28", host.text);
        }
    }

    @Test void toggleOutsideATaskAndCreationInAnIncompleteLineAreIgnored() {
        var host = new Host("[ ] task\n" + "x".repeat(4097));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            action(plugin, "toggle", "");
            action(plugin, "new", "");
            assertNull(host.edit);
            assertTrue(host.commands.isEmpty());
            assertFalse(key(plugin, host, "TAB", 10).handled());
        }
    }

    @Test void staleCaretAndUnchangedDeadlinesDoNotCreateUndoEntries() {
        var host = new Host("[ ] Task @2026-02-28");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            action(plugin, "due0", "2026-02-28");
            host.staleCaret = true;
            action(plugin, "new", "");
            action(plugin, "toggle", "");
            assertNull(host.edit);
            assertTrue(host.commands.isEmpty());
            host.staleCaret = false;
            action(plugin, "toggle", "");
            assertEquals("[x] Task @2026-02-28", host.text);
        }
    }

    @Test void keyHooksDeclineIncompleteLinesAndFailedReadsWithoutEditing() {
        var host = new Host("[ ] " + "x".repeat(4097));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            assertFalse(key(plugin, host, "ENTER", host.text.length()).handled());
            host.readFailure = new IllegalStateException("Read failed");
            assertFalse(key(plugin, host, "ENTER", host.text.length()).handled());
            assertNull(host.edit);
            assertTrue(host.commands.isEmpty());
        }
    }

    @Test void staleDocumentEventsAndInvalidControlsHaveNoEditingSideEffects() {
        var host = new Host("[ ] Task");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            action(plugin, "toggle", "");
            await(plugin.onShowView("doc"));
            var old = host.view;
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "other", true)));
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "tbad", true)));
            action(plugin, "due0", "invalid");
            action(plugin, "unknown", "");
            action(plugin, "check0", "false");
            action(plugin, "jump999", "");
            host.revision++;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision - 1, DocumentEventV2.Kind.CHANGED,
                    List.of(), 0, 0, 0)));
            assertSame(old, host.view);
            assertNull(host.edit);
            assertTrue(host.commands.isEmpty());
        }
    }

    @Test void documentActionsTrackRevisionAndClearClosedSessions() {
        var host = new Host("Kopf\n[ ] Erste\n[x] Fertig\n[ ] Letzte");
        host.headingStarts = Set.of(0);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            assertEquals("tasks", plugin.contributions().commands().getFirst().id());
            await(plugin.onShowView("doc"));
            assertEquals(Set.of(EditorHooks.Key.ENTER, EditorHooks.Key.TAB, EditorHooks.Key.SHIFT_TAB),
                    host.hooks.getFirst().keys());
            action(plugin, "search", "kopf");
            assertNotNull(find(host.view.root(), "check5"));
            action(plugin, "search", "erste");
            assertNull(find(host.view.root(), "check" + host.text.indexOf("[ ] Letzte")));
            action(plugin, "jump5", "");
            assertEquals(List.of(DocumentCommand.Kind.SELECT_RANGE, DocumentCommand.Kind.REVEAL_POSITION),
                    host.commands.stream().map(DocumentCommand::kind).toList());
            assertEquals(5, host.commands.getLast().start());
            host.revision++;
            action(plugin, "check5", "true");
            action(plugin, "jump5", "");
            assertNull(host.edit);
            assertEquals(2, host.commands.size());
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CLOSED,
                    List.of(), 0, 0, 0)));
            await(plugin.onShowView("doc"));
            assertEquals(2, host.hooks.size());
            assertEquals("", find(host.view.root(), "search").value());
            action(plugin, "check5", "true");
            assertEquals("Kopf\n[x] Erste\n[x] Fertig\n[ ] Letzte", host.text);
            action(plugin, "toggle", "");
            assertEquals("Kopf\n[x] Erste\n[x] Fertig\n[x] Letzte", host.text);
            assertEquals("0 offen · 3 von 3 erledigt", find(host.view.root(), "summary").label());
        }
    }

    @Test void scrollingMovesWidgetWindowAndIgnoresStaleEvents() {
        var host = new Host("[ ] Aufgabe\n".repeat(500));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            assertEquals(0, host.widgets.widgets().getFirst().position());
            assertEquals(256, host.widgets.widgets().size());
            var original = host.widgets;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CARET_MOVED,
                    List.of(), 100, 100, 100)));
            assertSame(original, host.widgets);
            int end = host.text.length();
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CARET_MOVED,
                    List.of(), end, end, end)));
            assertEquals(end - "[ ] Aufgabe\n".length(), host.widgets.widgets().getLast().position());
            var scrolled = host.widgets;
            host.revision++;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CARET_MOVED,
                    List.of(), 0, 0, 0)));
            assertSame(scrolled, host.widgets);
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "t0", true)));
            assertNull(host.edit);
        }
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
            var hidden = host.overlays.ranges().getFirst();
            assertEquals("[ ]", host.text.substring(hidden.start(), hidden.end()));
            assertEquals(0, hidden.opacity());
            await(plugin.onWidgetAction(new WidgetActionEvent("doc", host.revision, "t" + start, true)));
            assertEquals(List.of(new TextEdit(start + 1, start + 2, "x")), host.edit.changes());
            assertEquals("😀\n[x] Aufgabe", host.text);
            assertTrue(host.overlays.ranges().getLast().strikethrough());
            action(plugin, "strike", "false");
            assertEquals(1, host.overlays.ranges().size());
            assertEquals(0, host.overlays.ranges().getFirst().opacity());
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

    @Test void tableNavigationKeysStayWithTheEditorEvenAfterATaskMarker() {
        String text = "😀 Einleitung\n  - [ ] Text\u200bStatus\u200bWert\u200b";
        var host = new Host(text);
        host.tableStarts = Set.of(text.indexOf("  - [ ]"));
        long revision = host.revision;
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            // End of the first cell and the empty last cell at the end of the document.
            for (int position : List.of(text.indexOf('\u200b'), text.length())) {
                for (String key : List.of("TAB", "SHIFT_TAB", "ENTER")) {
                    var request = new EditorHooks.Request("doc", revision, "key", key, position, "");
                    assertEquals(EditorHooks.Result.declined(), await(plugin.onEditorHook(request)),
                            key + " at " + position);
                }
            }
            assertNull(host.edit);
            assertNull(host.formatting);
            assertTrue(host.commands.isEmpty());
            assertEquals(revision, host.revision);
            assertEquals(text, host.text);
        }
    }

    @Test void taskIndexTracksTableEditsBetweenTasksWithoutIndexingCellMarkers() {
        String table = "[ ] Titel\u200b[x] Daten\u200b😀\u200b";
        var host = new Host("[ ] Vorher\n" + table + "\n[x] Nachher");
        int start = host.text.indexOf(table);
        host.tableStarts = Set.of(start);
        var document = index(host);
        int position = start + table.indexOf("😀");
        String replacement = "👩‍💻 [ ] Text";
        host.text = host.text.substring(0, position) + replacement + host.text.substring(position + 2);
        host.revision++;
        await(document.update("doc", new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                List.of(new DocumentEventV2.TextDelta(position, 2, replacement.length())),
                position + replacement.length(), 0, 0, host.revision - 1)));
        var tasks = document.index.items();
        assertEquals(2, tasks.size());
        assertEquals(1, tasks.getFirst().task().marker());
        assertEquals(host.text.indexOf("[x] Nachher") + 1, tasks.getLast().task().marker());
        assertTrue(tasks.getLast().task().completed());
    }

    @Test void taskCreationAcrossTwoConsecutiveTablesTouchesOnlyOrdinaryParagraphs() {
        String first = "[ ] Titel\u200b[x] Status\u200b\u200b";
        String second = "😀\u200b- [ ] Daten\u200b\u200b";
        var host = new Host("Vorher\n" + first + "\n" + second + "\nNachher");
        host.tableStarts = Set.of(host.text.indexOf(first), host.text.indexOf(second));
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), host.text.length(), 0, host.text.length())));
            action(plugin, "new", "");
            assertEquals(2, host.edit.changes().size());
            assertEquals("[ ] Vorher\n" + first + "\n" + second + "\n[ ] Nachher", host.text);
        }
    }

    @Test void everyTableCellBoundaryLeavesKeyboardNavigationToTheEditor() {
        for (String table : List.of("[ ] A\u200b\u200bB\u200b", "😀\u200b[x] B\u200bC\u200bD",
                "  - [ ] Aufgabe\u200bX\u200bY\u200bZ", "\u200b\u200b\u200b")) {
            for (String prefix : List.of("", "[ ] Vorher\n", "😀\n[x] Vorher\n")) {
                var host = new Host(prefix + table + "\n[ ] Nachher");
                host.tableStarts = Set.of(prefix.length());
                try (var plugin = new MarkdownTasks()) {
                    await(plugin.activate(host, host.capabilities()));
                    await(plugin.onShowView("doc"));
                    for (int offset = 0; offset <= table.length(); offset++) {
                        if (offset > 0 && Character.isHighSurrogate(table.charAt(offset - 1))) continue;
                        for (String key : List.of("TAB", "SHIFT_TAB", "ENTER")) {
                            assertEquals(EditorHooks.Result.declined(), key(plugin, host, key, prefix.length() + offset),
                                    key + " at " + offset + " in " + table);
                        }
                    }
                    assertNull(host.edit);
                    assertNull(host.formatting);
                    assertTrue(host.commands.isEmpty());
                    assertEquals(prefix + table + "\n[ ] Nachher", host.text);
                }
            }
        }
    }

    @Test void taskBesideTableCanBeIndentedAndToggledWithoutChangingAnyCell() {
        String table = "[ ] Erste Zelle\u200b[x] Zweite Zelle\u200b";
        var host = new Host(table + "\n[ ] Arbeit");
        host.tableStarts = Set.of(0);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onShowView("doc"));
            int start = table.length() + 1;
            assertEquals(List.of(start), host.widgets.widgets().stream()
                    .map(EditorWidgetContribution.Widget::position).toList());
            for (String key : List.of("TAB", "SHIFT_TAB", "ENTER")) {
                assertEquals(EditorHooks.Result.declined(), key(plugin, host, key, table.indexOf('\u200b')));
            }
            assertTrue(key(plugin, host, "TAB", host.text.length()).handled());
            assertEquals(table + "\n  - [ ] Arbeit", host.text);
            assertEquals(host.text.length(), host.commands.getLast().start());
            assertTrue(key(plugin, host, "SHIFT_TAB", host.text.length()).handled());
            assertEquals(table + "\n- [ ] Arbeit", host.text);
            action(plugin, "toggle", "");
            assertEquals(table + "\n- [x] Arbeit", host.text);
            assertEquals(1, host.widgets.widgets().size());
        }
    }

    @Test void listIndentationUsesParagraphFormattingWithinBounds() {
        var host = new Host("[ ] Arbeit");
        host.listLevel = 1;
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            assertFalse(key(plugin, host, "SHIFT_TAB", host.text.length()).handled());
            assertNull(host.formatting);
            assertTrue(key(plugin, host, "TAB", host.text.length()).handled());
            var span = host.formatting.spans().getFirst();
            assertEquals(0, span.start());
            assertEquals(host.text.length(), span.end());
            assertEquals(2, span.style().indentation());
            assertTrue(key(plugin, host, "SHIFT_TAB", host.text.length()).handled());
            assertEquals(1, host.listLevel);
            host.listLevel = 16;
            assertFalse(key(plugin, host, "TAB", host.text.length()).handled());
            assertEquals(16, host.listLevel);
            assertNull(host.edit);
            assertTrue(host.commands.isEmpty());
        }
    }

    @Test void hooksDeclineStaleReadOnlySelectedAndIncompleteTaskContexts() {
        var host = new Host("[ ] Arbeit");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            var stale = new EditorHooks.Request("doc", host.revision - 1, "key", "ENTER", host.text.length(), "");
            assertEquals(EditorHooks.Result.declined(), await(plugin.onEditorHook(stale)));
            host.readOnly = true;
            assertFalse(key(plugin, host, "TAB", host.text.length()).handled());
            host.readOnly = false;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.SELECTION_CHANGED,
                    List.of(), 6, 4, 6)));
            assertFalse(key(plugin, host, "ENTER", 6).handled());
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CARET_MOVED,
                    List.of(), 1, 1, 1)));
            assertFalse(key(plugin, host, "TAB", 1).handled());
            assertFalse(key(plugin, host, "SHIFT_TAB", host.text.length()).handled());
            assertFalse(key(plugin, host, "BACKSPACE", host.text.length()).handled());
            assertNull(host.edit);
            assertNull(host.formatting);
            assertTrue(host.commands.isEmpty());
        }
    }

    private static EditorHooks.Result key(MarkdownTasks plugin, Host host, String kind, int position) {
        return await(plugin.onEditorHook(new EditorHooks.Request("doc", host.revision, "key", kind, position, "")));
    }

    @Test void convertingAMixedSelectionLeavesAllTableCellsIntact() {
        String table = "Name\u200bStatus\u200b😀\u200b[x] Erledigt";
        var host = new Host("Vorher\n" + table + "\nNachher");
        host.tableStarts = Set.of(host.text.indexOf(table));
        int after = host.text.indexOf("Nachher");
        long revision = host.revision;
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", revision, DocumentEventV2.Kind.OPENED,
                    List.of(), host.text.length(), 0, host.text.length())));
            await(plugin.onUiEvent(new UiEvent("doc", "tasks", "new", "action", java.util.Map.of())));
            assertEquals(List.of(new TextEdit(0, 0, "[ ] "), new TextEdit(after, after, "[ ] ")),
                    host.edit.changes());
            assertEquals(revision + 1, host.revision);
            assertEquals("[ ] Vorher\n" + table + "\n[ ] Nachher", host.text);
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

    private static void action(MarkdownTasks plugin, String id, String value) {
        await(plugin.onUiEvent(new UiEvent("doc", "tasks", id, "action", Map.of(id, value))));
    }

    private static UiNode find(UiNode node, String id) {
        if (node.id().equals(id)) return node;
        for (var child : node.children()) {
            var match = find(child, id);
            if (match != null) return match;
        }
        return null;
    }

    @Test void deadlineTracksFiltersAndEditsOnlyTheSelectedTask() {
        String original = "😀\n- [ ] Plan 😀 #wichtig  \n[ ] Nächste";
        var host = new Host(original);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), 0, 0, 0)));
            String today = java.time.LocalDate.now().toString();
            assertEquals(UiNode.Kind.DATE_PICKER, find(host.view.root(), "due3").kind());
            for (String invalid : List.of("2026-02-31", "1900-02-29", "2026-2-28", "")) {
                action(plugin, "due3", invalid);
                assertNull(host.edit);
                assertEquals(original, host.text);
            }
            action(plugin, "due3", today);
            assertEquals(original.replace("#wichtig", "#wichtig @" + today), host.text);
            action(plugin, "date", "Heute");
            assertEquals(today, find(host.view.root(), "due3").value());
            assertFalse(find(host.view.root(), "check3").label().contains(today));
            String tomorrow = java.time.LocalDate.now().plusDays(1).toString();
            action(plugin, "due3", tomorrow);
            assertNull(find(host.view.root(), "due3"));
            assertEquals(original.replace("#wichtig", "#wichtig @" + tomorrow), host.text);
            action(plugin, "date", "Alle Termine");
            action(plugin, "clear3", "");
            assertEquals(original, host.text);
            assertNull(find(host.view.root(), "clear3"));
            host.revision++;
            action(plugin, "due3", today);
            assertEquals(original, host.text);
            host.readOnly = true;
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                    List.of(), 0, 0, 0)));
            assertFalse(find(host.view.root(), "due3").enabled());
            action(plugin, "due3", today);
            assertEquals(original, host.text);
        }
    }

    @Test void deadlineEditsRespectMarkerWhitespaceAndAdjacentText() {
        var date = java.time.LocalDate.of(2026, 2, 28);
        for (String line : List.of("[ ] ", "[ ] Test")) {
            var task = TaskIndex.task(line, 0, line.length(), 0);
            var edit = TaskIndex.deadlineEdit(task, line, date);
            assertEquals(line.length(), edit.start());
            assertEquals(line.endsWith(" ") ? "@2026-02-28" : " @2026-02-28", edit.text());
        }
        for (String line : List.of("[ ] @2026-02-28", "[ ] Test\t@2026-02-28 next")) {
            var task = TaskIndex.task(line, 0, line.length(), 0);
            var edit = TaskIndex.deadlineEdit(task, line, null);
            assertEquals(line.indexOf('@'), edit.start());
            assertEquals(line.length() - (line.endsWith("next") ? 4 : 0), edit.end());
        }
    }

    @Test void removesOnlyFirstValidDateAndPreservesMarkerAndInvalidDates() {
        for (String line : List.of("[ ] @2026-02-28 Test", "[ ] Test @2026-02-28",
                "[ ] Test @2026-02-31 @2026-02-28")) {
            var task = TaskIndex.task(line, 0, line.length(), 0);
            var edit = TaskIndex.deadlineEdit(task, line, null);
            assertEquals(line.contains("31") ? "[ ] Test @2026-02-31" : "[ ] Test",
                    line.substring(0, edit.start()) + line.substring(edit.end()));
        }
    }

    @Test void taskCreationStopsAtTransactionLimitAndSkipsCode() {
        var host = new Host("code\n" + "line\n".repeat(1100));
        host.codeStarts = Set.of(0);
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            await(plugin.onDocumentEventV2(new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.OPENED,
                    List.of(), host.text.length(), 0, host.text.length())));
            action(plugin, "new", "");
            assertEquals(1000, host.edit.changes().size());
            assertEquals("code\n" + "[ ] line\n".repeat(1000) + "line\n".repeat(100), host.text);
        }
    }

    @Test void sparseIndexStopsAtPageLimit() {
        var document = index(new Host("plain\n".repeat(49_200) + "[ ] Later"));
        assertTrue(document.partial);
        assertTrue(document.index.items().isEmpty());
    }

    @Test void indexRecoversAfterOversizedDocumentShrinks() {
        var host = new Host("");
        host.reportedLength = 16 * 1024 * 1024 + 1;
        var document = index(host);
        int previousLength = host.reportedLength;
        host.reportedLength = 0;
        host.text = "[ ] Normal";
        host.revision++;
        await(document.update("doc", new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                List.of(new DocumentEventV2.TextDelta(0, previousLength, host.text.length())),
                0, 0, 0, host.revision - 1)));
        assertFalse(document.oversized());
        assertEquals(1, document.index.items().size());
    }

    @Test void editBeforeLongParagraphEndRetainsFollowingTask() {
        var host = new Host("[ ] First\n" + "a".repeat(10_000) + "\n[x] Last");
        var document = index(host);
        host.text = host.text.replaceFirst("aa", "ba");
        host.revision++;
        await(document.update("doc", new DocumentEventV2("doc", host.revision, DocumentEventV2.Kind.CHANGED,
                List.of(new DocumentEventV2.TextDelta(10, 1, 1)), 0, 0, 0, host.revision - 1)));
        assertEquals(2, document.index.items().size());
        assertTrue(document.index.items().getLast().task().completed());
    }

    @Test void removingDeadlinePreservesFollowingTab() {
        String line = "[ ] @2026-02-28\tNext";
        var task = TaskIndex.task(line, 0, line.length(), 0);
        var edit = TaskIndex.deadlineEdit(task, line, null);
        assertEquals(line.indexOf('\t'), edit.end());
    }

    private static TaskDocument index(Host host) {
        var document = new TaskDocument(host);
        await(document.update("doc", null));
        return document;
    }

    private static <T> T await(CompletionStage<T> operation) { return operation.toCompletableFuture().join(); }

    @Test void documentReadFailuresPreserveHostErrorsAndIgnoreStaleOrDeniedReads() {
        var host = new Host("[ ] Aufgabe");
        try (var plugin = new MarkdownTasks()) {
            await(plugin.activate(host, host.capabilities()));
            for (var failure : List.of(new SecurityException(), new java.util.ConcurrentModificationException())) {
                host.readFailure = new java.util.concurrent.CompletionException(failure);
                await(plugin.onShowView("doc"));
                assertNull(host.view);
            }
            var failure = new IllegalStateException("Host unavailable");
            host.readFailure = failure;
            var error = assertThrows(java.util.concurrent.CompletionException.class,
                    () -> await(plugin.onShowView("doc")));
            assertSame(failure, error.getCause());
            host.readFailure = null;
            await(plugin.onShowView("doc"));
            assertNotNull(host.view);
        }
    }

    private static final class Host implements PluginContextV2 {
        RuntimeException readFailure;
        String text;
        long revision = 7;
        int bytes;
        int reportedLength;
        boolean readOnly;
        boolean staleCaret;
        Set<String> features = Set.of("ui.panels", "editor.widgets", "editor.overlays", "editor.keyhooks");
        Set<Integer> codeStarts = Set.of(), tableStarts = Set.of(), headingStarts = Set.of();
        UiView view;
        EditorWidgetContribution widgets;
        EditorOverlays overlays;
        DocumentEdit edit;
        DocumentParagraphFormatting formatting;
        int listLevel;
        final List<DocumentCommand> commands = new ArrayList<>();
        final List<EditorHooks.Registration> hooks = new ArrayList<>();
        final Map<String, byte[]> files = new LinkedHashMap<>();
        final List<PluginWorkspace.Request> requests = new ArrayList<>();
        boolean incompleteListing;
        boolean denyWorkspace;
        int chunkSize = 65536;

        @Override public CompletionStage<Void> replaceOverlays(EditorOverlays next) {
            overlays = next;
            return CompletableFuture.completedFuture(null);
        }

        Host(String text) { this.text = text; }

        @Override public HostCapabilities capabilities() {
            return new HostCapabilities(2, PluginApi.V2_REVISION, features, 1048576);
        }

        @Override public CompletionStage<Void> registerHooks(EditorHooks.Registration registration) {
            hooks.add(registration);
            return CompletableFuture.completedFuture(null);
        }

        @Override public CompletionStage<PluginWorkspace.Result> workspace(PluginWorkspace.Request request) {
            requests.add(request);
            if (denyWorkspace) return CompletableFuture.failedFuture(new SecurityException("Workspace denied"));
            String target = request.target();
            return switch (request.operation()) {
                case LIST_MARKDOWN -> CompletableFuture.completedFuture(new PluginWorkspace.Result(
                        List.of(), target, String.join("\n", files.keySet()), 0, !incompleteListing));
                case READ_FILE -> {
                    byte[] data = files.get(request.path());
                    if (data == null) yield CompletableFuture.failedFuture(new SecurityException("File unavailable"));
                    int end = Math.min(request.offset() + chunkSize, data.length);
                    byte[] chunk = java.util.Arrays.copyOfRange(data, request.offset(), end);
                    yield CompletableFuture.completedFuture(new PluginWorkspace.Result(
                            List.of(), target, Base64.getEncoder().encodeToString(chunk), end, end == data.length));
                }
                case OPEN_PROJECT_MARKDOWN -> CompletableFuture.completedFuture(
                        new PluginWorkspace.Result(List.of(), target, "", 0, true));
                default -> throw new AssertionError(request);
            };
        }

        @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Full snapshot requested"); }

        @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
            if (readFailure != null) return CompletableFuture.failedFuture(readFailure);
            bytes += end - start;
            if (reportedLength > 0) {
                assertEquals(0, start);
                assertEquals(0, end);
                return CompletableFuture.completedFuture(new DocumentSlice(id, revision, reportedLength, 0, "", readOnly));
            }
            try { return CompletableFuture.completedFuture(DocumentSlice.from(snapshot(id), start, end)); }
            catch (IllegalArgumentException invalid) { return CompletableFuture.failedFuture(invalid); }
        }

        @Override public CompletionStage<DocumentCaret> readDocumentCaret(String id) {
            return CompletableFuture.completedFuture(new DocumentCaret(id, staleCaret ? revision - 1 : revision, text.length()));
        }

        @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
            command.validateAgainst(snapshot(command.documentId()));
            commands.add(command);
            return CompletableFuture.completedFuture(new DocumentCommand.Result(command.documentId(), revision, true));
        }

        @Override public CompletionStage<Long> applyParagraphFormatting(DocumentParagraphFormatting next) {
            next.validateAgainst(snapshot(next.documentId()));
            formatting = next;
            listLevel = next.spans().getFirst().style().indentation();
            return CompletableFuture.completedFuture(++revision);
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
                        DocumentParagraphFormatting.Alignment.LEFT, listLevel == 0
                                ? DocumentParagraphFormatting.ListStyle.NONE : DocumentParagraphFormatting.ListStyle.BULLETED,
                        listLevel, 1, false, false, table, table, codeStarts.contains(start)));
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

    @Test void shiftingUnindexedTextKeepsSectionsAndSkipsHeadingsInCursorWindows() {
        var index = new TaskIndex();
        var entries = new java.util.TreeMap<Integer, TaskIndex.Entry>();
        entries.put(10, new TaskIndex.Entry(null, 1, "Heading"));
        entries.put(20, new TaskIndex.Entry(TaskIndex.task("[ ] task", 20, 28, 0), 0, ""));
        index.reset(entries);
        assertNull(index.lookup(5, false));
        index.update(0, 1, 4, new java.util.TreeMap<>());
        assertEquals(23, index.lookup(23, true).start());
        assertEquals("Heading", index.items().getFirst().section());
        assertEquals(List.of(index.lookup(23, true)), index.around(40));
        index.update(30, 31, 32, new java.util.TreeMap<>());
        index.update(0, 1, 1, new java.util.TreeMap<>());
        assertEquals(23, index.items().getFirst().task().start());
    }

    @Test void indexShiftsUnmaterializedRowsAndSkipsHeadingsInBackwardWindows() {
        var index = new TaskIndex();
        var entries = new java.util.TreeMap<Integer, TaskIndex.Entry>();
        entries.put(10, new TaskIndex.Entry(TaskIndex.task("[ ] task", 10, 18, 0), 0, ""));
        for (int i = 0; i < 100; i++) entries.put(20 + i, new TaskIndex.Entry(null, 1, "Heading"));
        index.reset(entries);
        index.update(0, 0, 3, new java.util.TreeMap<>());
        assertEquals(13, index.lookup(13, true).start());
        assertEquals(1, index.around(200).size());
        assertEquals(13, index.items().getFirst().task().start());
        index.update(0, 0, 2, new java.util.TreeMap<>());
        assertEquals(15, index.items().getFirst().task().start());
    }

    @Test void indexKeepsOldViewsAndCursorWindowsAcrossSplices() {
        var index = new TaskIndex();
        var entries = new java.util.TreeMap<Integer, TaskIndex.Entry>();
        for (int i = 0; i < 400; i++) {
            int at = 16 * i;
            entries.put(at, new TaskIndex.Entry(TaskIndex.task("[ ] task", at, at + 8, 0), 0, ""));
        }
        index.reset(entries);
        var before = index.items();
        index.update(9, 10, 15, new java.util.TreeMap<>());
        assertEquals(16, before.get(1).task().start());
        assertEquals(21, index.items().get(1).task().start());
        assertEquals(22, index.lookup(21, true).marker());
        assertNull(index.lookup(16, true));
        assertEquals(21, index.lookup(26, false).start());
        assertEquals(256, index.around(10_000).size());
        assertEquals(16 * 144 + 5, index.around(10_000).getFirst().start());
        assertEquals(256, index.around(16 * 200 + 5).size());
        var changed = new java.util.TreeMap<Integer, TaskIndex.Entry>();
        changed.put(21, new TaskIndex.Entry(null, 1, "Section"));
        index.update(21, 37, 29, changed);
        assertNull(index.lookup(21, false));
        assertEquals("Section", index.items().get(1).section());
        assertEquals(29, index.items().get(1).task().start());
        assertEquals(399, index.items().size());
    }
}
