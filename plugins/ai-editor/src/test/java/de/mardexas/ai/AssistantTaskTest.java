package de.mardexas.ai;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginExternalServices;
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
    private final List<Request> calls = new ArrayList<>();
    private boolean stale;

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
                                new WorkspaceAutomation.OpenDocument(A, "First", 10, false, true, true, 2, 6),
                                new WorkspaceAutomation.OpenDocument(B, "Second", 10, false, true, false, -1, -1)), null, null, "");
                        case READ_RANGE -> new Result(List.of(), new DocumentSlice(request.target().id(), request.target().revision(), 10,
                                request.start(), "0123456789".substring(request.start(), request.end()), false), null, "");
                        case APPLY -> new Result(List.of(), null, null, "transaction");
                        case PREVIEW -> new Result(List.of(), null, null, "", List.of(), List.of(),
                                JsonParser.parseString("[{\"id\":\"a\"}]"));
                        case INSPECT -> new Result(List.of(), null, null, "", List.of(), List.of(),
                                JsonParser.parseString("{\"runs\":[{\"start\":2,\"end\":6,\"weight\":\"NORMAL\"}]}"));
                        default -> new Result(List.of(), null, null, "");
                    };
                    return CompletableFuture.completedFuture(result);
                });
        var task = new AssistantTask(host, "origin", selection, "mock", access, selected, direct);
        task.initialize("Überarbeite", "").toCompletableFuture().join();
        return task;
    }

    private static AssistantTask.Outcome act(AssistantTask task, String action) {
        return task.act(JsonParser.parseString(action).getAsJsonObject()).toCompletableFuture().join();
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
