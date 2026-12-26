package de.mardexas.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.TextEdit;
import de.richmarkdown.plugins.WorkspaceAutomation;
import de.richmarkdown.plugins.WorkspaceNative;
import de.richmarkdown.plugins.WorkspaceAutomation.Change;
import de.richmarkdown.plugins.WorkspaceAutomation.HeadingChange;
import de.richmarkdown.plugins.WorkspaceAutomation.OpenDocument;
import de.richmarkdown.plugins.WorkspaceAutomation.Operation;
import de.richmarkdown.plugins.WorkspaceAutomation.Reference;
import de.richmarkdown.plugins.WorkspaceAutomation.Request;
import de.richmarkdown.plugins.WorkspaceAutomation.Result;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** One revision-bound conversation. Tool results stay in memory and only requested data is sent. */
final class AssistantTask {
    record Location(Reference document, int position, String title) { }
    record Outcome(boolean finished, String message, String transaction, List<Location> locations) {
        static Outcome tool(JsonObject value) { return new Outcome(false, ModelProtocol.JSON.toJson(value), "", List.of()); }
        static Outcome answer(String value, List<Location> locations) { return new Outcome(true, value, "", locations); }
    }
    private record Range(int start, int end) {
        boolean covers(int from, int to) { return start <= from && end >= to; }
    }
    private record ReadRange(String alias, OpenDocument document, int start, int end) { }

    private final PluginContextV2 host;
    private final String origin;
    private final boolean restrictSelection;
    private final Map<String, Boolean> access;
    private final OpenDocument selection;
    private final boolean direct;
    private List<Change> proposed = List.of();
    private Request proposedCommand;
    private String proposedMessage = "";
    private com.google.gson.JsonArray preview = new com.google.gson.JsonArray();
    private final Map<String,OpenDocument> documents = new LinkedHashMap<>();
    private final Map<String,List<Range>> observed = new LinkedHashMap<>();
    private final Map<String,String> rangeCache = new LinkedHashMap<>();
    private final LinkedHashSet<Reference> sources = new LinkedHashSet<>();
    final String model;
    final long startedAt = System.nanoTime();
    final List<ModelProtocol.Message> messages = new ArrayList<>();
    int steps;
    int readUnits;
    long promptTokens;
    long completionTokens;
    int measuredCalls;
    int malformedReplies;
    boolean structuredOutput = true;
    String pendingRequest = "";
    String generation = "";
    String lastAction = "";
    int repeatedActions;

    AssistantTask(PluginContextV2 host, String origin, boolean restrictSelection, String model) {
        this(host, origin, restrictSelection, model, null, null, true);
    }

    AssistantTask(PluginContextV2 host, String origin, boolean restrictSelection, String model,
            Map<String, Boolean> access, OpenDocument selection, boolean direct) {
        this.host = host;
        this.origin = origin;
        this.restrictSelection = restrictSelection;
        this.model = model;
        this.access = access == null ? null : Map.copyOf(access);
        this.selection = selection;
        this.direct = direct;
    }

    CompletionStage<Void> initialize(String instruction, String previousContext) {
        return request(Operation.LIST, null, 0, 0, List.of(), List.of(), "", "").thenCompose(result ->
                initialize(instruction, previousContext, result.documents()));
    }

    CompletionStage<Void> initialize(String instruction, String previousContext, List<OpenDocument> snapshot) {
        var metadata = new JsonArray();
        int number = 0;
        for (var document : snapshot) {
            if (access != null && !access.containsKey(document.reference().id())) continue;
            if (selection != null && (!selection.reference().equals(document.reference())
                    || selection.selectionStart() != document.selectionStart()
                    || selection.selectionEnd() != document.selectionEnd()))
                throw new IllegalStateException("Die Markierung wurde geändert. Bitte den Arbeitsbereich erneut auswählen.");
            String alias = "D" + ++number;
            documents.put(alias, document);
            var value = new JsonObject();
            value.addProperty("doc", alias);
            value.addProperty("title", document.title());
            value.addProperty("length", document.length());
            value.addProperty("active", document.active());
            value.addProperty("readOnly", document.readOnly() || !writable(document));
            value.addProperty("selectionStart", document.selectionStart());
            value.addProperty("selectionEnd", document.selectionEnd());
            metadata.add(value);
        }
        if (access != null && documents.size() != access.size())
            throw new IllegalStateException("Ein ausgewähltes Dokument wurde geschlossen.");
        messages.add(new ModelProtocol.Message("system", ModelProtocol.SYSTEM));
        var context = new JsonObject();
        context.addProperty("instruction", instruction);
        context.addProperty("restrictSelection", restrictSelection);
        if (!previousContext.isBlank()) context.addProperty("previousChat", previousContext);
        context.add("openDocuments", metadata);
        messages.add(new ModelProtocol.Message("user", ModelProtocol.JSON.toJson(context)));
        return CompletableFuture.completedFuture(null);
    }

    CompletionStage<Outcome> act(JsonObject action) {
        String kind = ModelProtocol.string(action, "action", 32);
        if (!Set.of("answer", "apply", "command", "checkpoint").contains(kind)) {
            String canonical = ModelProtocol.JSON.toJson(action);
            if (canonical.equals(lastAction)) {
                if (++repeatedActions >= 2) throw new IllegalStateException("Modell wiederholt dieselbe Aktion. Bitte Auftrag eingrenzen.");
            } else repeatedActions = 0;
            lastAction = canonical;
        } else {
            lastAction = "";
            repeatedActions = 0;
        }
        return switch (kind) {
            case "read" -> read(action);
            case "search" -> search(action);
            case "structure" -> structure(action);
            case "commands" -> commands(action);
            case "inspect" -> inspect(action);
            case "schema" -> CompletableFuture.completedFuture(Outcome.tool(ModelProtocol.nativeSchema(ModelProtocol.string(action, "kind", 32))));
            case "command" -> command(action);
            case "apply" -> apply(action);
            case "answer" -> answer(action);
            case "checkpoint" -> checkpoint(action);
            default -> throw new IllegalArgumentException("Unbekannte Modellaktion.");
        };
    }

    private CompletionStage<Outcome> read(JsonObject action) {
        var ranges = ModelProtocol.array(action, "ranges", 8);
        var requested = new ArrayList<ReadRange>();
        for (var element : ranges) {
            var range = element.getAsJsonObject();
            String alias = ModelProtocol.string(range, "doc", 16);
            var document = document(alias);
            int start = ModelProtocol.integer(range, "start");
            int end = range.has("end") ? Math.min(ModelProtocol.integer(range, "end"), document.length()) : document.length();
            if (start > end || end - start > ModelProtocol.MAX_RANGE_UNITS || access != null && !allowedRange(document).covers(start, end))
                throw new IllegalArgumentException("Invalid read range for " + alias + ": length " + document.length()
                        + ", maximum range " + ModelProtocol.MAX_RANGE_UNITS + ".");
            requested.add(new ReadRange(alias, document, start, end));
        }
        var results = new JsonArray();
        // Both the action and the result are serialized again inside the next request.
        int available = ModelProtocol.MAX_REQUEST_BYTES - ModelProtocol.requestBytes(model, messages, structuredOutput)
                - 2 * ModelProtocol.JSON.toJson(action).getBytes(java.nio.charset.StandardCharsets.UTF_8).length - 2048;
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (var range : requested) {
            chain = chain.thenCompose(_ -> {
                int remaining = available
                        - 2 * ModelProtocol.JSON.toJson(results).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                int length = Math.min(range.end() - range.start(), Math.min(Math.max(0, remaining / 12),
                        ModelProtocol.MAX_READ_UNITS - readUnits));
                if (length == 0 && range.end() > range.start()) {
                    var partial = coordinates(range.alias(), range.start(), range.start());
                    partial.addProperty("message", "Context budget: checkpoint before reading more text.");
                    results.add(partial);
                    return CompletableFuture.completedFuture(null);
                }
                int end = range.start() + length;
                return readOne(range.alias(), range.document(), range.start(), end).thenAccept(value -> {
                    if (end < range.end()) value.addProperty("message", "Partial range. Checkpoint before continuing at " + end);
                    results.add(value);
                });
            });
        }
        return chain.thenApply(_ -> {
            var tool = new JsonObject();
            tool.add("ranges", results);
            return Outcome.tool(tool);
        });
    }

    private CompletionStage<JsonObject> readOne(String alias, OpenDocument document, int start, int end) {
        String key = alias + ":" + start + ":" + end;
        String existing = rangeCache.get(key);
        if (existing != null) {
            var value = coordinates(alias, start, end);
            value.addProperty("cached", true);
            value.addProperty("message", "The text of this exact range is already in an earlier tool response.");
            return CompletableFuture.completedFuture(value);
        }
        if (readUnits + end - start > ModelProtocol.MAX_READ_UNITS)
            throw new IllegalArgumentException("Textbudget erreicht. Bitte mit den gelesenen Ausschnitten arbeiten.");
        return request(Operation.READ_RANGE, document.reference(), start, end, List.of(), List.of(), "", "")
                .thenApply(result -> {
                    var slice = result.slice();
                    if (slice == null || !slice.documentId().equals(document.reference().id())
                            || slice.revision() != document.reference().revision() || slice.start() != start
                            || slice.text().length() != end - start) throw new IllegalStateException("Ungültiger Textausschnitt.");
                    readUnits += slice.text().length();
                    rangeCache.put(key, slice.text());
                    observed.computeIfAbsent(alias, _ -> new ArrayList<>()).add(new Range(start, end));
                    sources.add(document.reference());
                    var value = coordinates(alias, start, end);
                    value.addProperty("text", slice.text());
                    return value;
                });
    }

    private CompletionStage<Outcome> search(JsonObject action) {
        String alias = ModelProtocol.string(action, "doc", 16);
        OpenDocument document = document(alias);
        String query = ModelProtocol.string(action, "query", 512);
        int start = ModelProtocol.integer(action, "start");
        if (access != null && !allowedRange(document).covers(start, start))
            throw new IllegalArgumentException("Suche außerhalb des Arbeitsbereichs.");
        return request(Operation.SEARCH, document.reference(), start, 32, List.of(), List.of(), "", query)
                .thenApply(result -> {
                    sources.add(document.reference());
                    var value = new JsonObject();
                    value.addProperty("doc", alias);
                    value.add("matches", ModelProtocol.JSON.toJsonTree(result.matches().stream()
                            .filter(match -> access == null || allowedRange(document).covers(match.start(), match.end())).toList()));
                    return Outcome.tool(value);
                });
    }

    private CompletionStage<Outcome> structure(JsonObject action) {
        String alias = ModelProtocol.string(action, "doc", 16);
        OpenDocument document = document(alias);
        int start = ModelProtocol.integer(action, "start");
        if (access != null && !allowedRange(document).covers(start, start))
            throw new IllegalArgumentException("Struktur außerhalb des Arbeitsbereichs.");
        return request(Operation.STRUCTURE, document.reference(), start, 128, List.of(), List.of(), "", "")
                .thenApply(result -> {
                    sources.add(document.reference());
                    var page = result.structure();
                    var paragraphs = new JsonArray();
                    for (var paragraph : page.paragraphs()) {
                        if (access != null && !allowedRange(document).covers(paragraph.start(), paragraph.end())) continue;
                        var entry = coordinates(alias, paragraph.start(), paragraph.end());
                        if (paragraph.headingLevel() > 0) entry.addProperty("heading", paragraph.headingLevel());
                        if (paragraph.codeBlock()) entry.addProperty("code", true);
                        if (paragraph.tableRows() > 0) entry.addProperty("table", true);
                        paragraphs.add(entry);
                    }
                    var value = new JsonObject();
                    value.addProperty("doc", alias);
                    value.add("paragraphs", paragraphs);
                    value.addProperty("nextStart", Math.min(page.nextStart(), allowedRange(document).end()));
                    value.addProperty("hasMore", page.hasMore() && page.nextStart() < allowedRange(document).end());
                    return Outcome.tool(value);
                });
    }

    private CompletionStage<Outcome> inspect(JsonObject action) {
        String alias = ModelProtocol.string(action, "doc", 16);
        var document = document(alias);
        var kind = WorkspaceNative.Inspection.valueOf(ModelProtocol.string(action, "kind", 32));
        int start = action.has("start") ? ModelProtocol.integer(action, "start") : 0;
        int end = action.has("end") ? ModelProtocol.integer(action, "end") : start;
        if (access != null && selection != null)
            throw new IllegalArgumentException("Native Detailabfragen benötigen einen ausdrücklich freigegebenen Dokumentbereich.");
        if (end < start || end > document.length()) throw new IllegalArgumentException("Ungültiger Inspektionsbereich.");
        return request(Operation.INSPECT, document.reference(), start, end, List.of(), List.of(), "", kind.name())
                .thenApply(result -> {
                    var data = result.detail();
                    if (data == null) throw new IllegalStateException("Keine Inspektionsdaten.");
                    int length = data.toString().length();
                    if (length > 24_000 || readUnits + length > ModelProtocol.MAX_READ_UNITS)
                        throw new IllegalArgumentException("Kontextbudget der Inspektion erreicht. Bitte gezielter arbeiten.");
                    readUnits += length;
                    sources.add(document.reference());
                    var value = new JsonObject();
                    value.addProperty("doc", alias);
                    value.addProperty("kind", kind.name());
                    value.add("data", data);
                    return Outcome.tool(value);
                });
    }

    private CompletionStage<Outcome> commands(JsonObject action) {
        String alias = ModelProtocol.string(action, "doc", 16);
        OpenDocument document = document(alias);
        return request(Operation.COMMANDS, document.reference(), 0, 0, List.of(), List.of(), "", "")
                .thenApply(result -> {
                    var value = new JsonObject();
                    value.addProperty("doc", alias);
                    value.add("commands", ModelProtocol.JSON.toJsonTree(result.commands().stream()
                            .filter(WorkspaceAutomation.Command::enabled).filter(command -> access == null || scopedCommand(command.id())).toList()));
                    return Outcome.tool(value);
                });
    }

    private static boolean scopedCommand(String id) {
        return !id.startsWith("plugin.") && !id.startsWith("menu.recentFiles.")
                && !Set.of("menu.quit", "menu.closeAll", "menu.open", "menu.openReadOnly", "menu.new", "menu.newFromTemplate",
                "tabs.new", "tabs.next", "tabs.previous", "tabs.reopenClosed", "tabs.sideBySide", "tabs.closeSideView",
                "library.newFromTemplate", "search.folder", "navigation.back", "navigation.forward", "links.checkWeb",
                "menu.file.compareWith", "insert.manageSnippets", "insert.manageTemplates").contains(id);
    }

    private CompletionStage<Outcome> command(JsonObject action) {
        OpenDocument document = document(ModelProtocol.string(action, "doc", 16));
        if (access != null && (!writable(document) || selection != null))
            throw new IllegalArgumentException("Für diesen Editorbefehl muss das gesamte Zieldokument zur Bearbeitung freigegeben sein.");
        String id = ModelProtocol.string(action, "id", 512);
        if (access != null && !scopedCommand(id)) throw new IllegalArgumentException("Befehl überschreitet den freigegebenen Dokumentbereich.");
        Range allowed = allowedRange(document);
        boolean hasSelection = restrictSelection && document.active() && document.selectionStart() >= 0;
        if (action.has("start") != action.has("end"))
            throw new IllegalArgumentException("Befehlsbereich benötigt Start und Ende.");
        int start = hasSelection ? allowed.start() : 0;
        int end = hasSelection ? allowed.end() : 0;
        if (action.has("start")) {
            start = ModelProtocol.integer(action, "start");
            end = ModelProtocol.integer(action, "end");
        }
        if (start > end || (hasSelection || end != 0) && !allowed.covers(start, end))
            throw new IllegalArgumentException("Befehl außerhalb der gewählten Bereiche.");
        String argument = action.has("argument") ? ModelProtocol.string(action, "argument", 512) : "";
        var request = new Request(origin, Operation.COMMAND, document.reference(), start, end,
                List.copyOf(sources), List.of(), "", id, argument);
        if (access != null) {
            proposedCommand = request;
            proposedMessage = "Editorbefehl ausführen: " + id + " · " + document.title();
            return CompletableFuture.completedFuture(Outcome.answer(proposedMessage, List.of()));
        }
        return host.automateWorkspace(request).thenApply(_ ->
                Outcome.answer("Editorbefehl angefordert: " + id + ". Eventuelle Dialoge bitte bestätigen.", List.of()));
    }

    private CompletionStage<Outcome> apply(JsonObject action) {
        var changes = new ArrayList<Change>();
        for (var element : ModelProtocol.array(action, "changes", 32)) {
            var change = element.getAsJsonObject();
            String alias = ModelProtocol.string(change, "doc", 16);
            OpenDocument document = document(alias);
            if (document.readOnly() || !writable(document)) throw new IllegalArgumentException("Dokument ist schreibgeschützt.");
            Range allowed = allowedRange(document);
            int kinds = (change.has("heading") ? 1 : 0) + (change.has("edits") ? 1 : 0)
                    + (change.has("literal") ? 1 : 0) + (change.has("paragraphs") ? 1 : 0) + (change.has("native") ? 1 : 0);
            if (kinds != 1) throw new IllegalArgumentException("Genau eine Änderungsart je Dokument erforderlich.");
            if (change.has("native")) {
                var nativeEdit = change.getAsJsonObject("native");
                var kind = WorkspaceNative.Kind.valueOf(ModelProtocol.string(nativeEdit, "kind", 32));
                var payload = nativeEdit.getAsJsonObject("payload");
                changes.add(new Change(document.reference(), List.of(), List.of(), null, null,
                        new WorkspaceNative.Edit(kind, payload, allowed.start(), allowed.end())));
            } else if (change.has("literal")) {
                var literal = change.getAsJsonObject("literal");
                changes.add(new Change(document.reference(), List.of(), List.of(), null,
                        new WorkspaceAutomation.LiteralChange(ModelProtocol.string(literal, "find", 512),
                                ModelProtocol.string(literal, "replacement", 8192), allowed.start(), allowed.end())));
            } else if (change.has("paragraphs")) {
                var spans = new ArrayList<de.richmarkdown.plugins.DocumentParagraphFormatting.Span>();
                for (var item : ModelProtocol.array(change, "paragraphs", 1000)) {
                    var paragraph = item.getAsJsonObject();
                    int start = ModelProtocol.integer(paragraph, "start"), end = ModelProtocol.integer(paragraph, "end");
                    if (!allowed.covers(start, end)) throw new IllegalArgumentException("Absatz außerhalb der gewählten Bereiche.");
                    var style = ModelProtocol.JSON.fromJson(paragraph.get("style"), de.richmarkdown.plugins.DocumentParagraphFormatting.Style.class);
                    spans.add(new de.richmarkdown.plugins.DocumentParagraphFormatting.Span(start, end, style));
                }
                changes.add(new Change(document.reference(), List.of(), spans));
            } else if (change.has("heading")) {
                var heading = change.getAsJsonObject("heading");
                changes.add(new Change(document.reference(), List.of(), List.of(),
                        new HeadingChange(ModelProtocol.integer(heading, "from"), ModelProtocol.integer(heading, "to"),
                                allowed.start(), allowed.end())));
            } else if (change.has("edits")) {
                var edits = new ArrayList<TextEdit>();
                for (var item : ModelProtocol.array(change, "edits", 1000)) {
                    var edit = item.getAsJsonObject();
                    int start = ModelProtocol.integer(edit, "start");
                    int end = ModelProtocol.integer(edit, "end");
                    if (end < start || !allowed.covers(start, end) || !observed(alias, start, end))
                        throw new IllegalArgumentException("Änderung liegt außerhalb der gelesenen oder gewählten Bereiche.");
                    edits.add(new TextEdit(start, end, ModelProtocol.string(edit, "text", 32_000)));
                }
                changes.add(new Change(document.reference(), edits, List.of()));
            } else throw new IllegalArgumentException("Genau eine Änderungsart je Dokument erforderlich.");
        }
        String message = ModelProtocol.string(action, "message", 8000);
        if (!direct) {
            return request(Operation.PREVIEW, null, 0, 0, List.copyOf(sources), changes, "", "")
                    .thenApply(result -> {
                        preview = result.detail().getAsJsonArray();
                        var ids = new java.util.HashSet<String>();
                        preview.forEach(item -> ids.add(item.getAsJsonObject().get("id").getAsString()));
                        proposed = changes.stream().filter(change -> ids.contains(change.target().id())).toList();
                        proposedMessage = message;
                        return Outcome.answer(proposed.isEmpty() ? "Keine passenden Änderungen gefunden." : message, List.of());
                    });
        }
        return request(Operation.APPLY, null, 0, 0, List.copyOf(sources), changes, "", "")
                .thenApply(result -> new Outcome(true,
                        result.transactionId().isEmpty() ? "Keine passenden Änderungen gefunden." : message,
                        result.transactionId(), List.of()));
    }

    boolean hasProposal() { return !proposed.isEmpty() || proposedCommand != null; }

    com.google.gson.JsonArray preview() { return preview.deepCopy(); }

    Location previewLocation(int index) {
        var item = preview.get(index).getAsJsonObject();
        String id = item.get("id").getAsString();
        var document = documents.values().stream().filter(doc -> doc.reference().id().equals(id))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Dokument nicht verfügbar."));
        return new Location(document.reference(), item.get("start").getAsInt(), document.title());
    }

    CompletionStage<Outcome> approve(Set<String> selected) {
        if (proposedCommand != null)
            return host.automateWorkspace(proposedCommand).thenApply(_ -> Outcome.answer("Editorbefehl angefordert.", List.of()));
        var changes = new ArrayList<Change>();
        for (var change : proposed) {
            String id = change.target().id();
            if (selected.contains(id)) {
                changes.add(change);
                continue;
            }
            var edits = new ArrayList<TextEdit>();
            for (int index = 0; index < change.text().size(); index++) {
                if (selected.contains(id + "/" + index)) edits.add(change.text().get(index));
            }
            if (!edits.isEmpty()) changes.add(new Change(change.target(), edits, List.of()));
        }
        if (changes.isEmpty()) return CompletableFuture.completedFuture(Outcome.answer("Vorschlag verworfen.", List.of()));
        return request(Operation.APPLY, null, 0, 0, List.copyOf(sources), changes, "", "")
                .thenApply(result -> new Outcome(true, proposedMessage, result.transactionId(), List.of()));
    }

    private boolean writable(OpenDocument document) {
        return access == null || Boolean.TRUE.equals(access.get(document.reference().id()));
    }

    private CompletionStage<Outcome> checkpoint(JsonObject action) {
        String notes = ModelProtocol.string(action, "notes", 8000);
        messages.subList(2, messages.size()).clear();
        rangeCache.clear();
        var result = new JsonObject();
        result.addProperty("checkpoint", notes);
        result.addProperty("message", "Earlier tool text was released. Re-read only exact ranges needed.");
        return CompletableFuture.completedFuture(Outcome.tool(result));
    }

    private CompletionStage<Outcome> answer(JsonObject action) {
        String message = ModelProtocol.string(action, "message", 8000);
        var locations = new ArrayList<Location>();
        if (action.has("references")) {
            for (var element : ModelProtocol.array(action, "references", 16)) {
                var ref = element.getAsJsonObject();
                String alias = ModelProtocol.string(ref, "doc", 16);
                OpenDocument document = document(alias);
                int start = ModelProtocol.integer(ref, "start");
                if (!observed(alias, start, start)) throw new IllegalArgumentException("Quellenposition wurde nicht gelesen.");
                locations.add(new Location(document.reference(), start, document.title()));
            }
        }
        return verify().thenApply(_ -> Outcome.answer(message, List.copyOf(locations)));
    }

    private CompletionStage<Void> verify() {
        if (sources.isEmpty()) return CompletableFuture.completedFuture(null);
        return request(Operation.VERIFY, null, 0, 0, List.copyOf(sources), List.of(), "", "").thenApply(_ -> null);
    }

    private boolean observed(String alias, int start, int end) {
        if (document(alias).length() == 0 && start == 0 && end == 0) return true;
        // A replacement may span multiple adjacent chunks read during this task.
        int covered = start;
        for (var range : observed.getOrDefault(alias, List.of()).stream()
                .sorted(java.util.Comparator.comparingInt(Range::start)).toList()) {
            if (range.start() <= covered && range.end() >= covered) {
                covered = range.end();
                if (covered >= end) return true;
            }
        }
        return false;
    }

    private Range allowedRange(OpenDocument document) {
        if (selection != null) return new Range(selection.selectionStart(), selection.selectionEnd());
        if (restrictSelection && document.active() && document.selectionStart() >= 0)
            return new Range(document.selectionStart(), document.selectionEnd());
        return new Range(0, document.length());
    }

    private OpenDocument document(String alias) {
        var document = documents.get(alias);
        if (document == null) throw new IllegalArgumentException("Unbekanntes oder nicht geöffnetes Dokument.");
        return document;
    }

    private static JsonObject coordinates(String alias, int start, int end) {
        var value = new JsonObject();
        value.addProperty("doc", alias);
        value.addProperty("start", start);
        value.addProperty("end", end);
        return value;
    }

    private CompletionStage<Result> request(Operation operation, Reference target, int start, int end,
            List<Reference> guards, List<Change> changes, String id, String query) {
        return host.automateWorkspace(new Request(origin, operation, target, start, end, guards, changes, id, query));
    }
}
