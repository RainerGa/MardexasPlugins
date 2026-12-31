package de.mardexas.ai;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.DocumentParagraphFormatting;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.DocumentStructure;
import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginExternalServices;
import de.richmarkdown.plugins.TextEdit;
import de.richmarkdown.plugins.UiEvent;
import de.richmarkdown.plugins.UiView;
import de.richmarkdown.plugins.WorkspaceAutomation;
import de.richmarkdown.plugins.WorkspaceAutomation.Operation;
import de.richmarkdown.plugins.WorkspaceAutomation.Reference;
import de.richmarkdown.plugins.WorkspaceAutomation.Request;
import de.richmarkdown.plugins.WorkspaceAutomation.Result;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssistantTaskTest {
    private static final Reference A = new Reference("a", 1);
    private static final Reference B = new Reference("b", 2);
    private static final WorkspaceAutomation.OpenDocument SELECTED =
            new WorkspaceAutomation.OpenDocument(A, "First", 10, false, true, true, 2, 6);
    private final List<Request> calls = new ArrayList<>();
    private boolean stale;
    private boolean noChanges;
    private DocumentSlice rangeOverride;
    private com.google.gson.JsonElement inspectionOverride;

    private AssistantTask task(boolean selection) {
        return task(selection, null, null, true);
    }

    private AssistantTask task(boolean selection, Map<String, Boolean> access, WorkspaceAutomation.OpenDocument selected, boolean direct) {
        var host = (PluginContextV2) Proxy.newProxyInstance(PluginContextV2.class.getClassLoader(),
                new Class<?>[]{PluginContextV2.class}, (_, method, args) -> {
                    if (!method.getName().equals("automateWorkspace")) throw new UnsupportedOperationException();
                    var request = (Request) args[0];
                    calls.add(request);
                    if (stale && (request.operation() == Operation.APPLY || request.operation() == Operation.VERIFY))
                        return CompletableFuture.failedFuture(new java.util.ConcurrentModificationException());
                    Result result = switch (request.operation()) {
                        case LIST -> new Result(List.of(
                                SELECTED,
                                new WorkspaceAutomation.OpenDocument(B, "Second", 10, false, true, false, -1, -1)), null, null, "");
                        case SEARCH -> new Result(List.of(), null, null, "", List.of(
                                new WorkspaceAutomation.Match(2, 4), new WorkspaceAutomation.Match(5, 7),
                                new WorkspaceAutomation.Match(8, 10)));
                        case STRUCTURE -> new Result(List.of(), null, new DocumentStructure("a", 1, 10, 2, 8, true,
                                false, List.of(paragraph(2, 3, 1, false, 0), paragraph(3, 4, 0, true, 0),
                                        paragraph(4, 5, 0, false, 2), paragraph(5, 8, 0, false, 0))), "");
                        case COMMANDS -> new Result(List.of(), null, null, "", List.of(), List.of(
                                new WorkspaceAutomation.Command("menu.bold", "Fett", true),
                                new WorkspaceAutomation.Command("menu.italic", "Kursiv", false),
                                new WorkspaceAutomation.Command("plugin.run", "Plugin", true),
                                new WorkspaceAutomation.Command("menu.recentFiles.first", "Datei", true),
                                new WorkspaceAutomation.Command("menu.quit", "Beenden", true)));
                        case READ_RANGE -> new Result(List.of(), rangeOverride != null ? rangeOverride :
                                new DocumentSlice(request.target().id(), request.target().revision(), 10,
                                request.start(), "0123456789".substring(request.start(), request.end()), false), null, "");
                        case APPLY -> new Result(List.of(), null, null, noChanges ? "" : "transaction");
                        case PREVIEW -> new Result(List.of(), null, null, "", List.of(), List.of(),
                                JsonParser.parseString(noChanges ? "[]" : "[{\"id\":\"a\"}]"));
                        case INSPECT -> new Result(List.of(), null, null, "", List.of(), List.of(),
                                inspectionOverride != null ? inspectionOverride :
                                        JsonParser.parseString("{\"runs\":[{\"start\":2,\"end\":6,\"weight\":\"NORMAL\"}]}"));
                        default -> new Result(List.of(), null, null, "");
                    };
                    return CompletableFuture.completedFuture(result);
                });
        var task = access == null && selected == null && direct
                ? new AssistantTask(host, "origin", selection, "mock")
                : new AssistantTask(host, "origin", selection, "mock", access, selected, direct);
        task.initialize("Überarbeite", "").toCompletableFuture().join();
        return task;
    }

    private static AssistantTask.Outcome act(AssistantTask task, String action) {
        return task.act(JsonParser.parseString(action).getAsJsonObject()).toCompletableFuture().join();
    }

    private static DocumentStructure.Paragraph paragraph(int start, int end, int heading, boolean code, int table) {
        return new DocumentStructure.Paragraph(start, end, heading, DocumentParagraphFormatting.Alignment.LEFT,
                DocumentParagraphFormatting.ListStyle.NONE, 0, 1, false, false, table, table, code);
    }

    @Test void searchExcludesMatchesCrossingTheSelectionAndGuardsTheSourceRevision() {
        var task = task(true, Map.of("a", true), SELECTED, false);
        assertThrows(IllegalArgumentException.class, () -> act(task,
                """
                {"action":"search","doc":"D1","start":1,"query":"a"}
                """));
        assertEquals(1, calls.size());
        var outcome = act(task, """
                {"action":"search","doc":"D1","start":2,"query":"a"}
                """);
        assertEquals(Operation.SEARCH, calls.getLast().operation());
        assertEquals(A, calls.getLast().target());
        assertEquals(32, calls.getLast().end());
        assertEquals("a", calls.getLast().query());
        assertEquals(JsonParser.parseString("""
                {"doc":"D1","matches":[{"start":2,"end":4}]}
                """), JsonParser.parseString(outcome.message()));
        act(task, """
                {"action":"answer","message":"Found"}
                """);
        assertEquals(Operation.VERIFY, calls.getLast().operation());
        assertEquals(List.of(A), calls.getLast().sources());
    }

    @Test void structureStopsAtSelectionBoundaryAndKeepsOnlyFullyIncludedParagraphs() {
        var task = task(true, Map.of("a", true), SELECTED, false);
        assertThrows(IllegalArgumentException.class, () -> act(task,
                """
                {"action":"structure","doc":"D1","start":7}
                """));
        assertEquals(1, calls.size());
        var outcome = act(task, """
                {"action":"structure","doc":"D1","start":2}
                """);
        assertEquals(Operation.STRUCTURE, calls.getLast().operation());
        assertEquals(128, calls.getLast().end());
        assertEquals(JsonParser.parseString("""
                {"doc":"D1","paragraphs":[{"doc":"D1","start":2,"end":3,"heading":1},
                {"doc":"D1","start":3,"end":4,"code":true},{"doc":"D1","start":4,"end":5,"table":true}],
                "nextStart":6,"hasMore":false}
                """), JsonParser.parseString(outcome.message()));
        var full = task(false, Map.of("a", true), null, false);
        var page = JsonParser.parseString(act(full, """
                {"action":"structure","doc":"D1","start":2}
                """).message()).getAsJsonObject();
        assertTrue(page.get("hasMore").getAsBoolean());
        assertEquals(8, page.get("nextStart").getAsInt());
        assertEquals(4, page.getAsJsonArray("paragraphs").size());
    }

    @Test void commandsRequireWritableWholeDocumentAndExplicitApproval() {
        var task = task(false, Map.of("a", true), null, false);
        var commands = JsonParser.parseString(act(task, """
                {"action":"commands","doc":"D1"}
                """).message()).getAsJsonObject().getAsJsonArray("commands");
        assertEquals(1, commands.size());
        assertEquals("menu.bold", commands.get(0).getAsJsonObject().get("id").getAsString());
        for (String id : List.of("plugin.run", "menu.recentFiles.first", "menu.quit")) {
            assertThrows(IllegalArgumentException.class, () -> act(task,
                    """
                    {"action":"command","doc":"D1","id":"%s"}
                    """.formatted(id)));
        }
        String command = """
                {"action":"command","doc":"D1","id":"menu.bold"}
                """;
        assertThrows(IllegalArgumentException.class, () -> act(task(true, Map.of("a", true), SELECTED, false), command));
        assertThrows(IllegalArgumentException.class, () -> act(task(false, Map.of("a", false), null, false), command));
        assertEquals(List.of(Operation.LIST, Operation.COMMANDS, Operation.LIST, Operation.LIST),
                calls.stream().map(Request::operation).toList());
        act(task, command);
        assertTrue(task.hasProposal());
        assertEquals(Operation.LIST, calls.getLast().operation());
        task.approve(java.util.Set.of()).toCompletableFuture().join();
        assertEquals(Operation.COMMAND, calls.getLast().operation());
        assertEquals("menu.bold", calls.getLast().query());
        assertEquals(A, calls.getLast().target());
    }

    @Test void paragraphChangesCannotEscapeSelectionOrMixEditKinds() {
        var task = task(true, Map.of("a", true), SELECTED, false);
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"apply","changes":[{"doc":"D1","paragraphs":[{"start":2,"end":7,
                "style":{"headingLevel":2}}]}],"message":"Test"}
                """));
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"apply","changes":[{"doc":"D1","paragraphs":[],"edits":[]}],"message":"Test"}
                """));
        assertEquals(1, calls.size());
        act(task, """
                {"action":"apply","changes":[{"doc":"D1","paragraphs":[{"start":2,"end":6,
                "style":{"headingLevel":2}}]}],"message":"Test"}
                """);
        assertEquals(Operation.PREVIEW, calls.getLast().operation());
        var span = calls.getLast().changes().getFirst().paragraphs().getFirst();
        assertEquals(2, span.start());
        assertEquals(6, span.end());
        assertEquals(2, span.style().headingLevel());
    }

    @Test void partialApprovalAppliesOnlySelectedTextEditsAndRetainsReadGuards() {
        var task = task(false, Map.of("a", true), null, false);
        act(task, """
                {"action":"read","ranges":[{"doc":"D1","start":0,"end":3},{"doc":"D1","start":3,"end":6}]}
                """);
        act(task, """
                {"action":"apply","changes":[{"doc":"D1","edits":[{"start":0,"end":2,"text":"First"},
                {"start":2,"end":6,"text":"Second"}]}],"message":"Test"}
                """);
        assertEquals(Operation.PREVIEW, calls.getLast().operation());
        assertEquals(2, calls.getLast().changes().getFirst().text().size());
        assertEquals("transaction", task.approve(java.util.Set.of("a/1")).toCompletableFuture().join().transaction());
        assertEquals(Operation.APPLY, calls.getLast().operation());
        assertEquals(List.of(new TextEdit(2, 6, "Second")), calls.getLast().changes().getFirst().text());
        assertEquals(List.of(A), calls.getLast().sources());
    }

    @Test void changedSelectionOrClosedDocumentStopsInitializationBeforeModelAccess() {
        var shortened = new WorkspaceAutomation.OpenDocument(A, "First", 10, false, true, true, 2, 5);
        assertThrows(CompletionException.class, () -> task(true, Map.of("a", true), shortened, false));
        calls.clear();
        var changed = new WorkspaceAutomation.OpenDocument(A, "First", 10, false, true, true, 3, 6);
        assertThrows(CompletionException.class, () -> task(true, Map.of("a", true), changed, false));
        assertThrows(CompletionException.class, () -> task(false, Map.of("closed", true), null, false));
        assertEquals(List.of(Operation.LIST, Operation.LIST), calls.stream().map(Request::operation).toList());
    }

    @Test void emptyPreviewAndEmptyTransactionReportNoChanges() {
        noChanges = true;
        for (boolean direct : List.of(false, true)) {
            var task = task(false, null, null, direct);
            act(task, """
                    {"action":"read","ranges":[{"doc":"D1","start":0,"end":3}]}
                    """);
            var result = act(task, """
                    {"action":"apply","changes":[{"doc":"D1","edits":[{"start":0,"end":2,"text":"First"}]}],
                     "message":"Test"}
                    """);
            assertEquals("Keine passenden Änderungen gefunden.", result.message());
            assertFalse(task.hasProposal());
            assertTrue(result.transaction().isEmpty());
            assertEquals(direct ? Operation.APPLY : Operation.PREVIEW, calls.getLast().operation());
        }
    }

    @Test void inspectionDefaultsToAnEmptyRangeAndRejectsReversedCoordinates() {
        var task = task(false);
        act(task, """
                {"action":"inspect","doc":"D1","kind":"FORMATTING"}
                """);
        assertEquals(0, calls.getLast().start());
        assertEquals(0, calls.getLast().end());
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"inspect","doc":"D1","kind":"FORMATTING","start":4,"end":3}
                """));
        var restricted = task(true, Map.of("a", true), SELECTED, false);
        assertThrows(IllegalArgumentException.class, () -> act(restricted, """
                {"action":"structure","doc":"D1","start":1}
                """));
        assertEquals(Operation.LIST, calls.getLast().operation());
    }

    @Test void invalidActionsCannotReadOrModifyUnapprovedRanges() {
        var task = task(true, Map.of("a", true), SELECTED, false);
        for (String invalid : List.of(
                """
                {"action":"read","ranges":[{"doc":"D1","start":1,"end":6}]}
                """,
                """
                {"action":"inspect","doc":"D1","kind":"FORMATTING","start":2,"end":6}
                """,
                """
                {"action":"answer","message":"Finding","references":[{"doc":"D1","start":3}]}
                """,
                """
                {"action":"apply","changes":[{"doc":"D1","edits":[{"start":2,"end":6,"text":"Unseen"}]}],"message":"Test"}
                """,
                """
                {"action":"delete"}
                """)) {
            assertThrows(IllegalArgumentException.class, () -> act(task, invalid));
        }
        assertEquals(List.of(Operation.LIST), calls.stream().map(Request::operation).toList());
        assertFalse(task.hasProposal());
    }

    @Test void repeatedActionsAndInvalidCommandBoundsAreRejectedBeforeDispatch() {
        var task = task(false);
        String query = """
                {"action":"search","doc":"D1","start":2,"query":"a"}
                """;
        act(task, query);
        act(task, query);
        assertThrows(IllegalStateException.class, () -> act(task, query));
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"command","doc":"D1","id":"menu.bold","start":2}
                """));
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"command","doc":"D1","id":"menu.bold","start":3,"end":2}
                """));
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"inspect","doc":"D1","kind":"FORMATTING","start":2,"end":11}
                """));
        assertEquals(List.of(Operation.LIST, Operation.SEARCH, Operation.SEARCH),
                calls.stream().map(Request::operation).toList());
    }

    @Test void mismatchedHostSlicesAreRejectedBeforeCachingOrChargingTheBudget() {
        for (var invalid : List.of(new DocumentSlice("b", 1, 10, 2, "23", false),
                new DocumentSlice("a", 2, 10, 2, "23", false),
                new DocumentSlice("a", 1, 10, 3, "34", false),
                new DocumentSlice("a", 1, 10, 2, "2", false))) {
            var task = task(false);
            rangeOverride = invalid;
            String action = """
                    {"action":"read","ranges":[{"doc":"D1","start":2,"end":4}]}
                    """;
            var failure = assertThrows(java.util.concurrent.CompletionException.class, () -> act(task, action));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertEquals(0, task.readUnits);
            rangeOverride = null;
            assertTrue(act(task, action).message().contains("\"text\":\"23\""));
            assertEquals(2, task.readUnits);
        }
    }

    @Test void inspectionBudgetRejectsOversizedRepliesAndCumulativeOverflow() {
        String action = """
                {"action":"inspect","doc":"D1","kind":"FORMATTING","start":2,"end":6}
                """;
        for (int initial : List.of(0, ModelProtocol.MAX_READ_UNITS)) {
            var task = task(false);
            task.readUnits = initial;
            inspectionOverride = new com.google.gson.JsonPrimitive("x".repeat(initial == 0 ? 24000 : 1));
            var failure = assertThrows(java.util.concurrent.CompletionException.class, () -> act(task, action));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertEquals(initial, task.readUnits);
        }
    }

    @Test void exhaustedReadBudgetRequestsCheckpointInsteadOfFetchingMoreData() {
        var task = task(false);
        task.readUnits = ModelProtocol.MAX_READ_UNITS;
        var result = act(task, """
                {"action":"read","ranges":[{"doc":"D1","start":1,"end":5}]}
                """);
        var range = JsonParser.parseString(result.message()).getAsJsonObject()
                .getAsJsonArray("ranges").get(0).getAsJsonObject();
        assertEquals(1, range.get("start").getAsInt());
        assertEquals(1, range.get("end").getAsInt());
        assertTrue(range.get("message").getAsString().contains("checkpoint"));
        assertFalse(range.has("text"));
        assertEquals(1, calls.size());
    }

    @Test void scopedProposalCannotReadExcludedDocumentsOrWriteReadOnlySources() {
        var task = task(false, Map.of("a", true), null, false);
        assertThrows(IllegalArgumentException.class, () -> act(task,
                """
                {"action":"read","ranges":[{"doc":"D2","start":0,"end":2}]}
                """));
        var result = act(task, """
                {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"Done"}
                """);
        assertTrue(result.transaction().isEmpty());
        assertTrue(task.hasProposal());
        assertEquals(Operation.PREVIEW, calls.getLast().operation());
        assertEquals("transaction", task.approve(java.util.Set.of("a")).toCompletableFuture().join().transaction());
        var readOnly = task(false, Map.of("a", false), null, false);
        assertThrows(IllegalArgumentException.class, () -> act(readOnly, """
                {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"Done"}
                """));
    }

    @Test void localLibraryRejectsCorruptAndOversizedData() {
        assertEquals(AssistantLibrary.empty(), AssistantLibrary.decode(
                new de.richmarkdown.plugins.PluginSettings.Snapshot(0, Map.of())));
        String invalid = Base64.getEncoder().encodeToString("null".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> AssistantLibrary.decode(
                new de.richmarkdown.plugins.PluginSettings.Snapshot(1, Map.of("data0", invalid))));
        var data = AssistantLibrary.empty();
        data.templates().put("Too large", "x".repeat(49_152));
        assertThrows(IllegalStateException.class, () -> AssistantLibrary.encode(data));
    }

    @Test void savedLibraryRoundTripsThroughBrokerSettings() {
        var data = AssistantLibrary.empty();
        data.conversations().put("saved", new AssistantLibrary.Conversation("Test", List.of(new AssistantLibrary.Message("Du", "Grüße 🌍"))));
        data.templates().put("Brief", "Bitte überarbeiten");
        var values = AssistantLibrary.encode(data);
        AssistantLibrary.schema().validate(values);
        assertEquals(data, AssistantLibrary.decode(new de.richmarkdown.plugins.PluginSettings.Snapshot(1, values)));
    }

    @Test void structuralAndLiteralActionsNeedNoDocumentContent() {
        var task = task(false);
        String initial = new String(Base64.getDecoder().decode(ModelProtocol.request(task.model, task.messages)), StandardCharsets.UTF_8);
        assertFalse(initial.contains("0123456789"));
        var outcome = act(task, """
                {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}},
                {"doc":"D2","literal":{"find":"old","replacement":"new"}}],"message":"Fertig"}
                """);
        assertEquals("transaction", outcome.transaction());
        assertEquals(List.of(Operation.LIST, Operation.APPLY), calls.stream().map(Request::operation).toList());
        assertEquals(0, task.readUnits);
        assertEquals(1, calls.getLast().changes().getFirst().heading().to());
        assertEquals("old", calls.getLast().changes().getLast().literal().find());
    }

    @Test void multipleOpenDocumentsUseOnlyRequestedRangesAndGuardSources() {
        var task = task(true);
        String read = """
                {"action":"read","ranges":[{"doc":"D1","start":2,"end":6},{"doc":"D2","start":4,"end":7}]}
                """;
        assertTrue(act(task, read).message().contains("2345"));
        assertFalse(act(task, read).message().contains("2345"));
        assertEquals(7, task.readUnits);
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"apply","changes":[{"doc":"D1","edits":[{"start":1,"end":6,"text":"bad"}]}],"message":"x"}
                """));
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"read","ranges":[{"doc":"D3","start":0,"end":1}]}
                """));
        var outcome = act(task, """
                {"action":"apply","changes":[{"doc":"D1","edits":[{"start":2,"end":6,"text":"new"}]}],"message":"x"}
                """);
        assertEquals("transaction", outcome.transaction());
        assertEquals(List.of(A, B), calls.getLast().sources());
    }

    @Test void shortReadMayOmitEndOrStopAtDocumentBoundaryWithoutExpandingScope() {
        var task = task(false);
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"read","ranges":[{"doc":"D1","start":0,"end":5},{"doc":"D2","start":12,"end":20}]}
                """));
        assertEquals(List.of(Operation.LIST), calls.stream().map(Request::operation).toList());
        var outcome = act(task, """
                {"action":"read","ranges":[{"doc":"D1","start":7,"end":100},{"doc":"D2","start":8}]}
                """);
        assertTrue(outcome.message().contains("789"));
        assertEquals(5, task.readUnits);
        assertEquals(10, calls.get(1).end());
        assertEquals(10, calls.get(2).end());
    }

    @Test void nativeCommandsUseTheCapturedSelection() {
        var task = task(true);
        act(task, """
                {"action":"command","doc":"D1","id":"menu.bold"}
                """);
        assertEquals(2, calls.getLast().start());
        assertEquals(6, calls.getLast().end());
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"command","doc":"D1","id":"menu.bold","start":0,"end":6}
                """));
    }

    @Test void tableInspectionAndTransformsRequireApprovalForTheWholeDocument() {
        var task = task(false, Map.of("a", true), null, false);
        inspectionOverride = JsonParser.parseString("""
                {"start":2,"end":6,"rows":[["A","😀"],["","B"]]}
                """);
        var inspection = act(task, """
                {"action":"inspect","doc":"D1","kind":"TABLE","start":2}
                """);
        assertEquals(inspectionOverride, JsonParser.parseString(inspection.message()).getAsJsonObject().get("data"));
        assertEquals(Operation.INSPECT, calls.getLast().operation());
        assertEquals("TABLE", calls.getLast().query());
        assertEquals(2, calls.getLast().start());
        assertEquals(2, calls.getLast().end());
        act(task, """
                {"action":"apply","changes":[{"doc":"D1","native":{"kind":"TABLE_TRANSFORM",
                "payload":{"position":2,"operation":"PASTE","row":1,"column":0,"cells":[["😀","A|B"]]}}}],
                "message":"Tabelle aktualisiert"}
                """);
        var preview = calls.getLast();
        assertEquals(Operation.PREVIEW, preview.operation());
        assertEquals(List.of(A), preview.sources());
        var edit = preview.changes().getFirst().nativeEdit();
        assertEquals(0, edit.scopeStart());
        assertEquals(10, edit.scopeEnd());
        assertEquals(de.richmarkdown.plugins.WorkspaceNative.Kind.TABLE_TRANSFORM, edit.kind());
        assertEquals("", task.approve(java.util.Set.of("a/0")).toCompletableFuture().join().transaction());
        assertSame(preview, calls.getLast());
        assertEquals("transaction", task.approve(java.util.Set.of("a")).toCompletableFuture().join().transaction());
        assertEquals(Operation.APPLY, calls.getLast().operation());
        assertEquals(preview.changes(), calls.getLast().changes());
        assertEquals(preview.sources(), calls.getLast().sources());
    }

    @Test void partialSelectionBlocksTableInspectionAndLimitsTheProposedEdit() {
        var task = task(true, Map.of("a", true), SELECTED, false);
        assertThrows(IllegalArgumentException.class, () -> act(task, """
                {"action":"inspect","doc":"D1","kind":"TABLE","start":2,"end":6}
                """));
        assertEquals(Operation.LIST, calls.getLast().operation());
        act(task, """
                {"action":"apply","changes":[{"doc":"D1","native":{"kind":"TABLE",
                "payload":{"position":2,"operation":"REMOVE","table":null}}}],"message":"Entfernen"}
                """);
        assertEquals(Operation.PREVIEW, calls.getLast().operation());
        var edit = calls.getLast().changes().getFirst().nativeEdit();
        assertEquals(2, edit.scopeStart());
        assertEquals(6, edit.scopeEnd());
        assertEquals(de.richmarkdown.plugins.WorkspaceNative.Kind.TABLE, edit.kind());
        assertEquals("", task.approve(java.util.Set.of()).toCompletableFuture().join().transaction());
        assertEquals(Operation.PREVIEW, calls.getLast().operation());
    }

    @Test void nativeSchemaInspectionAndSelectionAreBounded() {
        var task = task(true);
        for (var kind : de.richmarkdown.plugins.WorkspaceNative.Kind.values()) {
            assertFalse(ModelProtocol.nativeSchema(kind.name()).get("payload").getAsString().isBlank());
        }
        var schema = act(task, """
                {"action":"schema","kind":"FORMAT"}
                """);
        assertTrue(schema.message().contains("fontFamily"));
        assertEquals(1, calls.size());
        var inspection = act(task, """
                {"action":"inspect","doc":"D1","kind":"FORMATTING","start":2,"end":6}
                """);
        assertTrue(inspection.message().contains("NORMAL"));
        assertEquals(Operation.INSPECT, calls.getLast().operation());
        assertTrue(task.readUnits > 0);
        act(task, """
                {"action":"apply","changes":[{"doc":"D1","native":{"kind":"FORMAT",
                "payload":{"spans":[{"start":2,"end":6,"bold":true}]}}}],"message":"Fertig"}
                """);
        var change = calls.getLast().changes().getFirst().nativeEdit();
        assertEquals(2, change.scopeStart());
        assertEquals(6, change.scopeEnd());
        assertEquals(de.richmarkdown.plugins.WorkspaceNative.Kind.FORMAT, change.kind());
        assertEquals(List.of(A), calls.getLast().sources());
    }

    @Test void parameterizedViewCommandsRemainHostMediated() {
        var task = task(false);
        act(task, """
                {"action":"command","doc":"D1","id":"view.zoom","argument":"150"}
                """);
        assertEquals("view.zoom", calls.getLast().query());
        assertEquals("150", calls.getLast().argument());
        assertEquals(Operation.COMMAND, calls.getLast().operation());
    }

    @Test void staleSourcesPreventFinalAnswerOrEdit() {
        var task = task(false);
        act(task, """
                {"action":"read","ranges":[{"doc":"D2","start":0,"end":4}]}
                """);
        stale = true;
        assertThrows(CompletionException.class, () -> act(task, """
                {"action":"answer","message":"Fehler","references":[{"doc":"D2","start":2}]}
                """));
        assertThrows(CompletionException.class, () -> act(task, """
                {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"x"}
                """));
    }

    @Test void checkpointReleasesPreviousContextButRetainsRevisionGuards() {
        var task = task(false);
        var read = act(task, """
                {"action":"read","ranges":[{"doc":"D2","start":0,"end":10}]}
                """);
        task.messages.add(new ModelProtocol.Message("user", read.message()));
        var checkpoint = act(task, """
                {"action":"checkpoint","notes":"D2 evidence near offset 0"}
                """);
        assertEquals(2, task.messages.size());
        assertTrue(checkpoint.message().contains("D2 evidence"));
        assertFalse(checkpoint.message().contains("0123456789"));
        stale = true;
        assertThrows(CompletionException.class, () -> act(task, """
                {"action":"answer","message":"Finding","references":[{"doc":"D2","start":0}]}
                """));
    }

    @Test void failedTransactionOffersRetryAgainstFreshDocuments() {
        var views = new AtomicReference<UiView>();
        var requests = new ArrayList<PluginExternalServices.AsyncHttpRequest>();
        var host = (PluginContextV2) Proxy.newProxyInstance(PluginContextV2.class.getClassLoader(),
                new Class<?>[]{PluginContextV2.class}, (_, method, args) -> switch (method.getName()) {
                    case "publishUiView" -> {
                        views.set((UiView) args[0]);
                        yield CompletableFuture.completedFuture(null);
                    }
                    case "httpConfigurationDetails" -> CompletableFuture.completedFuture(new PluginExternalServices.HttpConfiguration("mock", "generation"));
                    case "submitConfiguredHttp" -> {
                        requests.add(((PluginExternalServices.ConfiguredHttpRequest) args[0]).request());
                        yield CompletableFuture.completedFuture(null);
                    }
                    case "automateWorkspace" -> {
                        var request = (Request) args[0];
                        calls.add(request);
                        if (request.operation() == Operation.PREVIEW)
                            yield CompletableFuture.failedFuture(new java.util.ConcurrentModificationException());
                        var doc = new WorkspaceAutomation.OpenDocument(A, requests.isEmpty() ? "First" : "Updated", 10,
                                false, true, true, -1, -1);
                        yield CompletableFuture.completedFuture(new Result(List.of(doc), null, null, ""));
                    }
                    default -> throw new UnsupportedOperationException();
                });
        try (var assistant = new EditorAssistant()) {
            assistant.activate(host, null).toCompletableFuture().join();
            assistant.execute(new PluginCommand("chat", "origin")).toCompletableFuture().join();
            assistant.onUiEvent(new UiEvent("origin", "ai-editor", "send", "click",
                    Map.of("input", "Convert headings"))).toCompletableFuture().join();
            var invalid = new com.google.gson.JsonObject();
            invalid.addProperty("content", "{\"action\":\"apply\",\"changes\":[{\"doc\":\"D1\",\"heading\":{\"from\":9,\"to\":1}}],\"message\":\"Done\"}");
            var invalidChoice = new com.google.gson.JsonObject();
            invalidChoice.add("message", invalid);
            var invalidChoices = new com.google.gson.JsonArray();
            invalidChoices.add(invalidChoice);
            var invalidReply = new com.google.gson.JsonObject();
            invalidReply.add("choices", invalidChoices);
            String invalidData = Base64.getEncoder().encodeToString(invalidReply.toString().getBytes(StandardCharsets.UTF_8));
            assistant.onHttpResult(new PluginExternalServices.AsyncHttpResult("origin", requests.getFirst().requestId(),
                    new PluginExternalServices.HttpResult(200, Map.of(), invalidData), "")).toCompletableFuture().join();
            assertEquals(List.of(Operation.LIST, Operation.LIST), calls.stream().map(Request::operation).toList());
            assertTrue(new String(Base64.getDecoder().decode(requests.getLast().data()), StandardCharsets.UTF_8)
                    .contains("EDITOR VALIDATION ERROR"));
            var action = new com.google.gson.JsonObject();
            action.addProperty("content", "{\"action\":\"apply\",\"changes\":[{\"doc\":\"D1\",\"heading\":{\"from\":2,\"to\":1}}],\"message\":\"Done\"}");
            var choice = new com.google.gson.JsonObject();
            choice.add("message", action);
            var choices = new com.google.gson.JsonArray();
            choices.add(choice);
            var reply = new com.google.gson.JsonObject();
            reply.add("choices", choices);
            String data = Base64.getEncoder().encodeToString(reply.toString().getBytes(StandardCharsets.UTF_8));
            assistant.onHttpResult(new PluginExternalServices.AsyncHttpResult("origin", requests.getLast().requestId(),
                    new PluginExternalServices.HttpResult(200, Map.of(), data), "")).toCompletableFuture().join();
            var composer = views.get().root().children().getLast();
            assertEquals("composer", composer.id());
            assertTrue(composer.children().getFirst().children().stream().flatMap(node -> node.children().stream())
                    .anyMatch(node -> node.id().equals("retry") && node.enabled()));
            assistant.onUiEvent(new UiEvent("origin", "ai-editor", "retry", "click", Map.of())).toCompletableFuture().join();
            assertEquals(List.of(Operation.LIST, Operation.LIST, Operation.PREVIEW, Operation.LIST), calls.stream().map(Request::operation).toList());
            String fresh = new String(Base64.getDecoder().decode(requests.getLast().data()), StandardCharsets.UTF_8);
            assertTrue(fresh.contains("Updated"));
            assertTrue(fresh.contains("Convert headings"));
        }
    }

    @Test void staleUiEventAfterRunnerRestartPreservesDraftWithoutApplyingOldApproval() {
        var views = new AtomicReference<UiView>();
        var host = (PluginContextV2) Proxy.newProxyInstance(PluginContextV2.class.getClassLoader(),
                new Class<?>[]{PluginContextV2.class}, (_, method, args) -> switch (method.getName()) {
                    case "publishUiView" -> {
                        views.set((UiView) args[0]);
                        yield CompletableFuture.completedFuture(null);
                    }
                    case "httpConfigurationDetails" -> CompletableFuture.completedFuture(new PluginExternalServices.HttpConfiguration("mock", "generation"));
                    case "automateWorkspace" -> {
                        var request = (Request) args[0];
                        calls.add(request);
                        assertEquals(Operation.LIST, request.operation());
                        yield CompletableFuture.completedFuture(new Result(List.of(
                                new WorkspaceAutomation.OpenDocument(A, "First", 10, false, true, true, -1, -1)),
                                null, null, ""));
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        try (var assistant = new EditorAssistant()) {
            assistant.activate(host, null).toCompletableFuture().join();
            assertEquals(List.of("chat", "scope.mark", "scope.document", "scope.selected", "scope.all", "improve", "proofread", "shorten", "expand", "summarize", "structure", "translate"),
                    assistant.contributions().commands().stream().map(command -> command.id()).toList());
            assistant.onUiEvent(new UiEvent("origin", "ai-editor", "approve", "click",
                    Map.of("input", "Draft instruction"))).toCompletableFuture().join();
            assertEquals(List.of(Operation.LIST), calls.stream().map(Request::operation).toList());
            String view = ModelProtocol.JSON.toJson(views.get());
            assertTrue(view.contains("Draft instruction"));
            assertTrue(view.contains("Plugin-Prozess wurde erneuert"));
        }
    }

    @Test void decodesUsageAndRejectsOversizeContext() {
        String json = """
                {"choices":[{"message":{"content":"{\\"action\\":\\"answer\\",\\"message\\":\\"Done\\"}"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":12,"completion_tokens":3}}
                """;
        var reply = ModelProtocol.parse(200, Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));
        assertTrue(reply.measured());
        assertEquals(12, reply.promptTokens());
        assertEquals(3, reply.completionTokens());
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.request("mock",
                List.of(new ModelProtocol.Message("user", "x".repeat(60_001)))));
    }
    @Test void malformedModelFieldsFailBeforeWorkspaceDispatch() {
        var task = task(false);
        for (String invalid : List.of("{}", "{\"action\":1}", "{\"action\":\"read\"}",
                "{\"action\":\"read\",\"ranges\":{}}", "{\"action\":\"search\",\"doc\":\"D1\",\"query\":\"a\"}",
                "{\"action\":\"structure\",\"doc\":\"D1\",\"start\":-1}",
                "{\"action\":\"structure\",\"doc\":\"D1\",\"start\":1.5}",
                "{\"action\":\"structure\",\"doc\":\"D1\",\"start\":\"2\"}")) {
            assertThrows(IllegalArgumentException.class, () -> act(task, invalid));
        }
        assertEquals(1, calls.size());
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.request("", List.of()));
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.request("x".repeat(257), List.of()));
    }

    @Test void protocolReportsStatusAndIncompleteResponsesWithoutEchoingProviderData() {
        var errors = Map.of(401, "Zugangsschlüssel", 403, "Anbieterfreigaben", 404, "Modell-ID",
                429, "Anfragelimit", 500, "nicht verfügbar", 400, "Modell und Endpunkt");
        for (var entry : errors.entrySet()) {
            var error = assertThrows(IllegalArgumentException.class, () -> ModelProtocol.parse(entry.getKey(),
                    Base64.getEncoder().encodeToString("provider secret".getBytes(StandardCharsets.UTF_8))));
            assertTrue(error.getMessage().contains(entry.getValue()));
            assertFalse(error.getMessage().contains("provider secret"));
        }
        String empty = Base64.getEncoder().encodeToString("{\"choices\":[]}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.parse(200, empty));
        String truncated = Base64.getEncoder().encodeToString("""
                {"choices":[{"finish_reason":"length","message":{"content":"partial"}}]}
                """.getBytes(StandardCharsets.UTF_8));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ModelProtocol.parse(200, truncated))
                .getMessage().contains("Ausgabelimit"));
    }

    @Test void optionalMessageFieldsKeepTheWireSizeExact() {
        for (var message : java.util.Arrays.asList(null, new ModelProtocol.Message(null, "Text"),
                new ModelProtocol.Message("user", null))) {
            var messages = java.util.Collections.singletonList(message);
            for (boolean structured : List.of(false, true)) {
                var bytes = Base64.getDecoder().decode(ModelProtocol.request("model", messages, structured));
                assertEquals(bytes.length, ModelProtocol.requestBytes("model", messages, structured));
                var body = com.google.gson.JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                assertEquals(structured, body.has("response_format"));
                var entry = body.getAsJsonArray("messages").get(0);
                if (message == null) {
                    assertTrue(entry.isJsonNull());
                } else {
                    assertEquals(message, ModelProtocol.JSON.fromJson(entry, ModelProtocol.Message.class));
                }
            }
        }
    }

    @Test void absentChoicesAndMalformedActionsCannotProduceAnAction() {
        String missing = Base64.getEncoder().encodeToString("{}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.parse(200, missing));
        for (String content : List.of("{", "[]", "<think>unfinished", "```json\n{}")) {
            var message = new com.google.gson.JsonObject();
            message.addProperty("content", content);
            var choice = new com.google.gson.JsonObject();
            choice.add("message", message);
            var body = new com.google.gson.JsonObject();
            body.add("choices", ModelProtocol.JSON.toJsonTree(List.of(choice)));
            String encoded = Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_8));
            assertNull(ModelProtocol.parse(200, encoded).action());
        }
    }

    @Test void structuredOutputFallbackRequiresBothAClientErrorAndAnExplicitHint() {
        for (String hint : List.of("JSON_SCHEMA", "structured output", "response_format", "unknown model")) {
            String encoded = Base64.getEncoder().encodeToString(hint.getBytes(StandardCharsets.UTF_8));
            for (int status : List.of(400, 422, 500)) {
                assertEquals(status != 500 && !hint.equals("unknown model"),
                        ModelProtocol.unsupportedStructuredOutput(status, encoded));
            }
        }
    }

    @Test void fencedActionsAndIncompleteUsageAreParsedIndependently() {
        var body = JsonParser.parseString("""
                {"choices":[{"message":{}}],"usage":{"prompt_tokens":12}}
                """).getAsJsonObject();
        var message = body.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
        message.addProperty("content", "```json\n{\"action\":\"answer\"}\n```");
        var reply = ModelProtocol.parse(200, Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals("answer", reply.action().get("action").getAsString());
        assertFalse(reply.measured());
        assertEquals(0, reply.promptTokens());
        for (String value : List.of("null", "42", "[]")) {
            message.add("content", JsonParser.parseString(value));
            reply = ModelProtocol.parse(200, Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_8)));
            assertNull(reply.action());
        }
    }

    @Test void modelFieldsRequireCorrectTypesAndRespectInclusiveLimits() {
        var fields = JsonParser.parseString("""
                {"text":"abc","index":2147483647,"items":[1,2],"wrong":{},"number":1}
                """).getAsJsonObject();
        assertEquals("abc", ModelProtocol.string(fields, "text", 3));
        assertEquals(Integer.MAX_VALUE, ModelProtocol.integer(fields, "index"));
        assertEquals(2, ModelProtocol.array(fields, "items", 2).size());
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.string(fields, "text", 2));
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.array(fields, "items", 1));
        for (String key : List.of("missing", "wrong", "text")) {
            assertThrows(IllegalArgumentException.class, () -> ModelProtocol.integer(fields, key));
            assertThrows(IllegalArgumentException.class, () -> ModelProtocol.array(fields, key, 2));
        }
        for (String key : List.of("missing", "wrong", "number")) {
            assertThrows(IllegalArgumentException.class, () -> ModelProtocol.string(fields, key, 3));
        }
        for (String value : List.of("a\0b", Character.toString((char) 0xd800))) {
            fields.addProperty("text", value);
            assertThrows(IllegalArgumentException.class, () -> ModelProtocol.string(fields, "text", 3));
        }
        for (String value : List.of("-1", "1.5", "1e2", "2147483648", "10000000000")) {
            fields.add("index", JsonParser.parseString(value));
            assertThrows(IllegalArgumentException.class, () -> ModelProtocol.integer(fields, "index"));
        }
    }

    @Test void structuredResponseAndMalformedActionRemainBounded() {
        var messages = List.of(new ModelProtocol.Message("user", "Read a paragraph"));
        var structured = ModelProtocol.JSON.fromJson(new String(Base64.getDecoder().decode(
                ModelProtocol.request("mock", messages)), StandardCharsets.UTF_8), com.google.gson.JsonObject.class);
        assertEquals("json_schema", structured.getAsJsonObject("response_format").get("type").getAsString());
        var plain = ModelProtocol.JSON.fromJson(new String(Base64.getDecoder().decode(
                ModelProtocol.request("mock", messages, false)), StandardCharsets.UTF_8), com.google.gson.JsonObject.class);
        assertFalse(plain.has("response_format"));
        String unsupported = Base64.getEncoder().encodeToString("response_format unsupported".getBytes(StandardCharsets.UTF_8));
        assertTrue(ModelProtocol.unsupportedStructuredOutput(400, unsupported));
        assertFalse(ModelProtocol.unsupportedStructuredOutput(500, unsupported));
        var malformed = new com.google.gson.JsonObject();
        malformed.addProperty("content", "{invalid JSON");
        var choice = new com.google.gson.JsonObject(); choice.add("message", malformed);
        var choices = new com.google.gson.JsonArray(); choices.add(choice);
        var body = new com.google.gson.JsonObject(); body.add("choices", choices);
        var reply = ModelProtocol.parse(200, Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_8)));
        assertNull(reply.action());
        malformed.addProperty("content", "<think>reasoning</think> {\"action\":\"answer\",\"message\":\"Done\"}");
        reply = ModelProtocol.parse(200, Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals("answer", reply.action().get("action").getAsString());
    }
}
