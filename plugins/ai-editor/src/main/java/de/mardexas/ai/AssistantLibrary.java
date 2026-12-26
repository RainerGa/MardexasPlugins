/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.mardexas.ai;

import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.PluginSettings;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Bounded, opt-in storage using the broker's existing revision-checked settings service. */
final class AssistantLibrary {
    private static final int CHUNKS = 48;
    private static final int SIZE = 1024;
    record Message(String author, String text) { }
    record Conversation(String title, List<Message> messages) {
        Conversation { messages = List.copyOf(messages); }
    }
    record Data(Map<String, Conversation> conversations, Map<String, String> templates) {
        Data {
            conversations = new LinkedHashMap<>(conversations);
            templates = new LinkedHashMap<>(templates);
        }
    }

    static PluginSettings.Schema schema() {
        var fields = new ArrayList<PluginSettings.Field>();
        for (int i = 0; i < CHUNKS; i++)
            fields.add(new PluginSettings.Field("data" + i, "Conversation data " + (i + 1),
                    PluginSettings.Type.DATA, "", null, null, List.of()));
        return new PluginSettings.Schema(fields);
    }

    static Data empty() { return new Data(Map.of(), Map.of()); }

    static Data decode(PluginSettings.Snapshot snapshot) {
        var encoded = new StringBuilder();
        for (int i = 0; i < CHUNKS; i++) encoded.append(snapshot.values().getOrDefault("data" + i, ""));
        if (encoded.isEmpty()) return empty();
        var data = ModelProtocol.JSON.fromJson(new String(Base64.getDecoder().decode(encoded.toString()), StandardCharsets.UTF_8), Data.class);
        if (data == null) throw new IllegalArgumentException("Ungültige lokale Gesprächsdaten.");
        return data;
    }

    static Map<String, String> encode(Data data) {
        String encoded = Base64.getEncoder().encodeToString(ModelProtocol.JSON.toJson(data).getBytes(StandardCharsets.UTF_8));
        if (encoded.length() > CHUNKS * SIZE)
            throw new IllegalStateException("Lokaler Speicher voll. Bitte ältere Gespräche oder Vorlagen löschen.");
        var values = new LinkedHashMap<String, String>();
        for (int i = 0; i < CHUNKS; i++) {
            int start = Math.min(i * SIZE, encoded.length());
            values.put("data" + i, encoded.substring(start, Math.min(start + SIZE, encoded.length())));
        }
        return values;
    }

    static CompletionStage<Data> update(PluginContextV2 host, Consumer<Data> change) {
        return host.readSettings().thenCompose(snapshot -> {
            var data = decode(snapshot);
            change.accept(data);
            return host.writeSettings(new PluginSettings.Update(snapshot.revision(), encode(data)))
                    .thenApply(AssistantLibrary::decode);
        });
    }
}
