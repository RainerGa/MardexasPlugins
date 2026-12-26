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
    private PluginContextV2 host;
    private boolean storageAllowed;
    private boolean dialogsAllowed;
    private boolean libraryUnavailable;
    private String plainOutputGeneration = "";
    private AssistantLibrary.Data library = AssistantLibrary.empty();

    @Override public CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities capabilities) {
        host = context;
        storageAllowed = capabilities != null && capabilities.supports("settings");
        dialogsAllowed = capabilities != null && capabilities.supports("ui.dialogs");
        return done();
    }

    @Override public PluginContributions contributions() {
        var commands = new ArrayList<PluginContributions.Command>();
        commands.add(new PluginContributions.Command("chat", "KI-Editor öffnen",
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.PALETTE)));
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
        var chat = chats.computeIfAbsent(command.documentId(), Chat::new);
        return host.httpConfigurationDetails(command.documentId()).thenCompose(configuration -> {
            chat.setConfiguration(configuration);
            if (QUICK.containsKey(command.id()) && chat.task == null && chat.review == null && !chat.confirming && chat.pendingDeletion.isEmpty() && chat.testRequest.isEmpty()) {
                chat.scope = "";
                chat.chosen.clear();
            }
            if (!chat.model.isEmpty() && chat.messages.isEmpty() && chat.task == null) chat.status = "Bereit.";
            return chat.refreshDocuments().thenCompose(_ -> loadLibrary()).thenCompose(_ -> {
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
        // After a runner restart, a previously displayed action can refer to expired approvals.
        var restored = new Chat(event.documentId());
        restored.input = event.values().getOrDefault("input", "");
        restored.append("System", "Der Plugin-Prozess wurde erneuert. Gespeicherte Gespräche können im Verlauf geöffnet werden. "
                + "Bitte prüfe den Arbeitsbereich und sende deinen Auftrag erneut.");
        chats.put(event.documentId(), restored);
        return host.httpConfigurationDetails(event.documentId()).thenCompose(configuration -> {
            restored.setConfiguration(configuration);
            return restored.refreshDocuments().thenCompose(_ -> loadLibrary()).thenCompose(_ -> restored.render());
        });
    }

    @Override public CompletionStage<Void> onHttpResult(PluginExternalServices.AsyncHttpResult result) {
        var chat = chats.get(result.documentId());
        return chat == null ? done() : chat.receive(result);
    }

    @Override public void close() {
        chats.clear();
        sessionChats.clear();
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
        int chatPage;
        String templateName = "";
        String translationLanguage = "Deutsch";
        final List<AssistantLibrary.Message> messages = new ArrayList<>();
        String chatId = UUID.randomUUID().toString();
        String conversationName = "";
        String selectedChat = "";
        String selectedTemplate = "";
        String libraryFilter = "";
        boolean showLibrary;
        List<WorkspaceAutomation.OpenDocument> documents = List.of();
        String scope = "";
        Map<String, Boolean> chosen = new LinkedHashMap<>();
        int documentPage;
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

        Chat(String origin) { this.origin = origin; }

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

        void addQuick(String id) {
            String prompt = "translate".equals(id) ? translationPrompt(translationLanguage) : QUICK.get(id);
            String next = input.isBlank() ? prompt : input + "\n\n" + prompt;
            if (next.length() <= MAX_INSTRUCTION_LENGTH) input = next;
            else status = "Die Eingabe ist zu lang. Kürzen Sie den vorhandenen Auftrag, um die Schnellaktion hinzuzufügen.";
        }

        CompletionStage<Void> refreshDocuments() {
            return host.automateWorkspace(new WorkspaceAutomation.Request(origin, WorkspaceAutomation.Operation.LIST,
                    null, 0, 0, List.of(), List.of(), "")).thenAccept(result -> {
                documents = result.documents();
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
                case "library" -> {
                    showLibrary = !showLibrary;
                    yield showLibrary ? loadLibrary().thenCompose(_ -> render()) : render();
                }
                case "libraryFilter" -> { chatPage = 0; templatePage = 0; yield render(); }
                case "chatPrevious" -> { chatPage = Math.max(0, chatPage - 1); yield render(); }
                case "chatNext" -> { chatPage++; yield render(); }
                case "templatePrevious" -> { templatePage = Math.max(0, templatePage - 1); yield render(); }
                case "templateNext" -> { templatePage++; yield render(); }
                case "previousPage" -> { documentPage = Math.max(0, documentPage - 1); yield render(); }
                case "nextPage" -> { documentPage = Math.min(documentPage + 1, Math.max(0, (documents.size() - 1) / 16)); yield render(); }
                case "openChat" -> openConversation();
                case "saveChat" -> saveConversation();
                case "removeChat" -> confirmDeletion("chat", chosenChatId());
                case "saveTemplate" -> saveTemplate();
                case "translateSelected" -> {
                    if (task == null && review == null && !confirming && pendingDeletion.isEmpty() && testRequest.isEmpty() && !translationLanguage.isBlank()) addQuick("translate");
                    yield render();
                }
                case "useTemplate" -> {
                    var template = library.templates().get(selectedTemplate);
                    if (template != null) input = input.isBlank() ? template : input + "\n" + template;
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
                default -> done();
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
            while (sessionChats.size() > 32) sessionChats.remove(sessionChats.keySet().iterator().next());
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
                choices.put(label, id);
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
            showLibrary = false;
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
            pendingDeletion = type;
            deletionTarget = target;
            pendingTemplateOriginal = library.templates().get(target);
            pendingConversationOriginal = library.conversations().get(target);
            if (!dialogsAllowed) return render();
            String title = "overwriteTemplate".equals(type) ? "Vorlage überschreiben?" : "Eintrag wirklich löschen?";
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
                return updateLibrary(data -> {
                    checkTemplate(data, target, expectedTemplate);
                    if ("template".equals(type)) data.templates().remove(target);
                    else data.templates().put(target, replacement);
                });
            }
            return render();
        }

        CompletionStage<Void> saveTemplate() {
            if (!storageAllowed || libraryUnavailable || input.isBlank()) return done();
            String template = input.strip();
            String name = templateName.isBlank() ? bounded(template.replaceAll("\\s+", " "), 65) : bounded(templateName.strip(), 100);
            if (library.templates().containsKey(name) && !library.templates().get(name).equals(template))
                { pendingTemplate = template; return confirmDeletion("overwriteTemplate", name); }
            String expected = library.templates().get(name);
            return updateLibrary(data -> {
                checkTemplate(data, name, expected);
                data.templates().put(name, template);
            });
        }

        void checkTemplate(AssistantLibrary.Data data, String name, String expected) {
            if (!java.util.Objects.equals(data.templates().get(name), expected))
                throw new IllegalStateException("Vorlage wurde zwischenzeitlich geändert. Bitte Verlauf erneut öffnen.");
        }

        CompletionStage<Void> updateLibrary(java.util.function.Consumer<AssistantLibrary.Data> change) {
            return updateLibrary(change, () -> {});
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
                        if (current.hasProposal()) review = current;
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
            var children = new ArrayList<UiNode>();
            boolean idle = task == null && review == null && !confirming && testRequest.isEmpty() && pendingDeletion.isEmpty();
            boolean connected = !model.isEmpty();
            var header = new ArrayList<UiNode>();
            header.add(UiNode.leaf("model", UiNode.Kind.BADGE, connected ? "Modell · " + bounded(model, 80) : "Kein Modell verbunden", ""));
            header.add(new UiNode("configure", UiNode.Kind.NETWORK_BUTTON, connected ? "Modelleinstellungen" : "Modell verbinden",
                    "", idle, true, false, 0, 100, connected ? List.of() : List.of("primary"),
                    List.of(), List.of(), List.of()));
            if (connected) {
                header.add(new UiNode("translationTarget", UiNode.Kind.GRID, "", "", idle, true, false, 0, 100,
                        List.of(), List.of(), List.of(), List.of(
                                UiNode.leaf("translationLabel", UiNode.Kind.LABEL, "Zielsprache", ""),
                                combo("translationLanguage", "Zielsprache", List.of("Deutsch", "Englisch", "Französisch", "Spanisch", "Italienisch"), translationLanguage))));
            }
            children.add(group("header", UiNode.Kind.FLOW, "", header));
            if (connected || !allChats().isEmpty() || !library.templates().isEmpty()) {
                var tools = new ArrayList<UiNode>();
                tools.add(button("clear", "Neuer Chat", idle));
                tools.add(button("library", "Verlauf und Vorlagen", idle));
                if (connected) tools.add(button("test", "Verbindung testen", idle));
                children.add(group("chatTools", UiNode.Kind.FLOW, "", tools));
            }
            var conversation = new ArrayList<UiNode>();
            if (showLibrary && idle) {
                if (libraryUnavailable) conversation.add(UiNode.leaf("storageError", UiNode.Kind.LABEL,
                        "Lokaler Speicher konnte nicht geladen werden. Bitte Berechtigungen prüfen.", ""));
                else if (!storageAllowed) conversation.add(UiNode.leaf("storageInfo", UiNode.Kind.LABEL,
                        "Gespräche bleiben in dieser Sitzung. Lokales Speichern benötigt die optionale Speicherfreigabe.", ""));
                conversation.add(UiNode.leaf("libraryTitle", UiNode.Kind.LABEL, "Gespräche", ""));
                if (storageAllowed && !libraryUnavailable) conversation.add(UiNode.leaf("sessionLifetime", UiNode.Kind.LABEL,
                        "Ungespeicherte Gespräche verfallen bei Erneuerung des Plugin-Prozesses.", ""));
                conversation.add(UiNode.leaf("libraryFilter", UiNode.Kind.TEXT_FIELD, "Gespräche suchen", libraryFilter));
                var names = chatChoices().keySet().stream()
                        .filter(name -> name.toLowerCase(java.util.Locale.ROOT).contains(libraryFilter.toLowerCase(java.util.Locale.ROOT)))
                        .toList();
                chatPage = Math.min(chatPage, Math.max(0, (names.size() - 1) / 40));
                int totalChats = names.size();
                names = names.subList(chatPage * 40, Math.min(totalChats, (chatPage + 1) * 40));
                if (!names.contains(selectedChat)) selectedChat = names.isEmpty() ? "" : names.getFirst();
                conversation.add(combo("chooseChat", "Gespräch", names, selectedChat));
                if (totalChats > 40) conversation.add(group("chatPages", UiNode.Kind.FLOW, "", List.of(
                        button("chatPrevious", "Zurück", chatPage > 0), button("chatNext", "Weiter", (chatPage + 1) * 40 < totalChats))));
                conversation.add(UiNode.leaf("conversationName", UiNode.Kind.TEXT_FIELD, "Name des aktuellen Gesprächs", conversationName));
                conversation.add(group("chatActions", UiNode.Kind.FLOW, "", List.of(
                        button("openChat", "Öffnen", !names.isEmpty()), button("removeChat", "Löschen", !names.isEmpty()),
                        button("saveChat", "Aktuellen Chat lokal speichern", storageAllowed && !libraryUnavailable && !messages.isEmpty()))));
                var templates = library.templates().keySet().stream()
                        .filter(name -> name.toLowerCase(java.util.Locale.ROOT).contains(libraryFilter.toLowerCase(java.util.Locale.ROOT))).toList();
                templatePage = Math.min(templatePage, Math.max(0, (templates.size() - 1) / 40));
                int totalTemplates = templates.size();
                templates = templates.subList(templatePage * 40, Math.min(totalTemplates, (templatePage + 1) * 40));
                conversation.add(UiNode.leaf("templatesTitle", UiNode.Kind.LABEL, "Auftragsvorlagen", ""));
                if (!templates.contains(selectedTemplate)) selectedTemplate = templates.isEmpty() ? "" : templates.getFirst();
                conversation.add(combo("chooseTemplate", "Vorlage", templates, selectedTemplate));
                if (totalTemplates > 40) conversation.add(group("templatePages", UiNode.Kind.FLOW, "", List.of(
                        button("templatePrevious", "Zurück", templatePage > 0), button("templateNext", "Weiter", (templatePage + 1) * 40 < totalTemplates))));
                conversation.add(UiNode.leaf("templateName", UiNode.Kind.TEXT_FIELD, "Vorlagenname", templateName));
                conversation.add(group("templateActions", UiNode.Kind.FLOW, "", List.of(
                        button("useTemplate", "Verwenden", !templates.isEmpty()),
                        button("removeTemplate", "Löschen", storageAllowed && !libraryUnavailable && !templates.isEmpty()),
                        button("saveTemplate", "Eingabe als Vorlage speichern", storageAllowed && !libraryUnavailable))));
            }
            if (model.isEmpty()) {
                conversation.add(message("welcome", "Willkommen im KI-Editor",
                        "Verbinden Sie ein lokales oder externes Modell für die Bearbeitung Ihrer Dokumente.\n\n"
                        + "1. **Modell verbinden** und ein Profil einrichten.\n"
                        + "2. Die Verbindung prüfen.\n"
                        + "3. Arbeitsbereich wählen und einen Auftrag eingeben.\n\n"
                        + "Änderungsvorschläge können Sie vor der Übernahme prüfen.", "markdown"));
            } else {
                if (messages.isEmpty()) conversation.add(UiNode.leaf("welcome", UiNode.Kind.HEADING,
                        "Wie kann ich Ihnen helfen?", "Wählen Sie eine Schnellaktion oder formulieren Sie einen eigenen Auftrag."));
                var quick = group("quickActions", UiNode.Kind.CARD_GRID, "", List.of(
                        actionCard("improve", "Text verbessern", "Klarer, präziser und stilistisch stimmig.", "menu.writingAssist", idle),
                        actionCard("proofread", "Rechtschreibung prüfen", "Grammatik, Schreibweise und Zeichensetzung.", "edit.uniqueLines", idle),
                        actionCard("summarize", "Zusammenfassen", "Kernaussagen und offene Punkte auf einen Blick.", "menu.bulletList", idle),
                        actionCard("structure", "Dokumentstruktur prüfen", "Gliederung, Logik und Leserführung analysieren.", "menu.documentStructure", idle),
                        actionCard("shorten", "Kürzer formulieren", "Auf das Wesentliche konzentrieren.", "menu.outdent", idle),
                        actionCard("expand", "Ausführlicher formulieren", "Zusammenhänge verständlicher erläutern.", "menu.indent", idle),
                        actionCard("translateSelected", "Übersetzen", "Sinngenau mit konsistenter Fachterminologie.", "menu.language", idle)));
                if (messages.isEmpty()) {
                    conversation.add(quick);
                } else if (idle) {
                    conversation.add(new UiNode("quickDetails", UiNode.Kind.DETAILS, "Schnellaktionen", "false",
                            true, true, false, 0, 100, List.of(), List.of(), List.of(), List.of(quick)));
                }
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
            children.add(group("history", UiNode.Kind.SCROLL, messages.isEmpty() ? "" : "end", List.of(group("messages", UiNode.Kind.VBOX, "", conversation))));
            if (!status.isBlank()) children.add(UiNode.leaf("status", UiNode.Kind.LABEL, bounded(status, 1024), ""));
            if (task != null || !testRequest.isEmpty()) children.add(UiNode.leaf("progress", UiNode.Kind.PROGRESS, "Auftrag läuft", "-1"));
            if (!pendingDeletion.isEmpty()) {
                children.add(UiNode.leaf("deletionQuestion", UiNode.Kind.LABEL,
                        ("overwriteTemplate".equals(pendingDeletion) ? "Vorlage überschreiben?" : "Eintrag wirklich löschen?"), ""));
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
                if (!model.isEmpty()) {
                    if (active != null) children.add(UiNode.leaf("context", UiNode.Kind.LABEL,
                        bounded(active.title(), 160) + (MARK.equals(scope) && active.selectionStart() >= 0
                                ? " · " + (active.selectionEnd() - active.selectionStart()) + " Zeichen" : ""), ""));
                    children.add(UiNode.leaf("scopeLabel", UiNode.Kind.LABEL, "Arbeitsbereich", ""));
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
                    children.add(control("direct", UiNode.Kind.CHECK_BOX, "Direkt bearbeiten (Bestätigung je Auftrag)", Boolean.toString(direct), idle));
                }
                children.add(new UiNode("input", UiNode.Kind.COMPOSER,
                        connected ? "Ihre Anweisung …" : "Auftrag vorbereiten …", input, idle, true, false,
                        0, 100, List.of("send", "cancel"), List.of(), List.of(), List.of()));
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
            var root = new UiNode("root", UiNode.Kind.VBOX, "KI-Editor", "", true, true, false, 0, 100,
                    List.of(), List.of(), List.of(), children);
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

    private static UiNode actionCard(String id, String label, String description, String icon, boolean enabled) {
        return new UiNode(id, UiNode.Kind.ACTION_CARD, label, description, enabled, true, false, 0, 100,
                List.of(icon, "send"), List.of(), List.of(), List.of());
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
