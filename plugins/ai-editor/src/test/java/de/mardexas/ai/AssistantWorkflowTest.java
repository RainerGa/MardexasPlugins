package de.mardexas.ai;

import de.richmarkdown.plugins.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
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
        final List<PluginExternalServices.HttpCancellation> cancellations = new ArrayList<>();
        final List<WorkspaceAutomation.Request> transactions = new ArrayList<>();
        PluginSettings.Snapshot settings;
        UiView view;
        int lists;
        boolean secondTab;
        boolean marked;
        String model = "mock";
        boolean firstTabClosed;
        int extraTabs;
        boolean denyWrites;
        int publications;
        int writes;
        WorkspaceAutomation.Request revealed;
        long revision = 1;
        String generation = "profile-one";
        boolean failWrite;
        boolean failSessionWrite;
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
                case "cancelHttp" -> {
                    cancellations.add((PluginExternalServices.HttpCancellation) args[0]);
                    yield completed(null);
                }
                case "readSession" -> completed(session);
                case "writeSession" -> {
                    if (failSessionWrite) {
                        yield CompletableFuture.failedFuture(new IllegalStateException("Session unavailable"));
                    }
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
                            for (int i = 0; i < extraTabs; i++) {
                                tabs.add(new WorkspaceAutomation.OpenDocument(
                                        new WorkspaceAutomation.Reference("extra" + i, revision),
                                        "Extra " + i, 64000, true, true, false, -1, -1));
                            }
                            yield completed(new WorkspaceAutomation.Result(tabs, null, null, ""));
                        }
                        case READ_RANGE -> completed(new WorkspaceAutomation.Result(List.of(),
                                new DocumentSlice("doc", revision, 64000, request.start(),
                                        "\\u0001".repeat((request.end() - request.start()) / 6)
                                                + "x".repeat((request.end() - request.start()) % 6), false), null, ""));
                        case VERIFY -> completed(new WorkspaceAutomation.Result(List.of(), null, null, ""));
                        case PREVIEW -> completed(preview(request));
                        case APPLY, UNDO -> {
                            transactions.add(request);
                            if (denyWrites) yield CompletableFuture.failedFuture(new SecurityException("Write denied"));
                            yield completed(new WorkspaceAutomation.Result(List.of(), null, null,
                                    request.operation() == WorkspaceAutomation.Operation.APPLY ? "transaction" : ""));
                        }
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

        private static WorkspaceAutomation.Result preview(WorkspaceAutomation.Request request) {
            var edits = request.changes().getFirst().text();
            var rows = new ArrayList<Map<String, Object>>();
            if (edits.isEmpty()) {
                rows.add(Map.of("id", "doc", "title", "Document", "start", 7, "before", "Old title",
                        "after", "New title", "formatChanged", true, "attributesChanged", false));
            }
            for (int index = 0; index < edits.size(); index++) {
                var edit = edits.get(index);
                rows.add(Map.of("id", "doc", "title", "Document", "index", index, "start", edit.start(),
                        "before", "Original", "after", edit.text(), "formatChanged", false, "attributesChanged", false));
            }
            return new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(), List.of(),
                    ModelProtocol.JSON.toJsonTree(rows));
        }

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

        void networkError(String error) {
            var request = requests.getLast().request();
            assistant.onHttpResult(new PluginExternalServices.AsyncHttpResult(DOCUMENT, request.requestId(),
                    null, error)).toCompletableFuture().join();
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

    @Test void quickCommandsOnlyPrepareDraftsAndIgnoreEventsFromAnotherView() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.assistant.execute(new PluginCommand("improve", DOCUMENT)).toCompletableFuture().join();
            String draft = f.node("input").value();
            assertTrue(draft.contains("Überarbeite"));
            int publications = f.publications;
            f.assistant.onUiEvent(new UiEvent(DOCUMENT, "other", "send", "action", Map.of("input", "ignored")))
                    .toCompletableFuture().join();
            assertEquals(publications, f.publications);
            assertEquals(draft, f.node("input").value());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void unavailableLibraryKeepsTheDraftAndRecoversOnReopening() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("chat", Map.of("input", "Draft"));
            f.settings = new PluginSettings.Snapshot(2, Map.of("data0", "!!!"));
            f.assistant.onShowView(DOCUMENT).toCompletableFuture().join();
            f.event("conversations");
            assertNotNull(f.node("storageError"));
            f.settings = new PluginSettings.Snapshot(3, AssistantLibrary.encode(AssistantLibrary.empty()));
            f.assistant.onShowView(DOCUMENT).toCompletableFuture().join();
            assertNull(f.node("storageError"));
            f.event("chat");
            assertEquals("Draft", f.node("input").value());
            assertEquals(0, f.writes);
        }
    }

    @Test void unavailableSessionStorageKeepsDraftAndAllowsRetry() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            long revision = f.session.revision();
            f.failSessionWrite = true;
            f.event("chat", Map.of("input", "Draft"));
            assertEquals("Draft", f.node("input").value());
            assertTrue(f.node("status").label().contains("Sitzungsspeicher nicht verfügbar"));
            assertEquals(revision, f.session.revision());
            f.failSessionWrite = false;
            f.event("chat");
            assertEquals(revision + 1, f.session.revision());
            assertTrue(f.session.value().contains("Draft"));
        }
    }

    @Test void interruptedRequestRequiresExplicitRestartAfterProcessReplacement() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.send("Review");
            f.assistant.execute(new PluginCommand("scope.all", DOCUMENT)).toCompletableFuture().join();
            assertTrue(f.node("status").label().contains("laufenden Vorgang"));
            f.assistant.close();
            try (var restored = new EditorAssistant()) {
                restored.activate(f.host, new HostCapabilities(2, 12, Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                        .toCompletableFuture().join();
                restored.onShowView(DOCUMENT).toCompletableFuture().join();
                assertTrue(f.node("status").label().contains("erneuert"));
                assertEquals(1, f.requests.size());
            }
        }
    }

    @Test void oversizedInstructionsAndTemplateExpansionsPreserveTheDraft() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateName", "Extra", "templateText", "More"));
            f.event("chat");
            var draft = "x".repeat(8000);
            var action = f.node("quickTemplates").children().getFirst();
            f.event(action.id(), Map.of("input", draft));
            assertTrue(f.node("status").label().contains("zu lang"));
            assertEquals(draft, f.node("input").value());
            f.send(draft + "x");
            assertTrue(f.node("status").label().contains("8000"));
            assertTrue(f.requests.isEmpty());
            f.send(draft);
            assertEquals(1, f.requests.size());
        }
    }

    @Test void configurationAndSelectionChangesAreCheckedBeforeDispatch() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.model = "";
            f.event("configure");
            f.send("Draft");
            assertTrue(f.requests.isEmpty());
            f.model = "model";
            f.event("configure");
            assertEquals("Bereit.", f.node("status").label());
            f.marked = true;
            f.assistant.execute(new PluginCommand("scope.mark", DOCUMENT)).toCompletableFuture().join();
            f.marked = false;
            f.send("Draft");
            assertTrue(f.node("status").label().contains("markieren"));
            assertEquals("Draft", f.node("input").value());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void configurationChangingBetweenDraftAndDispatchPreventsSending() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.model = "";
            f.send("Draft");
            assertEquals("Draft", f.node("input").value());
            assertTrue(f.node("status").label().contains("Modell verbinden"));
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void deletionProtectsConversationChangedByAnotherWindow() {
        var library = AssistantLibrary.empty();
        var original = new AssistantLibrary.Conversation("Saved", List.of(new AssistantLibrary.Message("Du", "Old")));
        library.conversations().put("12345678", original);
        try (var f = new Fixture(library, false)) {
            f.event("conversations");
            f.event("removeChat");
            assertNotNull(f.node("confirmDeletion"));
            var changed = new AssistantLibrary.Conversation("Saved", List.of(new AssistantLibrary.Message("Du", "New")));
            library.conversations().put("12345678", changed);
            f.settings = new PluginSettings.Snapshot(f.settings.revision() + 1, AssistantLibrary.encode(library));
            f.event("confirmDeletion");
            assertEquals(0, f.writes);
            assertEquals(changed, AssistantLibrary.decode(f.settings).conversations().get("12345678"));
        }
    }

    @Test void templateValidationAndSelectionPreserveLocallySavedEntries() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateText", " "));
            assertTrue(f.node("status").label().contains("Auftrag"));
            f.event("saveTemplate", Map.of("templateText", "x".repeat(8001)));
            assertTrue(f.node("status").label().contains("8000"));
            f.event("saveLocalTemplate", Map.of("templateName", "Saved", "templateText", "Local"));
            assertEquals(1, f.writes);
            f.event("saveTemplate", Map.of("templateName", "Saved", "templateText", "Temporary"));
            assertTrue(f.node("status").label().contains("lokal gespeichert"));
            f.event("chooseTemplate", Map.of("chooseTemplate", "Saved"));
            f.event("editTemplate");
            assertEquals("Local", f.node("templateText").value());
            assertEquals(1, f.writes);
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

    @Test void promotingASessionTemplateNeedsConfirmationAndPersistsOnlyTheNewText() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateText", "Original", "templateName", "Example"));
            f.event("saveLocalTemplate", Map.of("templateText", "Replacement", "templateName", "Example"));
            assertNotNull(f.node("confirmDeletion"));
            assertEquals(0, f.writes);
            f.event("confirmDeletion");
            assertEquals(1, f.writes);
            assertEquals(Map.of("Example", "Replacement"), AssistantLibrary.decode(f.settings).templates());
            f.event("useTemplate");
            assertEquals("Replacement", f.node("input").value());
        }
    }

    @Test void closingTheOnlyMarkedDocumentDuringDraftPreventsSubmission() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.marked = true;
            f.assistant.execute(new PluginCommand("scope.mark", DOCUMENT)).toCompletableFuture().join();
            f.firstTabClosed = true;
            f.send("Draft");
            assertTrue(f.requests.isEmpty());
            assertEquals("Draft", f.node("input").value());
            assertTrue(f.node("status").label().contains("markieren"));
        }
    }

    @Test void sessionTemplateOverwriteNeedsConfirmationAndKeepsLocalStorageEmpty() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateText", "Original", "templateName", "Example"));
            f.event("saveTemplate", Map.of("templateText", "Updated", "templateName", "Example"));
            assertNotNull(f.node("confirmDeletion"));
            f.event("confirmDeletion");
            f.event("useTemplate");
            assertEquals("Updated", f.node("input").value());
            assertEquals(0, f.writes);
        }
    }

    @Test void emptyLibraryActionsDoNotCreateEntriesOrStartRequests() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("conversations");
            f.event("openChat");
            f.event("removeChat");
            assertNotNull(f.node("emptyChats"));
            f.event("templates");
            f.event("removeTemplate");
            assertNotNull(f.node("emptyTemplates"));
            assertNull(f.node("confirmDeletion"));
            assertTrue(f.requests.isEmpty());
            assertEquals(0, f.writes);
        }
    }

    @Test void locallySavedConversationCanBeReopenedAndDeletedWithConfirmation() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("conversations");
            f.event("saveChat");
            assertEquals(0, f.writes);
            f.event("chat");
            f.send("First request");
            f.answer("""
                    {"action":"answer","message":"First reply"}
                    """);
            f.event("conversations");
            f.event("saveChat", Map.of("conversationName", "Saved"));
            var saved = AssistantLibrary.decode(f.settings).conversations().values().iterator().next();
            assertEquals("Saved", saved.title());
            assertEquals(List.of("First request", "First reply"),
                    saved.messages().stream().map(AssistantLibrary.Message::text).toList());
            f.event("chat");
            f.event("clear");
            f.event("conversations");
            assertTrue(f.node("chooseChat").value().endsWith("Lokal"));
            f.event("openChat");
            assertEquals("First reply", f.node("message1").value());
            f.event("conversations");
            f.event("removeChat");
            assertNotNull(f.node("confirmDeletion"));
            assertEquals(1, f.writes);
            f.event("confirmDeletion");
            assertEquals(2, f.writes);
            assertTrue(AssistantLibrary.decode(f.settings).conversations().isEmpty());
            assertNotNull(f.node("emptyChats"));
        }
    }

    @Test void libraryPagesAndFiltersKeepConversationAndTemplateSelectionsIndependent() {
        var library = AssistantLibrary.empty();
        for (int i = 0; i < 41; i++) {
            library.conversations().put("chat" + i, new AssistantLibrary.Conversation("Conversation " + i, List.of()));
            library.templates().put("Template " + i, "Prompt " + i);
        }
        try (var f = new Fixture(library, false)) {
            f.event("quickNext");
            assertEquals("Template 40", f.node("quickTemplates").children().getFirst().label());
            f.event("quickPrevious");
            assertEquals("Template 0", f.node("quickTemplates").children().getFirst().label());
            f.event("conversations");
            f.event("chatNext");
            assertTrue(f.node("chooseChat").value().startsWith("Conversation 40"));
            f.event("chatPrevious");
            assertEquals(40, f.node("chooseChat").options().size());
            f.event("libraryFilter", Map.of("libraryFilter", "CONVERSATION 40"));
            assertEquals(1, f.node("chooseChat").options().size());
            f.event("templates");
            f.event("templateNext");
            f.event("editTemplate");
            assertEquals("Prompt 40", f.node("templateText").value());
            f.event("templatePrevious");
            assertEquals(40, f.node("chooseTemplate").options().size());
            assertEquals(0, f.writes);
        }
    }

    @Test void selectedDocumentPagesRestrictAccessAndExcludeClosedTabs() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.extraTabs = 16;
            f.event("refresh");
            f.event("scope", Map.of("scope", "Ausgewählte Dokumente"));
            assertEquals("1 / 2", f.node("pageNumber").label());
            f.event("doc0", Map.of("doc0", "Bearbeiten"));
            f.event("nextPage");
            assertEquals("2 / 2", f.node("pageNumber").label());
            assertEquals(List.of("Ausgeschlossen", "Nur lesen"), f.node("doc16").options());
            f.event("doc16", Map.of("doc16", "Nur lesen"));
            f.event("previousPage");
            assertEquals("Bearbeiten", f.node("doc0").value());
            f.event("doc0", Map.of("doc0", "Ausgeschlossen"));
            f.send("Read selected tab");
            assertTrue(f.payload().contains("Extra 15"));
            assertFalse(f.payload().contains("Extra 14"));
            assertFalse(f.payload().contains("Document\\\""));
            f.event("cancel");
            f.extraTabs = 0;
            f.event("refresh");
            f.send("Read closed tab");
            assertEquals(1, f.requests.size());
            assertTrue(f.node("status").label().contains("gültigen Arbeitsbereich"));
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
            assertEquals(List.of(new PluginExternalServices.HttpCancellation(DOCUMENT,
                    f.requests.getLast().request().requestId())), f.cancellations);
            assertEquals("Auftrag abgebrochen.", f.node("messages").children().getLast().value());
            f.answer("{\"action\":\"answer\",\"message\":\"Late reply\"}");
            assertEquals("New draft", f.node("input").value());
            assertFalse(ModelProtocol.JSON.toJson(f.view).contains("Late reply"));
        }
    }

    @Test void selectedEditsAreAppliedOnceAndUndoUsesOnlyTheReturnedTransaction() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Revise two ranges");
            f.answer("""
                    {"action":"read","ranges":[{"doc":"D1","start":0,"end":6}]}
                    """);
            f.answer("""
                    {"action":"apply","changes":[{"doc":"D1","edits":[{"start":0,"end":2,"text":"First"},
                    {"start":3,"end":6,"text":"Second"}]}],"message":"Proposed"}
                    """);
            assertEquals("First", f.node("after0").value());
            assertEquals("Second", f.node("after1").value());
            assertTrue(f.transactions.isEmpty());
            f.event("approve", Map.of("accept0", "false", "accept1", "true"));
            assertEquals(WorkspaceAutomation.Operation.APPLY, f.transactions.getFirst().operation());
            assertEquals(List.of(new TextEdit(3, 6, "Second")),
                    f.transactions.getFirst().changes().getFirst().text());
            assertEquals(List.of(new WorkspaceAutomation.Reference("doc", 1)), f.transactions.getFirst().sources());
            assertNotNull(f.node("undo"));
            f.event("approve", Map.of("accept0", "true"));
            assertEquals(1, f.transactions.size());
            f.event("undo");
            assertEquals(WorkspaceAutomation.Operation.UNDO, f.transactions.getLast().operation());
            assertEquals("transaction", f.transactions.getLast().transactionId());
            assertNull(f.node("undo"));
            assertEquals("Gemeinsame Änderung rückgängig gemacht.", f.node("status").label());
            f.event("undo");
            assertEquals(2, f.transactions.size());
        }
    }

    @Test void deselectedOrStaleProposalsNeverReachTheHost() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            String proposal = """
                    {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"Proposed"}
                    """;
            f.send("Convert heading");
            f.answer(proposal);
            f.event("approve", Map.of("accept0", "false"));
            assertTrue(f.transactions.isEmpty());
            assertNull(f.node("undo"));
            assertEquals("Vorschlag verworfen.", f.node("messages").children().getLast().value());
            f.send("Convert heading again");
            f.answer(proposal);
            f.generation = "changed";
            f.event("approve", Map.of("accept0", "true"));
            assertTrue(f.transactions.isEmpty());
            assertNull(f.node("undo"));
            assertNotNull(f.node("retry"));
            assertEquals("Convert heading again", f.node("input").value());
        }
    }

    @Test void deniedApprovalOffersRetryWithoutOverwritingANewerDraft() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Convert heading");
            f.answer("""
                    {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"Proposed"}
                    """);
            f.denyWrites = true;
            f.event("approve", Map.of("accept0", "true"));
            assertTrue(f.node("messages").children().getLast().value().contains("Host hat die Operation abgelehnt"));
            assertNull(f.node("undo"));
            assertNotNull(f.node("retry"));
            f.event("retry", Map.of("input", "New draft"));
            assertEquals(1, f.requests.size());
            assertEquals("New draft", f.node("input").value());
            f.event("retry", Map.of("input", ""));
            assertEquals(2, f.requests.size());
            assertTrue(f.payload().contains("Convert heading"));
            assertFalse(f.payload().contains("New draft"));
        }
    }

    @Test void networkErrorsGiveUsefulMessagesAndPreserveTheInstructionForRetry() {
        var errors = Map.of("HTTP timeout", "Zeitlimit", "HTTP connection failed", "nicht erreichbar",
                "HTTP TLS verification failed", "TLS-Verbindung", "HTTP request cancelled", "abgebrochen",
                "HTTP endpoint revoked", "Netzwerkfreigabe", "unknown", "Modellanfrage fehlgeschlagen");
        for (var entry : errors.entrySet()) {
            try (var f = new Fixture(AssistantLibrary.empty(), false)) {
                f.send("Original instruction");
                f.networkError(entry.getKey());
                assertTrue(f.node("messages").children().getLast().value().contains(entry.getValue()));
                assertEquals("Original instruction", f.node("input").value());
                assertNotNull(f.node("retry"));
                assertTrue(f.transactions.isEmpty());
                f.event("retry");
                assertEquals(2, f.requests.size());
                assertTrue(f.payload().contains("Original instruction"));
            }
        }
    }

    @Test void cancellingConnectionTestIgnoresLateResponseAndLeavesTheDraftUntouched() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("chat", Map.of("input", "Draft"));
            f.event("test");
            f.event("cancel");
            assertEquals(List.of(new PluginExternalServices.HttpCancellation(DOCUMENT,
                    f.requests.getFirst().request().requestId())), f.cancellations);
            f.answer("""
                    {"action":"answer","message":"OK"}
                    """);
            assertEquals("Verbindungstest abgebrochen.", f.node("status").label());
            assertEquals("Draft", f.node("input").value());
            assertEquals(1, f.requests.size());
        }
    }

    @Test void malformedModelRepliesStopAfterTwoCorrectionsWithoutApplyingAnything() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Review");
            f.answer("invalid");
            assertTrue(f.payload().contains("invalid JSON"));
            f.answer("[]");
            assertEquals(3, f.requests.size());
            f.answer("invalid");
            assertEquals(3, f.requests.size());
            assertTrue(f.transactions.isEmpty());
            assertEquals("Review", f.node("input").value());
            assertNotNull(f.node("retry"));
        }
    }

    @Test void nativeReferencesNavigateOnlyToReadPositionsInTheCapturedRevision() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Find source");
            f.answer("""
                    {"action":"read","ranges":[{"doc":"D1","start":1,"end":5}]}
                    """);
            f.answer("""
                    {"action":"answer","message":"Finding","references":[{"doc":"D1","start":3}]}
                    """);
            assertNotNull(f.node("source0"));
            f.event("source99");
            assertNull(f.revealed);
            f.revision++;
            f.event("source0");
            assertEquals(new WorkspaceAutomation.Reference("doc", 1), f.revealed.target());
            assertEquals(3, f.revealed.start());
        }
    }

    @Test void directExecutionNeedsFreshConfirmationAndCannotBeTriggeredAfterDismissal() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.event("send", Map.of("input", "Edit", "direct", "true"));
            f.event("dismiss");
            f.event("confirm");
            assertTrue(f.requests.isEmpty());
            assertEquals("false", f.node("direct").value());
            f.event("send", Map.of("direct", "true"));
            f.revision++;
            f.event("confirm");
            assertTrue(f.requests.isEmpty());
            assertEquals("Edit", f.node("input").value());
            f.event("send", Map.of("direct", "true"));
            f.event("confirm");
            assertEquals(1, f.requests.size());
            f.answer("""
                    {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}}],"message":"Done"}
                    """);
            assertEquals(WorkspaceAutomation.Operation.APPLY, f.transactions.getFirst().operation());
            assertEquals(new WorkspaceAutomation.Reference("doc", 2), f.transactions.getFirst().changes().getFirst().target());
            assertNotNull(f.node("undo"));
            assertNull(f.node("approve"));
        }
    }

    @Test void previewNavigationUsesTheCapturedRevisionAndDiscardDoesNotBecomeChatContext() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Convert heading");
            f.answer("{\"action\":\"apply\",\"changes\":[{\"doc\":\"D1\",\"heading\":{\"from\":2,\"to\":1}}],\"message\":\"Proposed edit\"}");
            assertNotNull(f.node("previewSource0"));
            f.event("previewSource99");
            assertNull(f.revealed);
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

    @Test void structuredOutputFallbackResubmitsOnceAndShowsMeasuredUsage() {
        try (var f = new Fixture(AssistantLibrary.empty(), false)) {
            f.send("Summarize");
            assertTrue(f.payload().contains("response_format"));
            f.reply(422, "json_schema unsupported");
            assertEquals(2, f.requests.size());
            assertFalse(f.payload().contains("response_format"));
            f.reply(200, ModelProtocol.JSON.toJson(Map.of("choices", List.of(Map.of("message", Map.of(
                    "content", "{\"action\":\"answer\",\"message\":\"Done\"}"))),
                    "usage", Map.of("prompt_tokens", 22, "completion_tokens", 3))));
            assertEquals("Done", f.node("messages").children().getLast().value());
            f.send("Follow-up");
            assertFalse(f.payload().contains("response_format"));
            f.reply(200, ModelProtocol.JSON.toJson(Map.of("choices", List.of(Map.of("message", Map.of(
                    "content", "{\"action\":\"answer\",\"message\":\"Done again\"}"))),
                    "usage", Map.of("prompt_tokens", 22, "completion_tokens", 3))));
            assertTrue(f.node("status").label().contains("22 Eingabe- / 3 Ausgabetokens"));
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

    @Test void legacyHostWithNoSessionSupportCanStillUseChatAndIgnoresUnrelatedReplies() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false);
             var legacy = new EditorAssistant()) {
            legacy.activate(f.host, new HostCapabilities(2, 10, Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                    .toCompletableFuture().join();
            long revision = f.session.revision();
            legacy.onShowView(DOCUMENT).toCompletableFuture().join();
            assertEquals(revision, f.session.revision());
            int publications = f.publications;
            legacy.onHttpResult(new PluginExternalServices.AsyncHttpResult("other", "old", null, "Cancelled"))
                    .toCompletableFuture().join();
            assertEquals(publications, f.publications);
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void restoredDraftWithoutOptionalScopeAndChoicesUsesTheCurrentSelection() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false);
             var restored = new EditorAssistant()) {
            f.marked = true;
            var draft = Map.of("chatId", "old", "input", "Draft", "view", "chat", "name", "",
                    "templateName", "", "templateText", "", "language", "Deutsch");
            var state = Map.of("conversations", Map.of(), "templates", Map.of(), "drafts", Map.of(DOCUMENT, draft));
            f.session = new de.richmarkdown.plugins.PluginSessionData("library", 1, ModelProtocol.JSON.toJson(state));
            restored.activate(f.host, new HostCapabilities(2, 12, Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                    .toCompletableFuture().join();
            restored.onShowView(DOCUMENT).toCompletableFuture().join();
            assertEquals("Draft", f.node("input").value());
            assertEquals("Aktuelle Markierung", f.node("scope").value());
        }
    }

    @Test void sessionCapacityPreservesStoredDataAndKeepsTheNewDraftInMemory() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false);
             var restored = new EditorAssistant()) {
            var templates = new LinkedHashMap<String, String>();
            for (int i = 0; i < 249; i++) {
                templates.put("Template " + i, "x".repeat(8000));
            }
            var state = Map.of("conversations", Map.of(), "templates", templates, "drafts", Map.of());
            f.session = new de.richmarkdown.plugins.PluginSessionData("library", 1, ModelProtocol.JSON.toJson(state));
            restored.activate(f.host, new HostCapabilities(2, 12, Set.of(), ChunkedJsonFrames.MAX_MESSAGE_BYTES))
                    .toCompletableFuture().join();
            restored.onShowView(DOCUMENT).toCompletableFuture().join();
            var saved = f.session;
            var input = "y".repeat(8000);
            restored.onUiEvent(new UiEvent(DOCUMENT, "ai-editor", "chat", "action", Map.of("input", input)))
                    .toCompletableFuture().join();
            assertEquals(saved, f.session);
            assertEquals(input, f.node("input").value());
            assertTrue(f.node("status").label().contains("Sitzungsspeicher voll"));
        }
    }

    @Test void unfinishedRequestRejectsDuplicateCommandsAndScopeChanges() {
        try (var f = new Fixture(AssistantLibrary.empty(), false, false)) {
            f.event("templates");
            f.event("saveTemplate", Map.of("templateName", "Extra", "templateText", "More"));
            f.event("chat");
            var template = f.node("quickTemplates").children().getFirst().id();
            f.send("Review");
            f.event("send", Map.of("input", "Next"));
            f.event("clear");
            f.event("retry");
            f.event(template);
            f.event("translateSelected");
            f.event("previewSource0");
            f.event("undo");
            f.event("scope", Map.of("scope", "Alle Dokumente"));
            f.assistant.execute(new PluginCommand("translate", DOCUMENT)).toCompletableFuture().join();
            f.event("refresh");
            assertEquals(1, f.requests.size());
            assertEquals("Next", f.node("input").value());
            assertEquals("Aktuelles Dokument", f.node("scope").value());
            f.event("cancel");
            assertEquals(1, f.cancellations.size());
        }
    }
}
