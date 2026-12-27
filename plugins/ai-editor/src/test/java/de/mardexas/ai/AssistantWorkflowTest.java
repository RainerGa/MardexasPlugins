package de.mardexas.ai;

import de.richmarkdown.plugins.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssistantWorkflowTest {
    private static final String DOCUMENT = "origin";

    private static final class Fixture implements AutoCloseable {
        final EditorAssistant assistant = new EditorAssistant();
        final List<PluginExternalServices.ConfiguredHttpRequest> requests = new ArrayList<>();
        PluginSettings.Snapshot settings;
        UiView view;
        int lists;
        boolean secondTab;
        boolean marked;
        String model = "mock";
        boolean firstTabClosed;
        int publications;
        int writes;
        WorkspaceAutomation.Request revealed;
        long revision = 1;
        String generation = "profile-one";
        boolean failWrite;
        boolean confirmDialog;
        int dialogs;

        PluginContextV2 host;
        de.richmarkdown.plugins.PluginSessionData session = new de.richmarkdown.plugins.PluginSessionData("library", 0, "");

        Fixture(AssistantLibrary.Data library, boolean modal) {
            this(library, modal, true);
        }

        Fixture(AssistantLibrary.Data library, boolean modal, boolean storage) {
            settings = new PluginSettings.Snapshot(1, AssistantLibrary.encode(library));
            host = (PluginContextV2) Proxy.newProxyInstance(PluginContextV2.class.getClassLoader(),
                    new Class<?>[]{PluginContextV2.class}, (_, method, args) -> switch (method.getName()) {
                case "publishUiView" -> { view = (UiView) args[0]; publications++; yield completed(null); }
                case "httpConfigurationDetails" -> completed(new PluginExternalServices.HttpConfiguration(model, generation));
                case "submitConfiguredHttp" -> { requests.add((PluginExternalServices.ConfiguredHttpRequest) args[0]); yield completed(null); }
                case "cancelHttp" -> completed(null);
                case "readSession" -> completed(session);
                case "writeSession" -> {
                    var update = (de.richmarkdown.plugins.PluginSessionData) args[0];
                    assertEquals(session.revision(), update.revision());
                    session = new de.richmarkdown.plugins.PluginSessionData("library", update.revision() + 1, update.value());
                    yield completed(session);
                }
                case "readSettings" -> completed(settings);
                case "writeSettings" -> {
                    writes++;
                    if (failWrite) yield CompletableFuture.failedFuture(new IllegalStateException("Storage unavailable"));
                    var update = (PluginSettings.Update) args[0];
                    settings = new PluginSettings.Snapshot(settings.revision() + 1, update.values());
                    yield completed(settings);
                }
                case "showDialog" -> { dialogs++; yield completed(new DialogResult(confirmDialog, Map.of())); }
                case "automateWorkspace" -> {
                    var request = (WorkspaceAutomation.Request) args[0];
                    yield switch (request.operation()) {
                        case LIST -> {
                            lists++;
                            var tabs = new ArrayList<WorkspaceAutomation.OpenDocument>();
                            boolean first = DOCUMENT.equals(request.documentId());
                            if (!firstTabClosed) tabs.add(new WorkspaceAutomation.OpenDocument(
                                    new WorkspaceAutomation.Reference("doc", revision),
                                    "Document", 64000, false, true, first, marked ? 2 : -1, marked ? 7 : -1));
                            if (secondTab) tabs.add(new WorkspaceAutomation.OpenDocument(
                                    new WorkspaceAutomation.Reference("second", revision),
                                    "Second", 64000, false, true, !first, -1, -1));
                            yield completed(new WorkspaceAutomation.Result(tabs, null, null, ""));
                        }
                        case READ_RANGE -> completed(new WorkspaceAutomation.Result(List.of(),
                                new DocumentSlice("doc", revision, 64000, request.start(),
                                        "\\u0001".repeat((request.end() - request.start()) / 6)
                                                + "x".repeat((request.end() - request.start()) % 6), false), null, ""));
                        case VERIFY -> completed(new WorkspaceAutomation.Result(List.of(), null, null, ""));
                        case PREVIEW -> completed(new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(), List.of(),
                                ModelProtocol.JSON.toJsonTree(List.of(Map.of("id", "doc", "title", "Document",
                                        "start", 7, "before", "Old title", "after", "New title",
                                        "formatChanged", true, "attributesChanged", false)))));
                        case REVEAL -> {
                            revealed = request;
                            yield completed(new WorkspaceAutomation.Result(List.of(), null, null, ""));
                        }
                        default -> throw new UnsupportedOperationException(request.operation().name());
                    };
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
            var permissions = modal ? Set.of("settings", "ui.dialogs") : Set.of("settings");
            assistant.activate(host, new HostCapabilities(2, 12, storage ? permissions : Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                    .toCompletableFuture().join();
            assistant.execute(new PluginCommand("chat", DOCUMENT)).toCompletableFuture().join();
        }

        static <T> CompletableFuture<T> completed(T value) { return CompletableFuture.completedFuture(value); }

        void event(String id, Map<String, String> values) {
            assistant.onUiEvent(new UiEvent(DOCUMENT, "ai-editor", id, "action", values)).toCompletableFuture().join();
        }

        void event(String id) { event(id, Map.of()); }

        void send(String instruction) { event("send", Map.of("input", instruction)); }

        void answer(String action) {
            var body = ModelProtocol.JSON.toJson(Map.of("choices", List.of(Map.of("message", Map.of("content", action)))));
            reply(200, body);
        }

        void reply(int status, String body) {
            var request = requests.getLast().request();
            assistant.onHttpResult(new PluginExternalServices.AsyncHttpResult(DOCUMENT, request.requestId(),
                    new PluginExternalServices.HttpResult(status, Map.of(), Base64.getEncoder().encodeToString(
                            body.getBytes(StandardCharsets.UTF_8))), "")).toCompletableFuture().join();
        }

        String payload() {
            return new String(Base64.getDecoder().decode(requests.getLast().request().data()), StandardCharsets.UTF_8);
        }

        UiNode node(String id) { return find(view.root(), id); }

        private static UiNode find(UiNode node, String id) {
            if (node.id().equals(id)) return node;
            for (var child : node.children()) {
                var result = find(child, id);
                if (result != null) return result;
            }
            return null;
        }

        @Override public void close() { assistant.close(); }
    }

    @Test void markingRequiresSelectionAndCanBePreparedWithoutModel() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.model = "";
            var command = new PluginCommand("scope.mark", DOCUMENT);
            f.assistant.execute(command).toCompletableFuture().join();
            assertEquals("Aktuelles Dokument", f.node("scope").value());
            assertTrue(f.node("status").label().contains("markieren"));
            f.marked = true;
            f.assistant.execute(command).toCompletableFuture().join();
            assertEquals("Aktuelle Markierung", f.node("scope").value());
            assertTrue(f.node("input").options().contains("focus"));
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void scopeCommandsPreserveDraftAndNeverSubmit() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("input", Map.of("input", "Entwurf"));
            for (String id : List.of("scope.all", "scope.selected", "scope.document")) {
                f.assistant.execute(new PluginCommand(id, DOCUMENT)).toCompletableFuture().join();
                assertEquals(f.assistant.contributions().commands().stream().filter(c -> c.id().equals(id))
                        .findFirst().orElseThrow().title(), f.node("scope").value());
                assertEquals("Entwurf", f.node("input").value());
                assertTrue(f.node("input").options().contains("focus"));
            }
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void windowSessionSurvivesProcessReplacementWithoutSettings() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("input", Map.of("input", "First draft"));
            f.event("templates");
            assertNull(f.node("saveLocalTemplate"));
            f.event("saveTemplate", Map.of("templateName", "Reusable", "templateText", "Prompt"));
            f.event("chat");
            f.assistant.onShowView("other").toCompletableFuture().join();
            assertEquals("", f.node("input").value());
            f.assistant.onUiEvent(new UiEvent("other", "ai-editor", "input", "action", Map.of("input", "Second draft")))
                    .toCompletableFuture().join();
            f.assistant.close();
            try (var restored = new EditorAssistant()) {
                restored.activate(f.host, new HostCapabilities(2, 12, Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                        .toCompletableFuture().join();
                restored.onShowView("other").toCompletableFuture().join();
                assertEquals("Second draft", f.node("input").value());
                restored.onShowView(DOCUMENT).toCompletableFuture().join();
                assertEquals("First draft", f.node("input").value());
                for (var event : List.of("templates", "useTemplate")) {
                    restored.onUiEvent(new UiEvent(DOCUMENT, "ai-editor", event, "action", Map.of()))
                            .toCompletableFuture().join();
                }
                assertEquals("First draft\nPrompt", f.node("input").value());
                assertEquals(0, f.writes);
            }
        }
    }

    @Test void closedTabKeepsConversationButNoLongerBlocksDeletion() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.send("First request");
            f.answer("{\"action\":\"answer\",\"message\":\"First reply\"}");
            f.secondTab = true;
            f.assistant.onShowView("other").toCompletableFuture().join();
            for (String action : List.of("conversations", "removeChat")) {
                f.assistant.onUiEvent(new UiEvent("other", "ai-editor", action, "action", Map.of()))
                        .toCompletableFuture().join();
            }
            assertNull(f.node("confirmDeletion"));
            f.firstTabClosed = true;
            f.assistant.onUiEvent(new UiEvent("other", "ai-editor", "removeChat", "action", Map.of()))
                    .toCompletableFuture().join();
            assertNotNull(f.node("confirmDeletion"));
            f.assistant.onUiEvent(new UiEvent("other", "ai-editor", "confirmDeletion", "action", Map.of()))
                    .toCompletableFuture().join();
            assertNotNull(f.node("emptyChats"));
        }
    }

    @Test void sessionConversationsAndTemplatesCanBeReopenedAndDeletedWithoutSettings() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.send("First request");
            f.answer("{\"action\":\"answer\",\"message\":\"First reply\"}");
            f.event("conversations");
            assertNull(f.node("saveChat"));
            f.event("saveSessionChat", Map.of("conversationName", "Window chat"));
            f.event("chat");
            f.event("clear");
            f.event("conversations");
            assertTrue(f.node("chooseChat").value().startsWith("Window chat"));
            f.event("openChat");
            assertEquals("First request", f.node("message0").value());
            f.event("conversations");
            f.event("removeChat");
            f.event("cancelDeletion");
            assertNotNull(f.node("chooseChat"));
            f.event("removeChat");
            f.event("confirmDeletion");
            assertNotNull(f.node("emptyChats"));
            f.event("templates");
            f.event("saveTemplate", Map.of("templateText", "Original", "templateName", "Example"));
            f.event("saveTemplate", Map.of("templateText", "New", "templateName", "Example"));
            f.event("cancelDeletion");
            f.event("useTemplate");
            assertEquals("Original", f.node("input").value());
            f.event("templates");
            f.event("removeTemplate");
            f.event("confirmDeletion");
            assertNotNull(f.node("emptyTemplates"));
            assertEquals(0, f.writes);
        }
    }

    @Test void templatesAppearAsQuickActionsAndKeepTheDraft() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateName", "Mein Auftrag", "templateText", "Zusatz"));
            f.event("chat");
            assertEquals(UiNode.Kind.VERTICAL_SPLIT, f.view.root().kind());
            assertEquals(25, f.view.root().min());
            var action = f.node("quickTemplates").children().getFirst();
            assertEquals(UiNode.Kind.BUTTON, action.kind());
            assertEquals("Mein Auftrag", action.label());
            f.event(action.id(), Map.of("input", "Entwurf"));
            assertEquals("Entwurf\nZusatz", f.node("input").value());
            assertEquals(0, f.requests.size());
            f.event("templates");
            f.event("removeTemplate");
            f.event("confirmDeletion");
            f.event("chat");
            assertNull(f.node("quickTemplates"));
        }
    }

    @Test void quickActionsHaveTaskSpecificEditablePromptsAndPreserveDrafts() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            assertEquals(UiNode.Kind.DETAILS, f.node("quickDetails").kind());
            var quickActions = f.node("quickActions");
            assertEquals(UiNode.Kind.FLOW, quickActions.kind());
            assertEquals(7, quickActions.children().size());
            assertTrue(quickActions.children().stream().allMatch(card -> card.kind() == UiNode.Kind.ICON_BUTTON && card.options().size() == 1));
            assertTrue(quickActions.children().contains(f.node("translateSelected")));
            assertTrue(f.node("quickContent").children().contains(f.node("translationTarget")));
            assertEquals(UiNode.Kind.GRID, f.node("translationTarget").kind());
            assertEquals(List.of(f.node("translationLabel"), f.node("translationLanguage")),
                    f.node("translationTarget").children());
            assertNull(Fixture.find(f.node("header"), "translationLanguage"));
            Map<String, String> requirements = Map.of("improve", "Zielgruppe", "proofread", "Zeichensetzung",
                    "summarize", "Ändere keine Dokumente", "structure", "Fundstellen", "shorten", "Einschränkungen",
                    "expand", "Informationslücken");
            for (var entry : requirements.entrySet()) {
                var card = f.node(entry.getKey());
                assertEquals(UiNode.Kind.ICON_BUTTON, card.kind());
                assertFalse(card.label().isBlank());
                f.event(entry.getKey(), Map.of("input", "Mein Auftrag", "scope", "Aktuelles Dokument"));
                String prompt = f.node("input").value();
                assertTrue(prompt.startsWith("Mein Auftrag\n\n"));
                assertTrue(prompt.contains(entry.getValue()), prompt);
                assertTrue(prompt.length() > 200);
            }
            f.event("translateSelected", Map.of("input", "", "translationLanguage", "Französisch"));
            assertTrue(f.node("input").value().contains("Französisch"));
            assertTrue(f.node("input").value().contains("Platzhalter"));
            assertEquals("Französisch", f.node("translationLanguage").value());
            String fullDraft = "x".repeat(8000);
            f.event("improve", Map.of("input", fullDraft));
            assertEquals(fullDraft, f.node("input").value());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void sendUsesOneDocumentListAndOnePublicationAndDropsContextOnRevisionOrProfileChange() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            int lists = f.lists, publications = f.publications;
            f.send("First question");
            assertEquals(1, f.lists - lists);
            assertEquals(1, f.publications - publications);
            f.answer("{\"action\":\"answer\",\"message\":\"First answer\"}");
            f.send("Follow-up");
            assertTrue(f.payload().contains("First answer"));
            f.answer("{\"action\":\"answer\",\"message\":\"Second answer\"}");
            f.revision++;
            f.send("New revision");
            assertFalse(f.payload().contains("Second answer"));
            f.answer("{\"action\":\"answer\",\"message\":\"Third answer\"}");
            f.generation = "profile-two";
            f.send("New profile");
            assertFalse(f.payload().contains("Third answer"));
            assertEquals("profile-two", f.requests.getLast().generation());
        }
    }

    @Test void templateOverwriteRequiresConsentAndFailedDeletionKeepsTheOriginalData() {
        var library = AssistantLibrary.empty();
        library.templates().put("Example", "Original");
        try (var f = new Fixture(library, true)) {
            f.event("templates");
            f.event("saveLocalTemplate", Map.of("templateText", "Replacement", "templateName", "Example"));
            assertEquals(1, f.dialogs);
            assertEquals(0, f.writes);
            f.confirmDialog = true;
            f.event("saveLocalTemplate", Map.of("templateText", "Replacement", "templateName", "Example"));
            assertEquals("Replacement", AssistantLibrary.decode(f.settings).templates().get("Example"));
            f.failWrite = true;
            f.event("removeTemplate", Map.of("chooseTemplate", "Example"));
            assertEquals("Replacement", AssistantLibrary.decode(f.settings).templates().get("Example"));
            assertNotNull(f.node("chooseTemplate"));
            assertTrue(f.node("chooseTemplate").options().contains("Example"));
        }
    }

    @Test void largerLibrariesCanBePagedAndInlineConfirmationCanBeCancelled() {
        var library = AssistantLibrary.empty();
        for (int i = 0; i < 300; i++) library.templates().put("Template " + i, "Prompt");
        try (var f = new Fixture(library, false)) {
            f.event("templates");
            assertEquals(40, f.node("chooseTemplate").options().size());
            f.event("templateNext");
            assertEquals("Template 40", f.node("chooseTemplate").options().getFirst());
            f.event("removeTemplate", Map.of("chooseTemplate", "Template 40"));
            assertNotNull(f.node("confirmDeletion"));
            f.event("cancelDeletion");
            assertEquals(0, f.writes);
            f.event("templateFilter", Map.of("templateFilter", "Template 299"));
            assertEquals(List.of("Template 299"), f.node("chooseTemplate").options());
        }
    }

    @Test void staleTemplateConfirmationCannotOverwriteConcurrentChangesAndChatsRemainDistinct() {
        var library = AssistantLibrary.empty();
        library.templates().put("Shared", "Original");
        var first = new AssistantLibrary.Conversation("Same name", List.of(new AssistantLibrary.Message("Du", "First")));
        var second = new AssistantLibrary.Conversation("Same name", List.of(new AssistantLibrary.Message("Du", "Second")));
        library.conversations().put("12345678-first", first);
        library.conversations().put("12345678-second", second);
        try (var f = new Fixture(library, false)) {
            f.event("conversations");
            assertEquals(2, Set.copyOf(f.node("chooseChat").options()).size());
            f.event("templates");
            f.event("saveLocalTemplate", Map.of("templateText", "Replacement", "templateName", "Shared"));
            assertNotNull(f.node("confirmDeletion"));
            library.templates().put("Shared", "Concurrent change");
            f.settings = new PluginSettings.Snapshot(f.settings.revision() + 1, AssistantLibrary.encode(library));
            f.event("confirmDeletion");
            assertEquals(0, f.writes);
            assertEquals("Concurrent change", AssistantLibrary.decode(f.settings).templates().get("Shared"));
        }
    }

    @Test void changedProfileInvalidatesDirectApprovalAndCancelledRequestCannotReplaceDraft() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("send", Map.of("input", "Edit", "direct", "true"));
            assertNotNull(f.node("confirm"));
            f.generation = "profile-two";
            f.event("confirm");
            assertTrue(f.requests.isEmpty());
            assertEquals("Edit", f.node("input").value());
            f.send("New draft");
            f.event("cancel");
            assertEquals("Auftrag abgebrochen.", f.node("messages").children().getLast().value());
            f.answer("{\"action\":\"answer\",\"message\":\"Late reply\"}");
            assertEquals("New draft", f.node("input").value());
            assertFalse(ModelProtocol.JSON.toJson(f.view).contains("Late reply"));
        }
    }

    @Test void previewNavigationUsesTheCapturedRevisionAndDiscardDoesNotBecomeChatContext() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Convert heading");
            f.answer("{\"action\":\"apply\",\"changes\":[{\"doc\":\"D1\",\"heading\":{\"from\":2,\"to\":1}}],\"message\":\"Proposed edit\"}");
            assertNotNull(f.node("previewSource0"));
            f.event("previewSource0");
            assertEquals(new WorkspaceAutomation.Reference("doc", 1), f.revealed.target());
            assertEquals(7, f.revealed.start());
            assertNotNull(f.node("approve"));
            f.event("discard");
            assertEquals(List.of("Convert heading", "Proposed edit", "Änderungsvorschlag verfügbar.", "Vorschlag verworfen."),
                    f.node("messages").children().stream().map(UiNode::value).toList());
            f.send("Next question");
            assertFalse(f.payload().contains("Proposed edit"));
        }
    }

    @Test void responseFromPreviousProfileIsDiscardedEvenIfModelNameIsUnchanged() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Sensitive instruction");
            f.generation = "profile-two";
            f.answer("{\"action\":\"answer\",\"message\":\"Old profile response\"}");
            assertFalse(ModelProtocol.JSON.toJson(f.view).contains("Old profile response"));
            assertEquals("Sensitive instruction", f.node("input").value());
            assertNotNull(f.node("retry"));
        }
    }

    @Test void connectionTestRequiresExpectedAnswerAndCachesStructuredOutputFallback() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("test");
            f.reply(400, "response_format unsupported");
            assertFalse(f.payload().contains("response_format"));
            f.answer("{\"action\":\"answer\",\"message\":\"Wrong\"}");
            assertTrue(f.node("status").label().contains("fehlgeschlagen"));
            f.event("test");
            assertFalse(f.payload().contains("response_format"));
            f.answer("{\"action\":\"answer\",\"message\":\"OK\"}");
            assertEquals("Verbindung erfolgreich.", f.node("status").label());
            f.assistant.execute(new PluginCommand("chat", "another")).toCompletableFuture().join();
            f.assistant.onUiEvent(new UiEvent("another", "ai-editor", "send", "action", Map.of("input", "Test")))
                    .toCompletableFuture().join();
            assertFalse(f.payload().contains("response_format"));
        }
    }

    @Test void eightLargeRangesKeepTheNextModelRequestWithinTheByteBudget() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Read large document");
            var ranges = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < 8; i++) ranges.add(Map.of("doc", "D1", "start", i * 8000, "end", (i + 1) * 8000));
            f.answer(ModelProtocol.JSON.toJson(Map.of("action", "read", "ranges", ranges)));
            assertEquals(2, f.requests.size());
            assertTrue(f.payload().getBytes(StandardCharsets.UTF_8).length <= ModelProtocol.MAX_REQUEST_BYTES);
            assertTrue(f.payload().contains("checkpoint") || f.payload().contains("Checkpoint"));
        }
    }

    @Test void byteBudgetMatchesActualWireEncoding() {
        var random = new java.util.Random(71235);
        for (boolean structured : List.of(true, false)) {
            var messages = new ArrayList<ModelProtocol.Message>();
            for (int i = 0; i < 60; i++) {
                String model = "m<&>🌍";
                byte[] bytes = Base64.getDecoder().decode(ModelProtocol.request(model, messages, structured));
                assertEquals(bytes.length, ModelProtocol.requestBytes(model, messages, structured));
                var json = com.google.gson.JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                var reference = new com.google.gson.JsonObject();
                reference.addProperty("model", model);
                reference.addProperty("stream", false);
                reference.addProperty("max_tokens", 4096);
                reference.add("messages", ModelProtocol.JSON.toJsonTree(messages));
                if (structured) reference.add("response_format", json.get("response_format"));
                org.junit.jupiter.api.Assertions.assertArrayEquals(
                        ModelProtocol.JSON.toJson(reference).getBytes(StandardCharsets.UTF_8), bytes);
                assertEquals(structured, json.has("response_format"));
                assertEquals(4096, json.get("max_tokens").getAsInt());
                assertEquals(messages.size(), json.getAsJsonArray("messages").size());
                var text = new StringBuilder("<>&='\\\"\b\n\r\f\t\u2028\u2029🌍\udfff");
                if (i == 0) for (int k = 0; k < 128; k++) text.append((char) k);
                for (int k = 0; k < 64; k++) text.append((char) random.nextInt(65536));
                messages.add(new ModelProtocol.Message("user", text.toString()));
            }
        }
        var huge = List.of(new ModelProtocol.Message("user", "字".repeat(30000)));
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.request("test", huge));
    }

    @Test void exactWireLimitIsInclusive() {
        int base = ModelProtocol.requestBytes("test", List.of(new ModelProtocol.Message("user", "")), true);
        String content = "x".repeat(ModelProtocol.MAX_REQUEST_BYTES - base);
        String encoded = ModelProtocol.request("test", List.of(new ModelProtocol.Message("user", content)));
        assertEquals(ModelProtocol.MAX_REQUEST_BYTES, Base64.getDecoder().decode(encoded).length);
        assertThrows(IllegalArgumentException.class, () -> ModelProtocol.request("test",
                List.of(new ModelProtocol.Message("user", content + "x"))));
    }
}
