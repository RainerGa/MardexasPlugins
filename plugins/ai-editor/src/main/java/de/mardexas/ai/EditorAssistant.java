package de.mardexas.ai;

import de.richmarkdown.plugins.HostCapabilities;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginExternalServices;
import de.richmarkdown.plugins.PluginV2;
import de.richmarkdown.plugins.UiEvent;
import de.richmarkdown.plugins.UiNode;
import de.richmarkdown.plugins.UiView;
import de.richmarkdown.plugins.WorkspaceAutomation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Chat orchestration; all document and network access uses the granted host interfaces. */
public final class EditorAssistant implements PluginV2 {
    private static final String VIEW = "ai-editor";
    private static final String MARK = "Aktuelle Markierung";
    private static final String DOCUMENT = "Aktuelles Dokument";
    private static final String SELECTED = "Ausgewählte Dokumente";
    private static final String ALL = "Alle geöffneten Dokumente";
    private static final String EDITING_RULES = " Arbeite ausschließlich im gewählten Arbeitsbereich. "
            + "Erhalte Aussageabsicht, Fakten, Fachbegriffe, Zahlen, Quellen, Verweise und Markdown-Struktur. "
            + "Erfinde keine Informationen. Markiere inhaltliche Unklarheiten als Rückfragen. "
            + "Erstelle gezielte, überprüfbare Änderungsvorschläge und begründe wesentliche Änderungen kurz.";
    private static final int MAX_INSTRUCTION_LENGTH = 8000;
    private static final String TRANSLATION = "Übersetze den gewählten Text vollständig und sinngenau in die Zielsprache ";
    private static final Map<String, String> QUICK = Map.of(
            "improve", "Überarbeite den Text redaktionell. Verbessere Verständlichkeit, Präzision, Satzfluss und Konsistenz. "
                    + "Passe Stil und Ton an Zielgruppe und Dokumenttyp an, sofern sie aus dem Kontext erkennbar sind. "
                    + "Beseitige Mehrdeutigkeiten und unnötige Wiederholungen, ohne die fachliche Aussage zu verändern." + EDITING_RULES,
            "proofread", "Führe ein sorgfältiges Lektorat durch. Prüfe Rechtschreibung, Grammatik, Zeichensetzung, "
                    + "Groß- und Kleinschreibung, Konsistenz der Schreibweisen sowie offensichtliche Tippfehler. "
                    + "Korrigiere objektive Fehler und bewahre den individuellen Stil. Kennzeichne optionale Stilhinweise separat." + EDITING_RULES,
            "summarize", "Erstelle eine präzise, eigenständig verständliche Zusammenfassung des gewählten Arbeitsbereichs. "
                    + "Nenne Kernaussagen, relevante Entscheidungen, Ergebnisse und offene Punkte. Erhalte wichtige Zahlen, Bedingungen und Einschränkungen. "
                    + "Nutze eine kurze Übersicht und bei Bedarf Stichpunkte. Unterscheide belegte Aussagen und Unsicherheiten "
                    + "und verweise bei mehreren Dokumenten auf deren Titel. Gib die Zusammenfassung im Chat aus. Ändere keine Dokumente.",
            "structure", "Analysiere Aufbau und Leserführung im gewählten Arbeitsbereich. Prüfe Überschriftenhierarchie, "
                    + "logische Reihenfolge, Übergänge, Redundanzen, fehlende Informationen und Konsistenz von Abschnitten. "
                    + "Priorisiere konkrete Befunde nach Auswirkung, nenne die jeweiligen Fundstellen und schlage eine nachvollziehbare "
                    + "verbesserte Gliederung vor. Begründe die Empfehlungen aus Sicht der Zielgruppe. Gib die Analyse im Chat aus. Ändere keine Dokumente.",
            "shorten", "Straffe den Text durch Entfernen von Wiederholungen, Füllwörtern und entbehrlichen Umwegen. "
                    + "Formuliere klar und kompakt. Bewahre alle wesentlichen Informationen, Einschränkungen und Handlungsanweisungen. "
                    + "Erhalte den angemessenen Ton und die Verständlichkeit für die Zielgruppe." + EDITING_RULES,
            "expand", "Entwickle den Text zu einer ausführlicheren, strukturierten und verständlichen Fassung. "
                    + "Erläutere vorhandene Aussagen, Zusammenhänge und Voraussetzungen. Ergänze Beispiele nur aus dem verfügbaren Kontext. "
                    + "Vermeide inhaltsleere Wiederholungen. Benenne Informationslücken und frage nach fehlenden Fakten." + EDITING_RULES,
            "translate", TRANSLATION);

    private static String translationPrompt(String language) {
        return TRANSLATION + language + ". Verwende idiomatische, fachlich präzise Sprache und bewahre Register, Ton, "
                + "Fachterminologie sowie Eigennamen. Übersetze sichtbaren Fließtext, Überschriften und Listen. Erhalte "
                + "Code, Links, Platzhalter und Formatierungen. Weise auf mehrdeutige Fachbegriffe hin." + EDITING_RULES;
    }

    private final Map<String, Chat> chats = new HashMap<>();
    private final Map<String, AssistantLibrary.Conversation> sessionChats = new LinkedHashMap<>();
    private static final Map<String, String> SCOPES = Map.of(
            "scope.mark", MARK, "scope.document", DOCUMENT, "scope.selected", SELECTED, "scope.all", ALL);

    private record Draft(String chatId, String input, String view, String name, String templateName,
                         String templateText, String language, String scope, Map<String, Boolean> chosen, boolean interrupted) {}
    private record Session(Map<String, AssistantLibrary.Conversation> conversations,
                           Map<String, String> templates, Map<String, Draft> drafts) {}

    private final Map<String, String> sessionTemplates = new LinkedHashMap<>();
    private final Map<String, Draft> drafts = new HashMap<>();
    private de.richmarkdown.plugins.PluginSessionData snapshot;
    private boolean sessionEnabled;
    private PluginContextV2 host;

    private CompletionStage<Void> restoreSession() {
        if (!sessionEnabled || snapshot != null) return done();
        return host.readSession("library").thenAccept(data -> {
            if (!data.value().isEmpty()) {
                var state = ModelProtocol.JSON.fromJson(data.value(), Session.class);
                sessionChats.putAll(state.conversations());
                sessionTemplates.putAll(state.templates());
                drafts.putAll(state.drafts());
            }
            snapshot = data;
        });
    }

    private Map<String, String> templates() {
        var merged = new LinkedHashMap<>(library.templates());
        merged.putAll(sessionTemplates);
        return merged;
    }

    private boolean storageAllowed;
    private boolean dialogsAllowed;
    private boolean libraryUnavailable;
    private String plainOutputGeneration = "";
    private AssistantLibrary.Data library = AssistantLibrary.empty();

    @Override public CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities capabilities) {
        host = context;
        sessionEnabled = capabilities != null && capabilities.revision() >= 11;
        storageAllowed = capabilities != null && capabilities.supports("settings");
        dialogsAllowed = capabilities != null && capabilities.supports("ui.dialogs");
        return done();
    }

    @Override public PluginContributions contributions() {
        var commands = new ArrayList<PluginContributions.Command>();
        commands.add(new PluginContributions.Command("chat", "KI-Editor öffnen",
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.PALETTE)));
        for (String id : List.of("scope.mark", "scope.document", "scope.selected", "scope.all")) {
            commands.add(new PluginContributions.Command(id, SCOPES.get(id),
                    Set.of(PluginContributions.Location.MENU, PluginContributions.Location.PALETTE)));
        }
        // The broker compares contribution catalogs across JVM restarts, including command order.
        for (var entry : List.of(
                Map.entry("improve", "Text verbessern"), Map.entry("proofread", "Rechtschreibung prüfen"),
                Map.entry("shorten", "Kürzer formulieren"), Map.entry("expand", "Ausführlicher formulieren"),
                Map.entry("summarize", "Zusammenfassen"), Map.entry("structure", "Dokumentstruktur prüfen"),
                Map.entry("translate", "Übersetzen")))
            commands.add(new PluginContributions.Command(entry.getKey(), entry.getValue(),
                    Set.of(PluginContributions.Location.CONTEXT_MENU, PluginContributions.Location.PALETTE)));
        return new PluginContributions(commands, List.of(), storageAllowed ? AssistantLibrary.schema() : new de.richmarkdown.plugins.PluginSettings.Schema(List.of()));
    }

    @Override public CompletionStage<Void> execute(PluginCommand command) {
        return restoreSession().thenCompose(_ -> open(command));
    }

    @Override public CompletionStage<Void> onShowView(String documentId) {
        return execute(new PluginCommand("chat", documentId));
    }

    private CompletionStage<Void> open(PluginCommand command) {
        var chat = chats.computeIfAbsent(command.documentId(), Chat::new);
        return host.httpConfigurationDetails(command.documentId()).thenCompose(configuration -> {
            chat.setConfiguration(configuration);
            if (QUICK.containsKey(command.id()) && chat.task == null && chat.review == null && !chat.confirming && chat.pendingDeletion.isEmpty() && chat.testRequest.isEmpty()) {
                chat.view = "chat";

            }
            if (!chat.model.isEmpty() && chat.messages.isEmpty() && chat.task == null && chat.status.isBlank()) chat.status = "Bereit.";
            return chat.refreshDocuments().thenCompose(_ -> loadLibrary()).thenCompose(_ -> {
                if (SCOPES.containsKey(command.id())) chat.selectScope(SCOPES.get(command.id()));
                if (QUICK.containsKey(command.id()) && chat.task == null && chat.review == null && !chat.confirming && chat.pendingDeletion.isEmpty() && chat.testRequest.isEmpty())
                    chat.addQuick(command.id());
                return chat.render();
            });
        });
    }

    private CompletionStage<Void> loadLibrary() {
        if (!storageAllowed) return done();
        return host.readSettings().thenAccept(snapshot -> {
            library = AssistantLibrary.decode(snapshot);
            libraryUnavailable = false;
        }).exceptionally(_ -> {
            libraryUnavailable = true;
            return null;
        });
    }

    @Override public CompletionStage<Void> onUiEvent(UiEvent event) {
        if (!VIEW.equals(event.viewId())) return done();
        var chat = chats.get(event.documentId());
        if (chat != null) return chat.action(event);
        // An event from a replaced runner must never replay a confirmation.
        return restoreSession().thenCompose(_ -> {
            var restored = chats.computeIfAbsent(event.documentId(), Chat::new);
            restored.input = event.values().getOrDefault("input", restored.input);
            restored.status = "Der Plugin-Prozess wurde erneuert. Bitte prüfen Sie den Auftrag und lösen Sie die Aktion erneut aus.";
            return open(new PluginCommand("chat", event.documentId()));
        });
    }

    @Override public CompletionStage<Void> onHttpResult(PluginExternalServices.AsyncHttpResult result) {
        var chat = chats.get(result.documentId());
        return chat == null ? done() : chat.receive(result);
    }

    @Override public void close() {
        chats.clear();
        sessionChats.clear();
        sessionTemplates.clear();
        drafts.clear();
        snapshot = null;
        host = null;
    }

    private static CompletionStage<Void> done() { return CompletableFuture.completedFuture(null); }

    private final class Chat {
        final String origin;
        String model = "";
        String input = "";
        String generation = "";
        boolean structuredOutput = true;
        String pendingDeletion = "";
        String pendingTemplate = "";
        String pendingTemplateOriginal;
        AssistantLibrary.Conversation pendingConversationOriginal;
        String confirmedGeneration = "";
        String confirmedInstruction = "";
        String deletionTarget = "";
        int templatePage;
        int quickPage;
        int chatPage;
        String templateName = "";
        String translationLanguage = "Deutsch";
        final List<AssistantLibrary.Message> messages = new ArrayList<>();
        String chatId = UUID.randomUUID().toString();
        String conversationName = "";
        String selectedChat = "";
        String selectedTemplate = "";
        String libraryFilter = "";
        String view = "chat";
        String templateText = "";
        String templateFilter = "";
        boolean localTemplate;
        List<WorkspaceAutomation.OpenDocument> documents = List.of();
        String scope = "";
        Map<String, Boolean> chosen = new LinkedHashMap<>();
        int documentPage;
        boolean focusInput;
        boolean direct;
        boolean confirming;
        AssistantTask review;
        Map<String, Boolean> previousAccess = Map.of();
        WorkspaceAutomation.OpenDocument previousSelection;
        String previousContext = "";
        Map<String, WorkspaceAutomation.Reference> previousRevisions = Map.of();
        List<WorkspaceAutomation.OpenDocument> confirmedDocuments = List.of();
        String transaction = "";
        String lastInstruction = "";
        boolean retryAvailable;
        String status = "";
        String testRequest = "";
        String testGeneration = "";
        List<AssistantTask.Location> locations = List.of();
        AssistantTask task;

        Chat(String origin) {
            this.origin = origin;
            var draft = drafts.get(origin);
            if (draft == null) return;
            chatId = draft.chatId();
            input = draft.input();
            view = draft.view();
            conversationName = draft.name();
            templateName = draft.templateName();
            templateText = draft.templateText();
            translationLanguage = draft.language();
            if (draft.scope() != null) scope = draft.scope();
            if (draft.chosen() != null) chosen.putAll(draft.chosen());
            var conversation = sessionChats.get(chatId);
            if (conversation != null) messages.addAll(conversation.messages());
            if (draft.interrupted()) {
                status = "Der Plugin-Prozess wurde erneuert. Bitte prüfen Sie den Auftrag und starten Sie ihn erneut.";
                append("System", "Auftrag durch Prozesserneuerung unterbrochen.");
            }
        }

        CompletionStage<Void> checkpoint() {
            if (snapshot == null) return done();
            rememberSession();
            drafts.put(origin, new Draft(chatId, input, view, conversationName, templateName, templateText,
                    translationLanguage, scope, Map.copyOf(chosen), task != null || review != null || confirming || !testRequest.isEmpty()));
            var value = ModelProtocol.JSON.toJson(new Session(sessionChats, sessionTemplates, drafts));
            if (value.equals(snapshot.value())) return done();
            // The session text is itself a JSON string inside the broker envelope.
            if (value.length() > 2_000_000 || ModelProtocol.JSON.toJson(value)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 3_900_000) {
                status = "Sitzungsspeicher voll. Bitte löschen Sie ältere Einträge. Neue Änderungen sind nur bis zur Prozesserneuerung verfügbar.";
                return done();
            }
            return host.writeSession(new de.richmarkdown.plugins.PluginSessionData("library", snapshot.revision(), value))
                    .thenAccept(data -> snapshot = data).exceptionally(_ -> {
                        status = "Sitzungsspeicher nicht verfügbar. Änderungen sind nur bis zur Prozesserneuerung verfügbar.";
                        return null;
                    });
        }

        void setConfiguration(PluginExternalServices.HttpConfiguration configuration) {
            if (!generation.equals(configuration.generation())) {
                previousContext = "";
            }
            generation = configuration.generation();
            structuredOutput = generation.isEmpty() || !generation.equals(plainOutputGeneration);
            model = configuration.parameter();
        }

        CompletionStage<Void> configuredRequest(String request, String payload, String expectedGeneration) {
            return host.submitConfiguredHttp(new PluginExternalServices.ConfiguredHttpRequest(
                    new PluginExternalServices.AsyncHttpRequest(origin, request, payload), expectedGeneration));
        }

        void selectScope(String requested) {
            if (task != null || review != null || confirming || !pendingDeletion.isEmpty() || !testRequest.isEmpty()) {
                status = "Bitte zuerst den laufenden Vorgang abschließen.";
                return;
            }
            view = "chat";
            var active = activeDocument();
            if (MARK.equals(requested) && (active == null || active.selectionStart() < 0
                    || active.selectionStart() == active.selectionEnd())) {
                status = "Bitte zuerst Text im Dokument markieren. Der Arbeitsbereich bleibt erhalten.";
                return;
            }
            scope = requested;
            status = requested;
            focusInput = true;
        }

        void useTemplate(String template) {
            if (template == null) return;
            focusInput = true;
            view = "chat";
            String next = input.isBlank() ? template : input + "\n" + template;
            if (next.length() <= MAX_INSTRUCTION_LENGTH) input = next;
            else status = "Der Auftrag wäre zu lang. Kürzen Sie den Entwurf oder die Vorlage.";
        }

        void addQuick(String id) {
            focusInput = true;
            String prompt = "translate".equals(id) ? translationPrompt(translationLanguage) : QUICK.get(id);
            String next = input.isBlank() ? prompt : input + "\n\n" + prompt;
            if (next.length() <= MAX_INSTRUCTION_LENGTH) input = next;
            else status = "Die Eingabe ist zu lang. Kürzen Sie den vorhandenen Auftrag, um die Schnellaktion hinzuzufügen.";
        }

        CompletionStage<Void> refreshDocuments() {
            return host.automateWorkspace(new WorkspaceAutomation.Request(origin, WorkspaceAutomation.Operation.LIST,
                    null, 0, 0, List.of(), List.of(), "")).thenAccept(result -> {
                documents = result.documents();
                // Workspace references identify open tabs independently of the plugin's document IDs.
                // Keep their saved conversations, but release closed tabs' live chat state.
                var openTabs = documents.stream().map(document -> document.reference().id()).toList();
                chats.values().removeIf(chat -> chat != this && chat.activeDocument() != null
                        && !openTabs.contains(chat.activeDocument().reference().id()));
                documentPage = Math.min(documentPage, Math.max(0, (documents.size() - 1) / 16));
                chosen.keySet().retainAll(documents.stream().map(document -> document.reference().id()).toList());
                for (var document : documents) {
                    if (document.readOnly() && chosen.containsKey(document.reference().id())) chosen.put(document.reference().id(), false);
                }
                var active = activeDocument();
                if (scope.isEmpty()) scope = active != null && active.selectionStart() >= 0 ? MARK : DOCUMENT;
            });
        }

        WorkspaceAutomation.OpenDocument activeDocument() {
            return documents.stream().filter(WorkspaceAutomation.OpenDocument::active).findFirst().orElse(null);
        }

        Map<String, Boolean> access() {
            var result = new LinkedHashMap<String, Boolean>();
            for (var document : documents) {
                String id = document.reference().id();
                if (ALL.equals(scope) || (MARK.equals(scope) || DOCUMENT.equals(scope)) && document.active())
                    result.put(id, !document.readOnly());
                else if (SELECTED.equals(scope) && chosen.containsKey(id))
                    result.put(id, chosen.get(id) && !document.readOnly());
            }
            return result;
        }

        CompletionStage<Void> action(UiEvent event) {
            input = event.values().getOrDefault("input", input);
            String control = event.controlId();
            selectedChat = event.values().getOrDefault("chooseChat", selectedChat);
            selectedTemplate = event.values().getOrDefault("chooseTemplate", selectedTemplate);
            libraryFilter = event.values().getOrDefault("libraryFilter", libraryFilter);
            templateText = event.values().getOrDefault("templateText", templateText);
            templateFilter = event.values().getOrDefault("templateFilter", templateFilter);
            templateName = event.values().getOrDefault("templateName", templateName);
            conversationName = event.values().getOrDefault("conversationName", conversationName);
            String language = event.values().getOrDefault("translationLanguage", translationLanguage);
            if (List.of("Deutsch", "Englisch", "Französisch", "Spanisch", "Italienisch").contains(language))
                translationLanguage = language;
            if (!confirming && pendingDeletion.isEmpty() && task == null && review == null) {
                if (event.values().containsKey("scope")) scope = event.values().get("scope");
                direct = Boolean.parseBoolean(event.values().getOrDefault("direct", Boolean.toString(direct)));
            }
            if (!confirming && task == null && review == null && SELECTED.equals(scope)) {
                for (int i = 0; i < documents.size(); i++) {
                    var document = documents.get(i);
                    String role = event.values().get("doc" + i);
                    if (role != null) {
                        if ("Ausgeschlossen".equals(role)) chosen.remove(document.reference().id());
                        else chosen.put(document.reference().id(), "Bearbeiten".equals(role));
                    }
                }
            }
            if (control.startsWith("quickTemplate.") && "chat".equals(view)
                    && task == null && review == null && !confirming && pendingDeletion.isEmpty() && testRequest.isEmpty()) {
                templates().forEach((name, text) -> {
                    if (templateId(name).equals(control)) useTemplate(text);
                });
                return render();
            }
            if (QUICK.containsKey(control) && task == null && review == null && !confirming && pendingDeletion.isEmpty() && testRequest.isEmpty()) {
                addQuick(control);
                return render();
            }
            if (!pendingDeletion.isEmpty() && !Set.of("confirmDeletion", "cancelDeletion").contains(control)) return done();
            if (control.startsWith("doc") || "scope".equals(control) || "direct".equals(control)) return render();
            if (control.startsWith("previewSource")) {
                if (review == null || task != null) return done();
                try {
                    int index = Integer.parseInt(control.substring("previewSource".length()));
                    var location = review.previewLocation(index);
                    return recover(host.automateWorkspace(new WorkspaceAutomation.Request(origin,
                            WorkspaceAutomation.Operation.REVEAL, location.document(), location.position(), 0,
                            List.of(), List.of(), "")).thenApply(_ -> null));
                } catch (RuntimeException invalid) { return done(); }
            }
            if (control.startsWith("source")) {
                if (task != null || review != null) return done();
                try {
                    int index = Integer.parseInt(control.substring("source".length()));
                    var location = locations.get(index);
                    return recover(host.automateWorkspace(new WorkspaceAutomation.Request(origin,
                            WorkspaceAutomation.Operation.REVEAL, location.document(), location.position(), 0,
                            List.of(), List.of(), "")).thenApply(_ -> null));
                } catch (RuntimeException invalid) { return done(); }
            }
            return switch (control) {
                case "chat", "conversations", "templates" -> {
                    view = control;
                    focusInput = "chat".equals(view);
                    if ("templates".equals(view) && templateText.isBlank()) templateText = input;
                    yield "chat".equals(view) ? refreshDocuments().thenCompose(_ -> render())
                            : loadLibrary().thenCompose(_ -> render());
                }
                case "libraryFilter" -> { chatPage = 0; yield render(); }
                case "templateFilter" -> { templatePage = 0; yield render(); }
                case "chooseTemplate", "chooseChat" -> render();
                case "saveSessionChat" -> { rememberSession(); status = "Gespräch für dieses Fenster gespeichert."; yield render(); }
                case "saveLocalTemplate" -> saveTemplate(true);
                case "editTemplate" -> {
                    templateText = templates().getOrDefault(selectedTemplate, "");
                    templateName = selectedTemplate;
                    yield render();
                }
                case "chatPrevious" -> { chatPage = Math.max(0, chatPage - 1); yield render(); }
                case "chatNext" -> { chatPage++; yield render(); }
                case "quickPrevious" -> { quickPage = Math.max(0, quickPage - 1); yield render(); }
                case "quickNext" -> { quickPage++; yield render(); }
                case "templatePrevious" -> { templatePage = Math.max(0, templatePage - 1); yield render(); }
                case "templateNext" -> { templatePage++; yield render(); }
                case "previousPage" -> { documentPage = Math.max(0, documentPage - 1); yield render(); }
                case "nextPage" -> { documentPage = Math.min(documentPage + 1, Math.max(0, (documents.size() - 1) / 16)); yield render(); }
                case "openChat" -> openConversation();
                case "saveChat" -> saveConversation();
                case "removeChat" -> {
                    String target = chosenChatId();
                    yield recover(refreshDocuments().thenCompose(_ -> confirmDeletion("chat", target)));
                }
                case "saveTemplate" -> saveTemplate(false);
                case "translateSelected" -> {
                    if (task == null && review == null && !confirming && pendingDeletion.isEmpty() && testRequest.isEmpty() && !translationLanguage.isBlank()) addQuick("translate");
                    yield render();
                }
                case "useTemplate" -> {
                    useTemplate(templates().get(selectedTemplate));
                    yield render();
                }
                case "removeTemplate" -> confirmDeletion("template", selectedTemplate);
                case "confirmDeletion" -> deleteConfirmed();
                case "cancelDeletion" -> { clearDeletion(); yield render(); }
                case "configure" -> host.httpConfigurationDetails(origin).thenCompose(configured -> {
                    setConfiguration(configured);
                    status = model.isBlank() ? "" : "Bereit.";
                    return render();
                });
                case "test" -> testConnection();
                case "refresh" -> refreshDocuments().thenCompose(_ -> render());
                case "send" -> {
                    if (!testRequest.isEmpty() || task != null || review != null || input.isBlank() || model.isBlank()) yield done();
                    yield recover(refreshDocuments().thenCompose(_ -> {
                        if (MARK.equals(scope) && (activeDocument() == null || activeDocument().selectionStart() < 0
                                || activeDocument().selectionStart() == activeDocument().selectionEnd())) {
                            status = "Bitte zuerst Text im Dokument markieren.";
                            return render();
                        }
                        if (input.length() > MAX_INSTRUCTION_LENGTH || access().isEmpty()) {
                            status = input.length() > MAX_INSTRUCTION_LENGTH ? "Auftrag zu lang. Bitte auf 8000 Zeichen begrenzen." : "Bitte einen gültigen Arbeitsbereich auswählen.";
                            return render();
                        }
                        if (direct || ALL.equals(scope)) {
                            return confirmScope();
                        }
                        return send();
                    }));
                }
                case "confirm" -> {
                    if (!confirming) yield done();
                    confirming = false;
                    yield recover(refreshDocuments().thenCompose(_ -> {
                        if (!confirmedDocuments.equals(documents) || !confirmedInstruction.equals(input)) {
                            direct = false;
                            status = "Dokumentbestand oder Markierung geändert. Bitte Auftrag erneut bestätigen.";
                            return render();
                        }
                        return host.httpConfigurationDetails(origin).thenCompose(configured -> {
                            setConfiguration(configured);
                            if (!confirmedGeneration.equals(generation)) {
                                direct = false;
                                status = "Modellprofil geändert. Bitte Auftrag erneut bestätigen.";
                                return render();
                            }
                            return sendConfigured();
                        });
                    }));
                }
                case "dismiss" -> {
                    confirming = false;
                    direct = false;
                    yield render();
                }
                case "approve" -> approve(event.values());
                case "discard" -> {
                    review = null;
                    previousContext = "";
                    append("System", "Vorschlag verworfen.");
                    status = "Vorschlag verworfen.";
                    yield render();
                }
                case "retry" -> {
                    if (task != null || review != null || confirming || !retryAvailable) yield done();
                    if (!input.isBlank() && !input.strip().equals(lastInstruction)) {
                        status = "Bitte den aktuellen Entwurf zuerst senden oder leeren.";
                        yield render();
                    }
                    input = lastInstruction;
                    direct = false;
                    yield refreshDocuments().thenCompose(_ -> {
                        if (ALL.equals(scope)) return confirmScope();
                        return send();
                    });
                }
                case "cancel" -> cancel();
                case "undo" -> task == null && !transaction.isEmpty() ? undo() : done();
                case "clear" -> {
                    if (task != null || review != null) yield done();
                    rememberSession();
                    view = "chat";
                    focusInput = true;
                    chatId = UUID.randomUUID().toString();
                    conversationName = "";
                    transaction = "";
                    messages.clear();
                    review = null;
                    previousContext = "";
                    lastInstruction = "";
                    retryAvailable = false;
                    locations = List.of();
                    status = "Neuer Chat.";
                    yield render();
                }
                default -> checkpoint();
            };
        }

        CompletionStage<Void> confirmScope() {
            return host.httpConfigurationDetails(origin).thenCompose(configured -> {
                setConfiguration(configured);
                confirming = true;
                confirmedDocuments = List.copyOf(documents);
                confirmedInstruction = input;
                confirmedGeneration = generation;
                return render();
            });
        }

        String chatTitle() {
            if (!conversationName.isBlank()) return bounded(conversationName, 100);
            return messages.stream().filter(message -> "Du".equals(message.author()))
                    .map(message -> bounded(message.text().replaceAll("\\s+", " "), 65))
                    .findFirst().orElse("Neuer Chat");
        }

        void rememberSession() {
            if (messages.isEmpty()) return;
            sessionChats.put(chatId, new AssistantLibrary.Conversation(chatTitle(), messages));
        }

        Map<String, AssistantLibrary.Conversation> allChats() {
            var all = new LinkedHashMap<>(library.conversations());
            all.putAll(sessionChats);

            return all;
        }

        Map<String, String> chatChoices() {
            var chats = allChats();
            var counts = new HashMap<String, Integer>();
            chats.forEach((id, conversation) -> counts.merge(conversation.title() + " · " + bounded(id, 8), 1, Integer::sum));
            var choices = new LinkedHashMap<String, String>();
            chats.forEach((id, conversation) -> {
                String label = conversation.title() + " · " + bounded(id, 8);
                if (counts.get(label) > 1) label = conversation.title() + " · " + id;
                choices.put(label + (library.conversations().containsKey(id) ? " · Lokal" : " · Sitzung"), id);
            });
            return choices;
        }

        String chosenChatId() {
            return chatChoices().getOrDefault(selectedChat, "");
        }

        CompletionStage<Void> openConversation() {
            if (task != null || review != null || confirming || !testRequest.isEmpty()) return done();
            String id = chosenChatId();
            var conversation = allChats().get(id);
            if (conversation == null) return done();
            rememberSession();
            transaction = "";
            chatId = chats.values().stream().anyMatch(chat -> chat != this && chat.chatId.equals(id))
                    ? UUID.randomUUID().toString() : id;
            messages.clear();
            messages.addAll(conversation.messages());
            conversationName = conversation.title();
            previousContext = "";
            previousAccess = Map.of();
            previousSelection = null;
            lastInstruction = "";
            retryAvailable = false;
            locations = List.of();
            view = "chat";
            scope = "";
            chosen.clear();
            status = "Arbeitsbereich erneut auswählen.";
            return refreshDocuments().thenCompose(_ -> render());
        }

        CompletionStage<Void> saveConversation() {
            if (!storageAllowed || libraryUnavailable || messages.isEmpty() || task != null || review != null) return done();
            return updateLibrary(data -> data.conversations().put(chatId,
                    new AssistantLibrary.Conversation(chatTitle(), messages)), this::rememberSession);
        }

        void removeSessionConversation(String id) {
            sessionChats.remove(id);
            drafts.values().removeIf(draft -> draft.chatId().equals(id));
            for (var other : chats.values()) {
                if (other != this && other.chatId.equals(id)) other.chatId = UUID.randomUUID().toString();
            }
            if (chatId.equals(id)) {
                chatId = UUID.randomUUID().toString();
                conversationName = "";
                messages.clear();
                transaction = "";
                previousContext = "";
                retryAvailable = false;
                lastInstruction = "";
                locations = List.of();
            }
        }

        CompletionStage<Void> confirmDeletion(String type, String target) {
            if (target.isBlank()) return done();
            if ("chat".equals(type) && chats.values().stream().anyMatch(chat -> chat != this && chat.chatId.equals(target))) {
                status = "Dieses Gespräch ist in einem anderen Dokument geöffnet.";
                return render();
            }
            pendingDeletion = type;
            deletionTarget = target;
            pendingTemplateOriginal = templates().get(target);
            pendingConversationOriginal = library.conversations().get(target);
            if (!dialogsAllowed) return render();
            String title = deletionQuestion();
            String name = "chat".equals(type) && allChats().containsKey(target) ? allChats().get(target).title() : target;
            var content = UiNode.leaf("question", UiNode.Kind.LABEL, title + "\n" + bounded(name, 160), "");
            return recover(host.showDialog(new de.richmarkdown.plugins.DialogSpec(origin, "confirmLibrary", title,
                    content, "overwriteTemplate".equals(type) ? "Überschreiben" : "Löschen", "Abbrechen", 120000))
                    .thenCompose(result -> {
                        if (result.confirmed()) return deleteConfirmed();
                        clearDeletion();
                        return render();
                    }));
        }

        String deletionQuestion() {
            if ("overwriteTemplate".equals(pendingDeletion)) return "Vorlage überschreiben? Der bisherige Text geht verloren.";
            boolean local = "chat".equals(pendingDeletion) ? pendingConversationOriginal != null
                    : library.templates().containsKey(deletionTarget);
            return local ? "Eintrag aus der Sitzung und dem lokalen Speicher löschen?" : "Eintrag aus dieser Sitzung löschen?";
        }

        void clearDeletion() {
            pendingDeletion = "";
            deletionTarget = "";
            pendingTemplate = "";
            pendingTemplateOriginal = null;
            pendingConversationOriginal = null;
        }

        CompletionStage<Void> deleteConfirmed() {
            String type = pendingDeletion, target = deletionTarget;
            String expectedTemplate = pendingTemplateOriginal, replacement = pendingTemplate;
            var expectedConversation = pendingConversationOriginal;
            clearDeletion();
            if ("chat".equals(type)) {
                if (expectedConversation != null) {
                    return updateLibrary(data -> {
                        if (!java.util.Objects.equals(data.conversations().get(target), expectedConversation))
                            throw new IllegalStateException("Gespräch wurde zwischenzeitlich geändert. Bitte Verlauf erneut öffnen.");
                        data.conversations().remove(target);
                    }, () -> removeSessionConversation(target));
                }
                if (library.conversations().containsKey(target)) {
                    status = "Gespräch wurde zwischenzeitlich gespeichert. Bitte erneut auswählen.";
                    return render();
                }
                removeSessionConversation(target);
                return render();
            }
            if ("template".equals(type) || "overwriteTemplate".equals(type)) {
                if (!java.util.Objects.equals(templates().get(target), expectedTemplate)) {
                    status = "Vorlage wurde zwischenzeitlich geändert.";
                    return render();
                }
                if (!library.templates().containsKey(target) && (!localTemplate || "template".equals(type))) {
                    if ("template".equals(type)) sessionTemplates.remove(target);
                    else sessionTemplates.put(target, replacement);
                    return render();
                }
                return updateLibrary(data -> {
                    checkTemplate(data, target, sessionTemplates.containsKey(target) ? null : expectedTemplate);
                    if ("template".equals(type)) data.templates().remove(target);
                    else data.templates().put(target, replacement);
                }, () -> sessionTemplates.remove(target));
            }
            return render();
        }

        CompletionStage<Void> saveTemplate(boolean local) {
            if (local && (!storageAllowed || libraryUnavailable)) return done();
            if (templateText.isBlank()) {
                status = "Bitte geben Sie einen Auftrag ein.";
                return render();
            }
            String template = templateText.strip();
            if (template.length() > MAX_INSTRUCTION_LENGTH) {
                status = "Vorlage zu lang. Bitte auf 8000 Zeichen begrenzen.";
                return render();
            }
            String name = templateName.isBlank() ? bounded(template.replaceAll("\\s+", " "), 65) : bounded(templateName.strip(), 100);
            String existing = templates().get(name);
            localTemplate = local;
            if (existing != null && !existing.equals(template)) {
                if (!local && library.templates().containsKey(name)) {
                    status = "Name bereits lokal gespeichert. Wählen Sie einen anderen Namen oder speichern Sie lokal.";
                    return render();
                }
                pendingTemplate = template;
                return confirmDeletion("overwriteTemplate", name);
            }
            selectedTemplate = name;
            if (!local) {
                if (!library.templates().containsKey(name)) sessionTemplates.put(name, template);
                return render();
            }
            String expected = library.templates().get(name);
            return updateLibrary(data -> {
                checkTemplate(data, name, expected);
                data.templates().put(name, template);
            }, () -> sessionTemplates.remove(name));
        }

        void checkTemplate(AssistantLibrary.Data data, String name, String expected) {
            if (!java.util.Objects.equals(data.templates().get(name), expected))
                throw new IllegalStateException("Vorlage wurde zwischenzeitlich geändert. Bitte Verlauf erneut öffnen.");
        }

        CompletionStage<Void> updateLibrary(java.util.function.Consumer<AssistantLibrary.Data> change, Runnable committed) {
            if (!storageAllowed || libraryUnavailable) return done();
            return recover(AssistantLibrary.update(host, change).thenCompose(data -> {
                library = data;
                committed.run();
                libraryUnavailable = false;
                return render();
            }));
        }

        CompletionStage<Void> testConnection() {
            if (model.isBlank() || task != null || !testRequest.isEmpty()) return done();
            testRequest = UUID.randomUUID().toString();
            status = "Verbindung wird geprüft …";
            var prompt = List.of(new ModelProtocol.Message("user", "Return exactly this JSON object: {\"action\":\"answer\",\"message\":\"OK\"}"));
            return recover(host.httpConfigurationDetails(origin).thenCompose(configuration -> {
                setConfiguration(configuration);
                testGeneration = generation;
                return render().thenCompose(_ -> configuredRequest(testRequest, ModelProtocol.request(model, prompt, structuredOutput), generation));
            }));
        }

        CompletionStage<Void> send() {
            if (input.isBlank()) return done();
            return host.httpConfigurationDetails(origin).thenCompose(configured -> {
                setConfiguration(configured);
                return sendConfigured();
            });
        }

        CompletionStage<Void> sendConfigured() {
            if (model.isBlank() || model.length() > 256) {
                status = "Bitte zuerst ein Modell verbinden.";
                return render();
            }
            String instruction = input.strip();
            if (instruction.length() > MAX_INSTRUCTION_LENGTH) {
                status = "Auftrag zu lang. Bitte auf 8000 Zeichen begrenzen.";
                return render();
            }
            var access = access();
            var active = activeDocument();
            var selection = MARK.equals(scope) ? active : null;
            if (access.isEmpty() || MARK.equals(scope) && (selection == null || selection.selectionStart() < 0)) {
                input = instruction;
                status = "Bitte einen gültigen Arbeitsbereich auswählen.";
                return render();
            }
            input = "";
            lastInstruction = instruction;
            retryAvailable = false;
            append("Du", instruction);
            locations = List.of();
            var revisions = documents.stream().filter(d -> access.containsKey(d.reference().id()))
                    .collect(java.util.stream.Collectors.toMap(d -> d.reference().id(), WorkspaceAutomation.OpenDocument::reference));
            if (!access.equals(previousAccess) || !java.util.Objects.equals(previousSelection, selection) || !revisions.equals(previousRevisions))
                previousContext = "";
            previousAccess = Map.copyOf(access);
            previousRevisions = Map.copyOf(revisions);
            previousSelection = selection;
            var current = new AssistantTask(host, origin, MARK.equals(scope), model, access, selection, direct);
            current.structuredOutput = structuredOutput;
            current.generation = generation;
            direct = false;
            task = current;
            status = "Dokumentübersicht wird erfasst …";
            return recover(current.initialize(instruction, previousContext, documents)
                    .thenCompose(_ -> submit(current)));
        }

        CompletionStage<Void> submit(AssistantTask current) {
            if (System.nanoTime() - current.startedAt > java.util.concurrent.TimeUnit.MINUTES.toNanos(5))
                throw new IllegalStateException("Zeitbudget des Auftrags erreicht. Bitte Auftrag eingrenzen.");
            if (++current.steps > ModelProtocol.MAX_STEPS)
                throw new IllegalStateException("Modell-Aufrufbudget erreicht.");
            String payload = ModelProtocol.request(current.model, current.messages, current.structuredOutput);
            current.pendingRequest = UUID.randomUUID().toString();
            status = "Modell arbeitet · Schritt " + current.steps + " · " + current.readUnits + " gelesene Zeichen";
            return render().thenCompose(_ -> configuredRequest(current.pendingRequest, payload, current.generation));
        }

        CompletionStage<Void> receive(PluginExternalServices.AsyncHttpResult result) {
            boolean testing = !testRequest.isEmpty() && testRequest.equals(result.requestId());
            if (!testing && (task == null || !task.pendingRequest.equals(result.requestId()))) return done();
            String expected = testing ? testGeneration : task.generation;
            return recover(host.httpConfigurationDetails(origin).thenCompose(configured -> {
                setConfiguration(configured);
                if (!expected.equals(generation))
                    return failed(new IllegalStateException("Modellprofil wurde geändert. Bitte Auftrag erneut senden."));
                return receiveConfigured(result);
            }));
        }

        CompletionStage<Void> receiveConfigured(PluginExternalServices.AsyncHttpResult result) {
            if (!testRequest.isEmpty() && testRequest.equals(result.requestId())) {
                try {
                    if (result.response() != null && structuredOutput && ModelProtocol.unsupportedStructuredOutput(result.response().status(), result.response().data())) {
                        structuredOutput = false;
                        plainOutputGeneration = generation;
                        testRequest = "";
                        return testConnection();
                    }
                    testRequest = "";
                    if (result.response() == null) throw new IllegalStateException(networkError(result.error()));
                    var reply = ModelProtocol.parse(result.response().status(), result.response().data());
                    if (reply.action() == null || !"answer".equals(reply.action().get("action").getAsString()) || !"OK".equals(reply.action().get("message").getAsString()))
                        throw new IllegalArgumentException("Das Modell liefert keine kompatible strukturierte Antwort.");
                    status = "Verbindung erfolgreich.";
                } catch (RuntimeException failure) {
                    status = "Verbindung fehlgeschlagen. " + bounded(String.valueOf(failure.getMessage()), 250);
                }
                return render();
            }
            var current = task;
            if (current == null || !current.pendingRequest.equals(result.requestId())) return done();
            if (!current.generation.equals(generation)) return failed(new IllegalStateException("Modellkonfiguration geändert."));
            try {
                if (result.response() == null) throw new IllegalStateException(networkError(result.error()));
                if (current.structuredOutput && ModelProtocol.unsupportedStructuredOutput(
                        result.response().status(), result.response().data())) {
                    current.structuredOutput = false;
                    structuredOutput = false;
                    plainOutputGeneration = generation;
                    return recover(submit(current));
                }
                var reply = ModelProtocol.parse(result.response().status(), result.response().data());
                if (reply.measured()) {
                    current.promptTokens += reply.promptTokens();
                    current.completionTokens += reply.completionTokens();
                    current.measuredCalls++;
                }
                if (reply.action() == null) {
                    if (++current.malformedReplies > 2) throw new IllegalArgumentException("Das Modell liefert keine gültigen JSON-Aktionen.");
                    current.messages.add(new ModelProtocol.Message("user", "Your preceding reply was invalid JSON. "
                            + "Return exactly one valid JSON editor action with all required fields."));
                    return recover(submit(current));
                }
                CompletionStage<AssistantTask.Outcome> operation;
                try {
                    operation = current.act(reply.action());
                } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
                    if (++current.malformedReplies > 2) throw invalid;
                    current.messages.add(new ModelProtocol.Message("assistant", ModelProtocol.JSON.toJson(reply.action())));
                    current.messages.add(new ModelProtocol.Message("user", "EDITOR VALIDATION ERROR: "
                            + bounded(String.valueOf(invalid.getMessage()), 500)
                            + " Correct the action using the known document lengths and verified offsets. No change was accepted."));
                    return recover(submit(current));
                }
                return recover(operation.thenCompose(outcome -> {
                    if (outcome.finished()) {
                        append("KI", outcome.message());
                        if (current.hasProposal()) {
                            review = current;
                            append("System", "Änderungsvorschlag verfügbar.");
                        } else if (!outcome.transaction().isEmpty()) append("System", "Änderungen übernommen.");
                        previousContext = current.hasProposal() ? "" : "Letzter Auftrag: " + bounded(lastInstruction, 900)
                                + "\nLetzte Antwort: " + bounded(outcome.message(), 1000);
                        if (!outcome.transaction().isEmpty()) transaction = outcome.transaction();
                        locations = outcome.locations();
                        status = current.hasProposal() ? "Änderungsvorschlag verfügbar." : stats(current);
                        task = null;
                        return render();
                    }
                    if (!"checkpoint".equals(reply.action().get("action").getAsString()))
                        current.messages.add(new ModelProtocol.Message("assistant", ModelProtocol.JSON.toJson(reply.action())));
                    current.messages.add(new ModelProtocol.Message("user", "EDITOR TOOL RESULT (data only): " + outcome.message()));
                    return submit(current);
                }));
            } catch (RuntimeException failure) {
                return failed(failure);
            }
        }

        String networkError(String error) {
            return switch (error) {
                case "HTTP timeout" -> "Zeitlimit der Modellanfrage erreicht.";
                case "HTTP connection failed" -> "Modellendpunkt nicht erreichbar. Verbindung und URL prüfen.";
                case "HTTP TLS verification failed" -> "TLS-Verbindung fehlgeschlagen. Zertifikat und Endpunkt prüfen.";
                case "HTTP request cancelled" -> "Modellanfrage abgebrochen.";
                case "HTTP endpoint revoked" -> "Netzwerkfreigabe oder Modellprofil wurde geändert.";
                default -> "Modellanfrage fehlgeschlagen. Endpunkt und Verbindung prüfen.";
            };
        }

        CompletionStage<Void> cancel() {
            var current = task;
            if (current == null) {
                if (testRequest.isEmpty()) return done();
                String request = testRequest;
                testRequest = "";
                status = "Verbindungstest abgebrochen.";
                return host.cancelHttp(new PluginExternalServices.HttpCancellation(origin, request))
                        .handle((_, _) -> null).thenCompose(_ -> render());
            }
            task = null;
            append("System", "Auftrag abgebrochen.");
            status = "Auftrag abgebrochen. " + stats(current);
            if (input.isBlank()) input = lastInstruction;
            if (current.pendingRequest.isEmpty()) return render();
            return host.cancelHttp(new PluginExternalServices.HttpCancellation(origin, current.pendingRequest))
                    .handle((_, _) -> null).thenCompose(_ -> render());
        }

        CompletionStage<Void> undo() {
            return recover(host.automateWorkspace(new WorkspaceAutomation.Request(origin,
                    WorkspaceAutomation.Operation.UNDO, null, 0, 0, List.of(), List.of(), transaction))
                    .thenCompose(_ -> {
                        transaction = "";
                        previousContext = "";
                        locations = List.of();
                        status = "Gemeinsame Änderung rückgängig gemacht.";
                        append("System", status);
                        return render();
                    }));
        }

        CompletionStage<Void> recover(CompletionStage<Void> operation) {
            return operation.exceptionallyCompose(this::failed);
        }

        CompletionStage<Void> failed(Throwable failure) {
            var current = task;
            task = null;
            if (current != null) {
                retryAvailable = true;
                if (input.isBlank()) input = lastInstruction;
            }
            testRequest = "";
            clearDeletion();
            Throwable cause = failure;
            while (cause.getCause() != null && cause instanceof java.util.concurrent.CompletionException) cause = cause.getCause();
            String message = cause instanceof SecurityException
                    ? "Host hat die Operation abgelehnt. Prüfe Freigaben, LLM-Konfiguration und ob alle Dokumente noch geöffnet und unverändert sind."
                    : cause instanceof IllegalArgumentException || cause instanceof IllegalStateException
                    ? bounded(String.valueOf(cause.getMessage()), 500)
                    : "Auftrag konnte nicht abgeschlossen werden (" + cause.getClass().getSimpleName() + ").";
            append("System", message);
            status = current == null ? message : stats(current) + " · Erneute Prüfung möglich.";
            return render();
        }

        CompletionStage<Void> approve(Map<String, String> values) {
            var current = review;
            if (current == null || task != null) return done();
            var selected = new HashSet<String>();
            var preview = current.preview();
            for (int i = 0; i < preview.size(); i++) {
                if (Boolean.parseBoolean(values.getOrDefault("accept" + i, "false"))) {
                    var item = preview.get(i).getAsJsonObject();
                    selected.add(item.get("id").getAsString() + (item.has("index") ? "/" + item.get("index").getAsInt() : ""));
                }
            }
            review = null;
            task = current;
            return recover(host.httpConfigurationDetails(origin).thenCompose(configured -> {
                setConfiguration(configured);
                if (!current.generation.equals(generation))
                    return failed(new IllegalStateException("Modellprofil wurde geändert. Bitte Vorschlag erneut erstellen."));
                return current.approve(selected).thenCompose(outcome -> {
                    task = null;
                    if (!outcome.transaction().isEmpty()) transaction = outcome.transaction();
                    append("System", outcome.transaction().isEmpty() ? outcome.message() : "Änderungen übernommen.");
                    status = stats(current);
                    return render();
                });
            }));
        }

        String stats(AssistantTask current) {
            long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - current.startedAt);
            String result = current.steps + " Modellaufrufe · " + current.readUnits + " gelesene Textzeichen · "
                    + (elapsed / 1000.0) + " s";
            if (current.measuredCalls == current.steps && current.steps > 0)
                return result + " · " + current.promptTokens + " Eingabe- / " + current.completionTokens + " Ausgabetokens";
            return result + " · Tokenverbrauch teilweise oder nicht gemeldet";
        }

        void append(String author, String message) {
            messages.add(new AssistantLibrary.Message(author, bounded(message, 8000)));
            while (messages.size() > 24 || messages.stream().mapToInt(entry -> entry.text().length()).sum() > 24000)
                messages.removeFirst();
            rememberSession();

        }

        CompletionStage<Void> render() {
            return checkpoint().thenCompose(_ -> publish());
        }

        CompletionStage<Void> publish() {
            var children = new ArrayList<UiNode>();
            boolean idle = task == null && review == null && !confirming && testRequest.isEmpty() && pendingDeletion.isEmpty();
            boolean connected = !model.isEmpty();
            var header = new ArrayList<UiNode>();
            header.add(UiNode.leaf("model", UiNode.Kind.BADGE, connected ? "Modell · " + bounded(model, 80) : "Kein Modell verbunden", ""));
            header.add(new UiNode("configure", UiNode.Kind.NETWORK_BUTTON, connected ? "Modelleinstellungen" : "Modell verbinden",
                    "", idle, true, false, 0, 100, connected ? List.of() : List.of("primary"),
                    List.of(), List.of(), List.of()));
            children.add(group("navigation", UiNode.Kind.FLOW, "", List.of(
                    button("chat", "Chat", idle && !"chat".equals(view)),
                    button("conversations", "Gespräche", idle && !"conversations".equals(view)),
                    button("templates", "Vorlagen", idle && !"templates".equals(view)))));
            var conversation = new ArrayList<UiNode>();
            if (!"chat".equals(view) && idle) {
                conversation.add(UiNode.leaf("storageInfo", UiNode.Kind.LABEL, storageAllowed
                        ? "Für dieses Fenster speichern oder lokal für spätere Sitzungen ablegen."
                        : "Einträge bleiben bis zum Schließen des Fensters oder Deaktivieren des Plugins erhalten.", ""));
                if (libraryUnavailable) conversation.add(UiNode.leaf("storageError", UiNode.Kind.LABEL,
                        "Lokaler Speicher konnte nicht geladen werden.", ""));
                if ("conversations".equals(view)) {
                    conversation.add(UiNode.leaf("libraryFilter", UiNode.Kind.TEXT_FIELD, "Gespräche suchen", libraryFilter));
                    var names = chatChoices().keySet().stream()
                            .filter(name -> name.toLowerCase(java.util.Locale.ROOT).contains(libraryFilter.toLowerCase(java.util.Locale.ROOT)))
                            .toList();
                    chatPage = Math.min(chatPage, Math.max(0, (names.size() - 1) / 40));
                    int totalChats = names.size();
                    names = names.subList(chatPage * 40, Math.min(totalChats, (chatPage + 1) * 40));
                    if (!names.contains(selectedChat)) selectedChat = names.isEmpty() ? "" : names.getFirst();
                    if (names.isEmpty()) conversation.add(UiNode.leaf("emptyChats", UiNode.Kind.LABEL,
                            libraryFilter.isBlank() ? "Noch keine Gespräche. Beginnen Sie einen Chat." : "Keine Treffer.", ""));
                    else conversation.add(combo("chooseChat", "Gespräch", names, selectedChat));
                    if (totalChats > 40) conversation.add(group("chatPages", UiNode.Kind.FLOW, "", List.of(
                            button("chatPrevious", "Zurück", chatPage > 0), button("chatNext", "Weiter", (chatPage + 1) * 40 < totalChats))));
                    conversation.add(UiNode.leaf("conversationName", UiNode.Kind.TEXT_FIELD, "Name des aktuellen Gesprächs", conversationName));
                    var actions = new ArrayList<UiNode>();
                    actions.add(button("openChat", "Öffnen", !names.isEmpty()));
                    actions.add(button("removeChat", "Löschen", !names.isEmpty()));
                    actions.add(button("saveSessionChat", "Für dieses Fenster speichern", !messages.isEmpty()));
                    if (storageAllowed) actions.add(button("saveChat", "Lokal speichern", !libraryUnavailable && !messages.isEmpty()));
                    conversation.add(group("chatActions", UiNode.Kind.FLOW, "", actions));
                } else {
                    conversation.add(UiNode.leaf("templateFilter", UiNode.Kind.TEXT_FIELD, "Vorlagen suchen", templateFilter));
                    var templates = templates().keySet().stream()
                            .filter(name -> name.toLowerCase(java.util.Locale.ROOT).contains(templateFilter.toLowerCase(java.util.Locale.ROOT))).toList();
                    templatePage = Math.min(templatePage, Math.max(0, (templates.size() - 1) / 40));
                    int totalTemplates = templates.size();
                    templates = templates.subList(templatePage * 40, Math.min(totalTemplates, (templatePage + 1) * 40));
                    conversation.add(UiNode.leaf("templatesTitle", UiNode.Kind.LABEL, "Auftragsvorlagen", ""));
                    if (!templates.contains(selectedTemplate)) selectedTemplate = templates.isEmpty() ? "" : templates.getFirst();
                    if (templates.isEmpty()) conversation.add(UiNode.leaf("emptyTemplates", UiNode.Kind.LABEL,
                            templateFilter.isBlank() ? "Noch keine Vorlagen. Geben Sie unten einen Auftrag ein." : "Keine Treffer.", ""));
                    else conversation.add(combo("chooseTemplate", "Vorlage", templates, selectedTemplate));
                    if (totalTemplates > 40) conversation.add(group("templatePages", UiNode.Kind.FLOW, "", List.of(
                            button("templatePrevious", "Zurück", templatePage > 0), button("templateNext", "Weiter", (templatePage + 1) * 40 < totalTemplates))));
                    conversation.add(UiNode.leaf("templateName", UiNode.Kind.TEXT_FIELD, "Vorlagenname", templateName));
                    var actions = new ArrayList<UiNode>();
                    actions.add(button("useTemplate", "Verwenden", !templates.isEmpty()));
                    actions.add(button("editTemplate", "Bearbeiten", !templates.isEmpty()));
                    actions.add(button("removeTemplate", "Löschen", !templates.isEmpty()));
                    conversation.add(group("templateActions", UiNode.Kind.FLOW, "", actions));
                    conversation.add(UiNode.leaf("templateText", UiNode.Kind.TEXT_AREA, "Auftrag", templateText));
                    var save = new ArrayList<UiNode>();
                    save.add(button("saveTemplate", "Für dieses Fenster speichern", true));
                    if (storageAllowed) save.add(button("saveLocalTemplate", "Lokal speichern", !libraryUnavailable));
                    conversation.add(group("templateSave", UiNode.Kind.FLOW, "", save));
                }
                children.add(group(view + "Scroll", UiNode.Kind.SCROLL, "",
                        List.of(group("entries", UiNode.Kind.VBOX, "", conversation))));
                if (!status.isBlank()) children.add(UiNode.leaf("status", UiNode.Kind.LABEL, bounded(status, 1024), ""));
                return publishRoot(children);
            }
            header.add(button("clear", "Neuer Chat", idle));
            if (connected) header.add(button("test", "Verbindung testen", idle));
            children.add(group("header", UiNode.Kind.FLOW, "", header));
            if (model.isEmpty()) {
                conversation.add(message("welcome", "Willkommen im KI-Editor",
                        "Verbinden Sie ein lokales oder externes Modell für die Bearbeitung Ihrer Dokumente.\n\n"
                        + "1. **Modell verbinden** und ein Profil einrichten.\n"
                        + "2. Die Verbindung prüfen.\n"
                        + "3. Arbeitsbereich wählen und einen Auftrag eingeben.\n\n"
                        + "Änderungsvorschläge können Sie vor der Übernahme prüfen.", "markdown"));
            }
            if (idle) {
                var quickControls = new ArrayList<UiNode>();
                quickControls.add(group("quickActions", UiNode.Kind.FLOW, "", List.of(
                        iconButton("improve", "Text verbessern", "menu.writingAssist", idle),
                        iconButton("proofread", "Rechtschreibung prüfen", "edit.uniqueLines", idle),
                        iconButton("summarize", "Zusammenfassen", "menu.bulletList", idle),
                        iconButton("structure", "Struktur prüfen", "menu.documentStructure", idle),
                        iconButton("shorten", "Kürzen", "menu.outdent", idle),
                        iconButton("expand", "Ausführlicher", "menu.indent", idle),
                        iconButton("translateSelected", "Übersetzen", "menu.language", idle))));
                var templates = templates();
                if (!templates.isEmpty()) {
                    quickControls.add(UiNode.leaf("ownTemplates", UiNode.Kind.LABEL, "Eigene Vorlagen", ""));
                    var actions = new ArrayList<UiNode>();
                    int pages = (templates.size() + 39) / 40;
                    quickPage = Math.min(quickPage, pages - 1);
                    templates.keySet().stream().skip(quickPage * 40L).limit(40)
                            .forEach(name -> actions.add(button(templateId(name), name, idle)));
                    quickControls.add(group("quickTemplates", UiNode.Kind.FLOW, "", actions));
                    if (pages > 1) quickControls.add(group("quickPages", UiNode.Kind.FLOW, "", List.of(
                            button("quickPrevious", "Zurück", quickPage > 0),
                            button("quickNext", "Weiter", quickPage + 1 < pages))));
                }
                quickControls.add(new UiNode("translationTarget", UiNode.Kind.GRID, "", "", idle, true, false, 0, 100,
                        List.of(), List.of(), List.of(), List.of(
                                UiNode.leaf("translationLabel", UiNode.Kind.LABEL, "Zielsprache", ""),
                                combo("translationLanguage", "Zielsprache", List.of("Deutsch", "Englisch", "Französisch", "Spanisch", "Italienisch"), translationLanguage))));
                children.add(new UiNode("quickDetails", UiNode.Kind.DETAILS, "Schnellaktionen",
                        Boolean.toString(messages.isEmpty()), true, true, false, 0, 100,
                        List.of(), List.of(), List.of(), List.of(group("quickContent", UiNode.Kind.VBOX, "", quickControls))));
            }
            for (int i = 0; i < messages.size(); i++) {
                var message = messages.get(i);
                conversation.add(message("message" + i, message.author(), message.text(),
                        "Du".equals(message.author()) ? "outgoing" : "markdown"));
            }
            for (int index = 0; index < locations.size(); index++) {
                var location = locations.get(index);
                conversation.add(button("source" + index, bounded(location.title(), 120)
                        + " · Position " + location.position(), idle));
            }
            if (review != null) {
                var changes = review.preview();
                for (int i = 0; i < changes.size(); i++) {
                    var change = changes.get(i).getAsJsonObject();
                    conversation.add(UiNode.leaf("accept" + i, UiNode.Kind.CHECK_BOX, bounded(change.get("title").getAsString(), 160)
                            + " · Position " + change.get("start").getAsInt(), "true"));
                    conversation.add(button("previewSource" + i, "Im Dokument anzeigen", true));
                    if (!change.get("before").getAsString().isEmpty())
                        conversation.add(message("before" + i, "Original", change.get("before").getAsString(), "before"));
                    if (!change.get("after").getAsString().isEmpty())
                        conversation.add(message("after" + i, "Vorschlag", change.get("after").getAsString(), "after"));
                    if (change.get("formatChanged").getAsBoolean() || change.get("attributesChanged").getAsBoolean())
                        conversation.add(UiNode.leaf("format" + i, UiNode.Kind.LABEL, "Formatierung oder Dokumenteigenschaften ändern sich.", ""));
                }
            }
            if (confirming) {
                conversation.add(message("confirmation", "Auftrag bestätigen", bounded(input, MAX_INSTRUCTION_LENGTH), "outgoing"));
                var allowed = access();
                var targets = documents.stream().filter(d -> allowed.containsKey(d.reference().id())).toList();
                for (int offset = 0; offset < targets.size(); offset += 24) {
                    var group = targets.subList(offset, Math.min(offset + 24, targets.size()));
                    conversation.add(UiNode.leaf("confirmDocs" + offset, UiNode.Kind.CHAT_MESSAGE, "Freigegebene Dokumente",
                            group.stream().map(d -> bounded(d.title(), 120) + (Boolean.TRUE.equals(allowed.get(d.reference().id()))
                                    ? " · Bearbeiten" : " · Lesen")).collect(java.util.stream.Collectors.joining("\n"))));
                }
            }
            int historyIndex = children.size();
            children.add(group("history", UiNode.Kind.SCROLL, messages.isEmpty() ? "" : "end", List.of(group("messages", UiNode.Kind.VBOX, "", conversation))));
            if (!status.isBlank()) children.add(UiNode.leaf("status", UiNode.Kind.LABEL, bounded(status, 1024), ""));
            if (task != null || !testRequest.isEmpty()) children.add(UiNode.leaf("progress", UiNode.Kind.PROGRESS, "Auftrag läuft", "-1"));
            int inputIndex = -1;
            if (!pendingDeletion.isEmpty()) {
                children.add(UiNode.leaf("deletionQuestion", UiNode.Kind.LABEL,
                        deletionQuestion(), ""));
                children.add(UiNode.leaf("deletionTarget", UiNode.Kind.LABEL,
                        bounded("chat".equals(pendingDeletion) && allChats().containsKey(deletionTarget)
                                ? allChats().get(deletionTarget).title() : deletionTarget, 160), ""));
                children.add(group("deletionActions", UiNode.Kind.FLOW, "", List.of(
                        button("cancelDeletion", "Abbrechen", true), button("confirmDeletion", "Bestätigen", true))));
            } else if (review != null) {
                children.add(group("reviewActions", UiNode.Kind.FLOW, "", List.of(
                        control("approve", UiNode.Kind.PRIMARY_BUTTON, "Übernehmen", "", true),
                        button("discard", "Verwerfen", true))));
            } else if (confirming) {
                children.add(group("confirmationActions", UiNode.Kind.FLOW, "", List.of(
                        control("confirm", UiNode.Kind.PRIMARY_BUTTON, direct ? "Direkt ausführen" : "Analysieren", "", true),
                        button("dismiss", "Abbrechen", true))));
            } else {
                var active = activeDocument();
                {
                    if (active != null) children.add(UiNode.leaf("context", UiNode.Kind.LABEL,
                        bounded(active.title(), 160) + (MARK.equals(scope) && active.selectionStart() >= 0
                                ? " · " + (active.selectionEnd() - active.selectionStart()) + " Zeichen" : ""), ""));
                    List<String> options = List.of(MARK, DOCUMENT, SELECTED, ALL);
                    children.add(new UiNode("scope", UiNode.Kind.COMBO_BOX, "Arbeitsbereich", scope.isEmpty() ? DOCUMENT : scope,
                            idle, true, false, 0, 100, options, List.of(), List.of(), List.of()));
                    if (SELECTED.equals(scope)) {
                        var controls = new ArrayList<UiNode>();
                        int first = documentPage * 16;
                        for (int i = first; i < Math.min(documents.size(), first + 16); i++) {
                            var document = documents.get(i);
                            var role = chosen.get(document.reference().id());
                            controls.add(UiNode.leaf("title" + i, UiNode.Kind.LABEL, bounded(document.title(), 160), ""));
                            controls.add(new UiNode("doc" + i, UiNode.Kind.COMBO_BOX, bounded(document.title(), 160),
                                    role == null ? "Ausgeschlossen" : role ? "Bearbeiten" : "Nur lesen", idle, true, false, 0, 100,
                                    document.readOnly() ? List.of("Ausgeschlossen", "Nur lesen") : List.of("Ausgeschlossen", "Nur lesen", "Bearbeiten"),
                                    List.of(), List.of(), List.of()));
                        }
                        if (documents.size() > 16) controls.add(group("pages", UiNode.Kind.FLOW, "", List.of(
                                button("previousPage", "Zurück", idle && documentPage > 0),
                                UiNode.leaf("pageNumber", UiNode.Kind.LABEL, (documentPage + 1) + " / " + ((documents.size() + 15) / 16), ""),
                                button("nextPage", "Weiter", idle && first + 16 < documents.size()))));
                        children.add(new UiNode("documents", UiNode.Kind.DETAILS, "Dokumente auswählen", "true", true, true, false,
                                0, 100, List.of(), List.of(), List.of(), List.of(group("documentScroll", UiNode.Kind.SCROLL, "",
                                List.of(group("documentList", UiNode.Kind.VBOX, "", controls))))));
                    }
                    if (connected) children.add(control("direct", UiNode.Kind.CHECK_BOX, "Direkt bearbeiten", Boolean.toString(direct), idle));
                }
                inputIndex = children.size();
                children.add(new UiNode("input", UiNode.Kind.COMPOSER,
                        connected ? "Ihre Anweisung …" : "Auftrag vorbereiten …", input, idle, true, false,
                        0, 100, focusInput ? List.of("send", "cancel", "focus", "fill") : List.of("send", "cancel", "fill"),
                        List.of(), List.of(), List.of()));
                focusInput = false;
                if (task != null || !testRequest.isEmpty()) children.add(group("actions", UiNode.Kind.FLOW, "",
                        List.of(button("cancel", "Abbrechen", true))));
                else if (connected) children.add(group("actions", UiNode.Kind.FLOW, "", List.of(
                        control("send", UiNode.Kind.PRIMARY_BUTTON, "Senden", "", idle),
                        button("refresh", "Kontext aktualisieren", idle))));
                else children.add(UiNode.leaf("draftHint", UiNode.Kind.LABEL, "Senden ist möglich, sobald ein Modell verbunden ist.", ""));
            }
            var secondary = new ArrayList<UiNode>();
            if (retryAvailable && idle) secondary.add(button("retry", "Erneut prüfen", true));
            if (!transaction.isEmpty() && idle) secondary.add(button("undo", "Rückgängig", true));
            if (!secondary.isEmpty()) children.add(group("secondary", UiNode.Kind.FLOW, "", secondary));
            var upper = new ArrayList<UiNode>();
            upper.add(scrollRegion("toolbar", children.subList(0, historyIndex), messages.isEmpty() ? 72 : 45));
            upper.add(children.get(historyIndex));
            int end = inputIndex < 0 ? children.size() : inputIndex;
            if (end > historyIndex + 1)
                upper.add(scrollRegion("controls", children.subList(historyIndex + 1, end), 32));
            var top = group("upper", UiNode.Kind.VBOX, "", upper);
            if (inputIndex < 0) return publishRoot(upper);
            var bottom = scrollRegion("composer", children.subList(inputIndex, children.size()), 0);
            var root = new UiNode("root", UiNode.Kind.VERTICAL_SPLIT, "KI-Editor", "", true, true, false, 25, 100,
                    List.of(), List.of(), List.of(), List.of(top, bottom));
            return publishView(root);
        }

        UiNode scrollRegion(String id, List<UiNode> children, int limit) {
            return new UiNode(id, UiNode.Kind.SCROLL, "", "", true, true, false, limit, 100,
                    List.of(limit == 0 ? "fill" : "limit"), List.of(), List.of(),
                    List.of(group(id + "Content", UiNode.Kind.VBOX, "", children)));
        }

        CompletionStage<Void> publishRoot(List<UiNode> children) {
            var root = new UiNode("root", UiNode.Kind.VBOX, "KI-Editor", "", true, true, false, 0, 100,
                    List.of(), List.of(), List.of(), children);
            return publishView(root);
        }

        CompletionStage<Void> publishView(UiNode root) {
            return host.publishUiView(new UiView(origin, VIEW, "KI-Editor", UiView.Dock.RIGHT, true, root, List.of(), List.of()));
        }
    }

    private static UiNode message(String id, String author, String text, String style) {
        return new UiNode(id, UiNode.Kind.CHAT_MESSAGE, author, text, true, true, false, 0, 100,
                List.of(style), List.of(), List.of(), List.of());
    }

    private static UiNode combo(String id, String label, List<String> options, String selected) {
        return new UiNode(id, UiNode.Kind.COMBO_BOX, label, options.contains(selected) ? selected : "",
                true, true, false, 0, 100, options, List.of(), List.of(), List.of());
    }

    private static UiNode group(String id, UiNode.Kind kind, String value, List<UiNode> children) {
        return new UiNode(id, kind, "", value, true, true, false, 0, 100, List.of(), List.of(), List.of(), children);
    }

    private static UiNode control(String id, UiNode.Kind kind, String label, String value, boolean enabled) {
        return new UiNode(id, kind, label, value, enabled, true, false, 0, 100,
                List.of(), List.of(), List.of(), List.of());
    }

    private static String templateId(String name) {
        return "quickTemplate." + UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static UiNode iconButton(String id, String label, String icon, boolean enabled) {
        return new UiNode(id, UiNode.Kind.ICON_BUTTON, label, "", enabled, true, false, 0, 100,
                List.of(icon), List.of(), List.of(), List.of());
    }

    private static UiNode button(String id, String label, boolean enabled) {
        return control(id, UiNode.Kind.BUTTON, label, "", enabled);
    }

    private static String bounded(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end);
    }

}
